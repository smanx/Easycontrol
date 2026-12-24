package top.saymzx.easycontrol.app.scrcpy;

import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import top.saymzx.easycontrol.app.buffer.BufferStream;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.client.Client;

/**
 * scrcpy 播放器：三路 socket 接收线程 + 帧解包 + 解码 + 控制写线程。
 *
 * 低延迟策略：
 * - 音频：默认 audio_codec=raw，收到裸 PCM 直接写 AudioTrack，绕过 AAC 编解码算法延迟；
 *   raw 用有界 FIFO 按序写（丢 PCM 会咔哒），编码模式（AAC/OPUS）才用单帧槽位丢弃。
 * - 视频：有界队列按序喂给解码器，绝不丢弃中间帧。H.264 是帧间编码，P 帧依赖参考帧，
 *   丢弃中间帧会导致参考链断裂而花屏（浏览器滚动产生大量 P 帧时尤其明显）。MediaCodec 硬解
 *   远快于编码帧率，队列不会积压，因此按序解码不会增加延迟；低延迟由输出侧“只渲染最新帧”保证。
 * - 所有串流线程设为 MAX_PRIORITY，系统繁忙时减少调度延迟。
 * 编码重置（旋转/分辨率变化）：识别 server 发来的 session meta，重建解码器。
 */
public class ScrcpyPlayer {
  private final ScrcpyStream stream;
  private final ScrcpyVideoDecoder videoDecoder;
  private final ScrcpyAudioDecoder audioDecoder;
  private final Handler playHandler;
  private final HandlerThread playThread;
  // 音频解码回调单独线程：AudioTrack WRITE_BLOCKING 可能阻塞，若与视频共用回调线程会拖慢视频渲染。
  private HandlerThread audioPlayThread;
  private Handler audioPlayHandler;
  private final boolean withAudio;
  private final String uuid;
  // 是否连接时执行了关屏（用于断连时补发亮屏，弥补 scrcpy cleanUp 在 isScreenOn=false 时跳过恢复的缺陷）
  private final boolean turnScreenOff;
  private volatile boolean closed = false;

  // 网络传输速率统计：接收线程累加视频字节数，每秒算一次 Mbps
  private final java.util.concurrent.atomic.AtomicLong videoBytes = new java.util.concurrent.atomic.AtomicLong();
  private volatile long bitrateLastTime = 0;
  private volatile double lastMbps = 0;
  private final Thread bitrateThread;

  private final Thread controlThread;
  private Surface currentVideoSurface;
  private boolean surfaceLost = false;

  // 视频：有界 FIFO 队列，按序喂给解码器（不丢帧，保证 H.264 参考链完整）
  // 发送端/ADB 常把多帧成簇送达（同一时刻连续塞入 5~6 帧，age≈0ms），不能按瞬时队列深度判拥塞；
  // 只有最老帧等待超过 200ms 才是真正延迟积压，此时才进入"丢到下一个关键帧"模式并请求 IDR。
  private static final int VIDEO_QUEUE_CAPACITY = 16;
  private static final long VIDEO_QUEUE_MAX_AGE_NS = 200_000_000L;
  // 等待关键帧期间的重试间隔：超过该时间仍未收到关键帧则再次请求
  private static final long KEYFRAME_REQUEST_RETRY_MS = 500;
  private final java.util.concurrent.ArrayBlockingQueue<ScrcpyProtocol.Frame> videoFrameQueue =
    new java.util.concurrent.ArrayBlockingQueue<>(VIDEO_QUEUE_CAPACITY);
  // 视频帧/缓冲区复用池，避免每帧分配 byte[] 和 Frame 导致 GC 抖动
  private final Object videoPoolLock = new Object();
  private final java.util.ArrayList<byte[]> videoBufferPool = new java.util.ArrayList<>();
  private long videoBufferPoolBytes = 0;
  private static final int VIDEO_BUFFER_POOL_MAX_COUNT = 6;
  private static final long VIDEO_BUFFER_POOL_MAX_BYTES = 3 * 1024 * 1024L;
  private final java.util.concurrent.ConcurrentLinkedQueue<ScrcpyProtocol.Frame> videoFramePool =
    new java.util.concurrent.ConcurrentLinkedQueue<>();
  private static final int VIDEO_FRAME_POOL_MAX_COUNT = 16;
  private volatile boolean droppingUntilKeyFrame = false;
  private long lastKeyframeRequestMs = 0;
  // 视频帧头复用缓冲（仅 videoReceiveLoop 线程使用）
  private final ByteBuffer videoHeaderBuf = ByteBuffer.wrap(new byte[12]);
  // 音频编码模式（AAC/OPUS）：单帧槽位丢弃积压只留最新（每帧独立可解码，丢弃无害）。
  private final Object audioLock = new Object();
  private ScrcpyProtocol.Frame latestAudioFrame = null;
  // 音频 raw 模式：低延迟 FIFO。上游 BufferStream.source 是无界队列，网络灌入速度常快于
  // AudioTrack 实时播放速度，若按序不丢弃，积压会持续累积、延迟越来越大。
  // 策略：队列只保留最近 ~42ms（2 包 × 21ms），满时丢弃最老的帧，使接收线程能全速排空上游积压，
  // 把音频延迟钳制在上限。丢弃旧 PCM 可能有极轻微咔哒，但保证延迟始终最低且稳定。
  private static final int RAW_AUDIO_QUEUE_CAPACITY = 2;
  private final java.util.concurrent.ArrayBlockingQueue<ScrcpyProtocol.Frame> rawAudioQueue =
    new java.util.concurrent.ArrayBlockingQueue<>(RAW_AUDIO_QUEUE_CAPACITY);

  /**
   * 统一读取一个视频数据块：可能是 session meta（尺寸变化）或普通帧。
   * 返回 null 表示读到 session meta（已处理尺寸）。
   */
  private ScrcpyProtocol.Frame obtainVideoFrame(int size) {
    byte[] buffer = null;
    synchronized (videoPoolLock) {
      for (int i = 0; i < videoBufferPool.size(); i++) {
        byte[] candidate = videoBufferPool.get(i);
        if (candidate.length >= size) {
          buffer = candidate;
          videoBufferPool.remove(i);
          videoBufferPoolBytes -= candidate.length;
          break;
        }
      }
    }
    if (buffer == null) buffer = new byte[size];
    ScrcpyProtocol.Frame f = videoFramePool.poll();
    if (f == null) f = new ScrcpyProtocol.Frame();
    f.data = buffer;
    f.size = size;
    f.ptsAndFlags = 0;
    f.enqueueTimeNs = 0;
    return f;
  }

  private void recycleVideoFrame(ScrcpyProtocol.Frame f) {
    if (f == null) return;
    byte[] buffer = f.data;
    f.data = null;
    f.size = 0;
    f.ptsAndFlags = 0;
    f.enqueueTimeNs = 0;
    if (videoFramePool.size() < VIDEO_FRAME_POOL_MAX_COUNT) videoFramePool.offer(f);
    if (buffer != null) {
      synchronized (videoPoolLock) {
        if (videoBufferPool.size() < VIDEO_BUFFER_POOL_MAX_COUNT
          && videoBufferPoolBytes + buffer.length <= VIDEO_BUFFER_POOL_MAX_BYTES) {
          videoBufferPool.add(buffer);
          videoBufferPoolBytes += buffer.length;
        }
      }
    }
  }

  private int clearVideoQueue() {
    int count = 0;
    ScrcpyProtocol.Frame f;
    while ((f = videoFrameQueue.poll()) != null) {
      recycleVideoFrame(f);
      count++;
    }
    return count;
  }

  private void requestKeyframe(long nowMs, boolean force) {
    // 进入丢帧等关键帧时必须保证请求能发出去（force=true），不能被上次请求的节流吞掉；
    // 仅在等待关键帧期间的重试才按 KEYFRAME_REQUEST_RETRY_MS 间隔节流。
    if (force || nowMs - lastKeyframeRequestMs >= KEYFRAME_REQUEST_RETRY_MS) {
      lastKeyframeRequestMs = nowMs;
      sendControl(ScrcpyProtocol.resetVideo());
    }
  }

  private ScrcpyProtocol.Frame readVideoBlock(BufferStream bs) throws Exception {
    // 读 12 字节头（复用缓冲区，避免每帧分配）
    byte[] header = videoHeaderBuf.array();
    bs.readInto(header, 0, 12);
    videoHeaderBuf.clear();
    long first = videoHeaderBuf.getInt() & 0xFFFFFFFFL; // 前 4 字节
    // session meta: 前 4 字节 = 0x80000000 (最高位 1)
    if ((first & 0x80000000L) != 0) {
      int width = videoHeaderBuf.getInt();
      int height = videoHeaderBuf.getInt();
      onNewSession(width, height);
      return null;
    }
    // 普通帧：前 8 字节是 ptsAndFlags，后 4 字节是 size
    long ptsAndFlags = (first << 32) | (videoHeaderBuf.getInt() & 0xFFFFFFFFL);
    int size = videoHeaderBuf.getInt();
    ScrcpyProtocol.Frame f = obtainVideoFrame(size);
    try {
      bs.readInto(f.data, 0, size);
    } catch (Exception e) {
      recycleVideoFrame(f);
      throw e;
    }
    f.ptsAndFlags = ptsAndFlags;
    return f;
  }

  /**
   * 读到新的 session meta（旋转/分辨率变化）：需要用新尺寸重建解码器。
   * 新 SPS/PPS（config 帧）随后会到达，在 receiveLoop 中检测并 reset。
   */
  private final AtomicBoolean pendingReset = new AtomicBoolean(false);
  private volatile int pendingWidth = 0;
  private volatile int pendingHeight = 0;
  // 当前解码器尺寸：只在尺寸真正变化时才重建解码器
  private volatile int currentWidth = 0;
  private volatile int currentHeight = 0;
  // decoder 上次报告的真实输出尺寸（避免 onOutputFormatChanged 反复触发）
  private volatile int lastOutputWidth = 0;
  private volatile int lastOutputHeight = 0;

  private void onNewSession(int width, int height) {
    if (width <= 0 || height <= 0) return;
    // 关键：相同尺寸的 session meta 必须忽略。
    // scrcpy server 在 resetVideo/编码重置后会重发一次相同尺寸的 session meta，
    // 若此时重建解码器，关键帧已被旧解码器消费，新解码器将从 P 帧开始解码 → 花屏/绿色蒙版。
    if (width == currentWidth && height == currentHeight) return;
    currentWidth = width;
    currentHeight = height;
    pendingWidth = width;
    pendingHeight = height;
    pendingReset.set(true);
    // 同步更新触摸坐标换算用的尺寸（ClientStream.writeToMain 读取），否则旋转后触控错位
    stream.updateVideoSize(width, height);
    AppData.uiHandler.post(() -> {
      ClientController cc = Client.getClientController(uuid);
      // 旋转只更新视频比例，不能用 setScrcpyVideoSize（它会把 maxSize 覆盖成视频原始尺寸，
      // 导致 textureView 按原始尺寸布局、超出全屏容器而被上下裁切）。
      if (cc != null && width > 0 && height > 0) cc.updateVideoAspect(width, height);
    });
  }

  public ScrcpyPlayer(ScrcpyStream stream, Surface videoSurface, boolean withAudio, String uuid, boolean turnScreenOff) throws Exception {
    this.stream = stream;
    this.withAudio = withAudio;
    this.uuid = uuid;
    this.turnScreenOff = turnScreenOff;
    this.currentVideoSurface = videoSurface;
    this.currentWidth = stream.videoWidth;
    this.currentHeight = stream.videoHeight;
    playThread = new HandlerThread("scrcpy_play", Process.THREAD_PRIORITY_URGENT_DISPLAY);
    playThread.start();
    playHandler = new Handler(playThread.getLooper());

    // 读第一帧视频（config 帧）作为 csd
    ScrcpyProtocol.Frame firstVideo = readFrame(stream.videoStream);
    ByteBuffer csd0 = ByteBuffer.wrap(firstVideo.data, 0, firstVideo.size);
    videoDecoder = new ScrcpyVideoDecoder(stream.videoWidth, stream.videoHeight,
      stream.videoCodecId == ScrcpyProtocol.CODEC_H265, csd0, null, videoSurface, playHandler);
    ClientController frameController = Client.getClientController(uuid);
    if (frameController != null) videoDecoder.setOnFrameRendered(frameController::onVideoFrameRendered);
    // decoder 真实输出尺寸可能与 session meta 不同（旋转时尤其明显），只用它校正
    // textureView 的显示比例，保证画面长边完整、不裁切。
    // 关键：绝不能用 decoder 输出尺寸去更新 stream.videoWidth/videoHeight。
    // server 端 PositionMapper 会校验客户端上报的 screenSize 是否等于它编码时的 videoSize
    // （session meta 尺寸），一旦不一致就丢弃所有触摸事件；而解码器输出尺寸因 crop/对齐
    // 常与编码尺寸不同，且可能在编码重置后二次变化（表现为"投屏一会后触摸失效，但按键正常"）。
    // 触摸坐标尺寸只由 server 的 session meta 通过 onNewSession() 驱动。
    videoDecoder.setOnOutputSizeChanged((w, h) -> {
      if (w <= 0 || h <= 0) return;
      if (w == lastOutputWidth && h == lastOutputHeight) return;
      lastOutputWidth = w;
      lastOutputHeight = h;
      AppData.uiHandler.post(() -> {
        ClientController cc = Client.getClientController(uuid);
        if (cc != null) cc.updateVideoAspect(w, h);
      });
    });

    ScrcpyAudioDecoder tmpAudio = null;
    if (withAudio && stream.audioStream != null) {
      // 音频回调用独立 HandlerThread，避免 WRITE_BLOCKING 阻塞视频渲染回调
      audioPlayThread = new HandlerThread("scrcpy_audio_play", Process.THREAD_PRIORITY_URGENT_AUDIO);
      audioPlayThread.start();
      audioPlayHandler = new Handler(audioPlayThread.getLooper());
      ByteBuffer audioCsd = null;
      if (stream.audioCodecId != ScrcpyProtocol.CODEC_RAW) {
        // 编码模式（AAC/OPUS）：第一帧是 config 帧，作为解码器 csd
        ScrcpyProtocol.Frame firstAudio = readFrame(stream.audioStream);
        audioCsd = ByteBuffer.wrap(firstAudio.data);
      }
      // raw 模式：没有 config 帧，第一帧直接是 PCM，交给 audioReceiveLoop 处理
      tmpAudio = new ScrcpyAudioDecoder(audioCsd, audioPlayHandler, stream.audioCodecId);
    }
    audioDecoder = tmpAudio;

    // 视频：接收线程 + 解码线程（提高优先级，系统繁忙时减少调度延迟）
    startHighPriority(this::videoReceiveLoop, "scrcpy-video-in");
    startHighPriority(this::videoDecodeLoop, "scrcpy-video-decode");
    if (withAudio && audioDecoder != null) {
      startHighPriority(this::audioReceiveLoop, "scrcpy-audio-in");
      startHighPriority(this::audioDecodeLoop, "scrcpy-audio-decode");
    }
    controlThread = startHighPriority(this::controlLoop, "scrcpy-control-out");
    bitrateLastTime = System.currentTimeMillis();
    bitrateThread = startHighPriority(this::bitrateLoop, "scrcpy-bitrate");

    // 对齐 scrcpy 官方 --turn-screen-off：视频流就绪后发一次 SET_DISPLAY_POWER(false)，
    // server 关屏并注册 cleanUp，退出时自动恢复屏幕（需 cleanup=true）。
    if (turnScreenOff) sendControl(ScrcpyProtocol.setDisplayPower(false));
    // 请求 server 立即产生关键帧，解决刚连接时花屏（P 帧缺少参考帧）
    sendControl(ScrcpyProtocol.resetVideo());
  }

  private void videoReceiveLoop() {
    boolean waitingConfig = false;
    try {
      while (!closed && !Thread.interrupted()) {
        ScrcpyProtocol.Frame f = readVideoBlock(stream.videoStream);
        if (f == null) {
          // session meta：等待随后的 config 帧来重建解码器
          waitingConfig = true;
          continue;
        }
        if (f.isConfig()) {
          if (waitingConfig && pendingReset.get()) {
            // 新 config 帧：用新尺寸 + 新 csd 重建解码器
            videoDecoder.reset(pendingWidth, pendingHeight, ByteBuffer.wrap(f.data, 0, f.size), null);
            pendingReset.set(false);
            waitingConfig = false;
            // 重建解码器后清空旧帧队列：旧帧属于旧参考链/旧尺寸，必须丢弃
            clearVideoQueue();
            droppingUntilKeyFrame = false;
          }
          recycleVideoFrame(f);
          continue;
        }
        // 统计网络接收字节数（含 12 字节帧头），用于计算实际传输速率
        videoBytes.addAndGet(f.size + 12L);
        long nowNs = System.nanoTime();
        // 低延迟追赶：队列过深或最老帧等待过久时，丢到下一个关键帧并请求 server 发 IDR。
        // 不随意丢单个 P 帧，避免参考链断裂花屏；下一个关键帧会完整重建画面。
        ScrcpyProtocol.Frame oldest = videoFrameQueue.peek();
        // 只按最老帧真实等待时间判拥塞：发送端成簇到达时队列可能瞬间出现多帧但 age 接近 0，
        // 此时解码器很快就能追上，不应误触发丢到关键帧；队列满由下方 offer 失败兜底。
        boolean congested = oldest != null && oldest.enqueueTimeNs > 0
          && nowNs - oldest.enqueueTimeNs > VIDEO_QUEUE_MAX_AGE_NS;
        if (!droppingUntilKeyFrame && congested) {
          droppingUntilKeyFrame = true;
          VideoStats.addDroppedFrames(clearVideoQueue());
          requestKeyframe(System.currentTimeMillis(), true);
        }
        if (droppingUntilKeyFrame) {
          if (f.isKeyFrame()) {
            droppingUntilKeyFrame = false;
            lastKeyframeRequestMs = 0;
            f.enqueueTimeNs = nowNs;
            if (!videoFrameQueue.offer(f)) {
              recycleVideoFrame(f);
              VideoStats.addDroppedFrame();
            }
          } else {
            recycleVideoFrame(f);
            VideoStats.addDroppedFrame();
          }
          continue;
        }
        f.enqueueTimeNs = nowNs;
        if (!videoFrameQueue.offer(f)) {
          // 队列满（极少数情况）：进入丢帧等关键帧，避免阻塞接收线程导致网络侧积压
          recycleVideoFrame(f);
          VideoStats.addDroppedFrame();
          droppingUntilKeyFrame = true;
          VideoStats.addDroppedFrames(clearVideoQueue());
          requestKeyframe(System.currentTimeMillis(), true);
        }
      }
    } catch (Exception e) {
      if (!closed) PublicTools.logToast("scrcpy", "video: " + e.getMessage(), false);
    }
  }

  private void videoDecodeLoop() {
    try {
      while (!closed && !Thread.interrupted()) {
        ScrcpyProtocol.Frame f = videoFrameQueue.poll(100, TimeUnit.MILLISECONDS);
        if (f == null) continue;
        try {
          videoDecoder.decode(f.data, 0, f.size, f.pts());
        } finally {
          recycleVideoFrame(f);
        }
      }
    } catch (InterruptedException ignored) {
    } catch (Exception e) {
      if (!closed) PublicTools.logToast("scrcpy", "video decode: " + e.getMessage(), false);
    }
  }

  private void audioReceiveLoop() {
    boolean raw = audioDecoder != null && audioDecoder.isRaw();
    try {
      while (!closed && !Thread.interrupted()) {
        ScrcpyProtocol.Frame f = readFrame(stream.audioStream);
        if (f.isConfig()) continue;
        if (raw) {
          // raw PCM 低延迟：队列满时丢弃最老的帧，只保留最新的，避免延迟累积。
          // 接收线程全速排空上游无界缓冲，音频延迟被钳制在容量对应的时长内。
          if (!rawAudioQueue.offer(f)) {
            rawAudioQueue.poll();       // 丢最老
            rawAudioQueue.offer(f);     // 放最新
          }
          continue;
        }
        // 编码模式：丢弃积压只留最新（每帧独立可解码）
        int backlog = stream.audioStream.getSize();
        while (backlog > 12 + f.data.length && !closed && !Thread.interrupted()) {
          ScrcpyProtocol.Frame next = readFrame(stream.audioStream);
          if (next.isConfig()) continue;
          f = next;
          backlog = stream.audioStream.getSize();
        }
        synchronized (audioLock) {
          latestAudioFrame = f;
          audioLock.notifyAll();
        }
      }
    } catch (Exception e) {
      if (!closed) PublicTools.logToast("scrcpy", "audio: " + e.getMessage(), false);
    }
  }

  private void audioDecodeLoop() {
    boolean raw = audioDecoder != null && audioDecoder.isRaw();
    try {
      while (!closed && !Thread.interrupted()) {
        ScrcpyProtocol.Frame f;
        if (raw) {
          f = rawAudioQueue.poll(100, TimeUnit.MILLISECONDS);
          if (f == null) continue;
        } else {
          synchronized (audioLock) {
            while (latestAudioFrame == null && !closed) audioLock.wait();
            if (closed) break;
            f = latestAudioFrame;
            latestAudioFrame = null;
          }
        }
        audioDecoder.decode(ByteBuffer.wrap(f.data), f.pts());
      }
    } catch (InterruptedException ignored) {
    } catch (Exception e) {
      if (!closed) PublicTools.logToast("scrcpy", "audio decode: " + e.getMessage(), false);
    }
  }

  // SurfaceView 的 Surface 变化：切换解码器输出 Surface 并请求关键帧刷新画面
  public void setSurface(Surface newSurface) {
    if (closed || newSurface == null || !newSurface.isValid()) return;
    if (!surfaceLost && currentVideoSurface == newSurface) return;
    currentVideoSurface = newSurface;
    surfaceLost = false;
    if (videoDecoder != null) videoDecoder.setSurface(newSurface);
    sendControl(ScrcpyProtocol.resetVideo());
  }

  public void onSurfaceDestroyed() {
    surfaceLost = true;
    if (videoDecoder != null) videoDecoder.onSurfaceDestroyed();
  }

  // 创建并启动高优先级线程：串流线程对延迟敏感，系统繁忙时优先调度
  private static Thread startHighPriority(Runnable r, String name) {
    boolean audio = name != null && name.contains("audio");
    Thread t = new Thread(() -> {
      try {
        Process.setThreadPriority(audio ? Process.THREAD_PRIORITY_URGENT_AUDIO : Process.THREAD_PRIORITY_URGENT_DISPLAY);
      } catch (Throwable ignored) {
      }
      r.run();
    }, name);
    t.setPriority(Thread.MAX_PRIORITY);
    t.start();
    return t;
  }

  // 保留原始 readFrame（音频用）
  private ScrcpyProtocol.Frame readFrame(BufferStream bs) throws Exception {
    byte[] metaBytes = bs.readByteArray(12).array();
    ByteBuffer meta = ByteBuffer.wrap(metaBytes);
    long ptsAndFlags = ScrcpyProtocol.readFrameMeta(meta);
    int size = ScrcpyProtocol.getPacketSize(meta);
    byte[] data = bs.readByteArray(size).array();
    ScrcpyProtocol.Frame f = new ScrcpyProtocol.Frame();
    f.ptsAndFlags = ptsAndFlags;
    f.data = data;
    f.size = data.length;
    return f;
  }

  private final java.util.concurrent.LinkedBlockingQueue<ByteBuffer> controlQueue = new java.util.concurrent.LinkedBlockingQueue<>();

  public void sendControl(ByteBuffer data) {
    if (!closed) controlQueue.offer(data);
  }

  private void controlLoop() {
    try {
      while (!closed && !Thread.interrupted()) {
        ByteBuffer data = controlQueue.take();
        stream.writeControl(data);
      }
    } catch (Exception ignored) {
    }
  }

  // 每秒计算一次实际传输速率（Mbps）并回调给 UI 显示
  private void bitrateLoop() {
    try {
      while (!closed && !Thread.interrupted()) {
        Thread.sleep(1000);
        if (closed) break;
        long now = System.currentTimeMillis();
        long bytes = videoBytes.getAndSet(0);
        long elapsed = now - bitrateLastTime;
        bitrateLastTime = now;
        if (elapsed <= 0) continue;
        // Mbps = (bytes × 8 bits) / (elapsed ms / 1000) / 1e6 = bytes × 8 / elapsed / 1000
        lastMbps = bytes * 8.0 / elapsed / 1000.0;
        final double mbps = lastMbps;
        AppData.uiHandler.post(() -> {
          ClientController cc = Client.getClientController(uuid);
          if (cc != null) cc.setBitrate(mbps);
        });
      }
    } catch (InterruptedException ignored) {
    } catch (Exception ignored) {
    }
  }

  public void close() {
    if (closed) return;
    closed = true;
    playThread.quitSafely();
    if (audioPlayThread != null) audioPlayThread.quitSafely();
    clearVideoQueue();
    rawAudioQueue.clear();
    synchronized (audioLock) { audioLock.notifyAll(); }
    if (videoDecoder != null) videoDecoder.release();
    if (audioDecoder != null) audioDecoder.release();
    // 断开时的亮屏/锁屏由 Client.close() 用独立 ADB 连接统一处理（见“断开时操作”配置），
    // 不在这里通过即将关闭的 control 通道发送，避免时序问题。
    stream.close();
  }
}
