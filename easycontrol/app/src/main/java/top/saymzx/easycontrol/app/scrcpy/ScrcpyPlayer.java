package top.saymzx.easycontrol.app.scrcpy;

import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.client.Client;

/**
 * scrcpy 播放器：三路 socket 接收线程 + 帧解包 + 解码 + 控制写线程。
 *
 * 低延迟策略（参照 1.5.7 原版）：
 * - 视频：读取即解码的单线程阻塞流水线，客户端不维护帧队列；解码来不及时直接阻塞读取，
 *   由 BufferStream 低水位背压挂起 ADB OKAY，把压力传导到服务端编码器，避免积压上百毫秒旧帧
 *   与“等关键帧”的长时间冻结。
 * - 音频：默认 audio_codec=raw，收到裸 PCM 直接写 AudioTrack，绕过 AAC 编解码算法延迟。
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
  // 参照 1.5.7：视频采用“读取即解码”的单线程阻塞流水线，不在客户端堆积帧队列。
  // 解码器跟不上时，读取线程自然阻塞 → BufferStream 超过水位挂起 ADB OKAY → 服务端阻塞，
  // 让背压一路传递到编码端（由系统丢帧），避免帧队列越积越高造成持续延迟和等关键帧卡死。
  private final java.util.concurrent.atomic.AtomicLong videoBytes = new java.util.concurrent.atomic.AtomicLong();
  private final java.util.concurrent.atomic.AtomicLong videoInputFrames = new java.util.concurrent.atomic.AtomicLong();
  private final java.util.concurrent.atomic.AtomicLong videoRenderedFrames = new java.util.concurrent.atomic.AtomicLong();
  private volatile long bitrateLastTime = 0;
  private volatile double lastMbps = 0;
  private final Thread bitrateThread;

  private final Thread controlThread;
  private Surface currentVideoSurface;
  private boolean surfaceLost = false;

  // 视频帧头复用缓冲（仅视频线程使用）
  private final ByteBuffer videoHeaderBuf = ByteBuffer.wrap(new byte[12]);
  // 视频帧负载复用缓冲（仅视频线程使用）：避免每帧 new byte[] + new Frame + ByteBuffer.wrap
  // 产生大量短命对象引发 GC 停顿，也省掉一次中间 byte[] 分配。
  private byte[] videoPayloadBuf = new byte[64 * 1024];
  private ByteBuffer videoPayload = ByteBuffer.wrap(videoPayloadBuf);
  private final ScrcpyProtocol.Frame videoFrame = new ScrcpyProtocol.Frame();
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
   * 读取一个视频数据块：可能是 session meta（尺寸变化）或普通帧。
   * 返回 null 表示读到 session meta（已处理尺寸）。
   */
  private ScrcpyProtocol.Frame readVideoBlock(ByteStream bs) throws Exception {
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
    if (size < 0 || size > (16 << 20)) throw new java.io.IOException("invalid video packet size: " + size);
    if (size > videoPayloadBuf.length) {
      // 按 2 倍扩容，避免大关键帧后每帧频繁扩容
      int newCap = Math.max(size, Math.min(16 << 20, videoPayloadBuf.length * 2));
      videoPayloadBuf = new byte[newCap];
      videoPayload = ByteBuffer.wrap(videoPayloadBuf);
    }
    bs.readInto(videoPayloadBuf, 0, size);
    videoPayload.clear();
    videoPayload.limit(size);
    videoFrame.dataBuffer = videoPayload;
    videoFrame.size = size;
    videoFrame.ptsAndFlags = ptsAndFlags;
    return videoFrame;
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
    videoDecoder.setOnFrameRendered(() -> {
      videoRenderedFrames.incrementAndGet();
      if (frameController != null) frameController.onVideoFrameRendered();
    });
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

    // 视频：接收与解码合并为单线程（读取到帧后立即送入解码器，解码阻塞时自然形成网络背压）
    startHighPriority(this::videoLoop, "scrcpy-video");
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

  private void videoLoop() {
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
            videoDecoder.reset(pendingWidth, pendingHeight, f.dataBuffer, null);
            pendingReset.set(false);
            waitingConfig = false;
          }
          continue;
        }
        // 统计网络接收字节数（含 12 字节帧头），用于计算实际传输速率
        videoBytes.addAndGet(f.size + 12L);
        videoInputFrames.incrementAndGet();
        // 读取后立即解码；解码阻塞时不再继续读网络，自然将背压传回服务端（与 1.5.7 相同思路）
        videoDecoder.decode(f.dataBuffer, f.pts());
      }
    } catch (Exception e) {
      if (!closed) {
        PublicTools.logToast("scrcpy", "video: " + e.getMessage(), false);
        // 直连 TCP 模式下没有 Adb.handleIn 统一收尾，流断开时主动关闭整个 ScrcpyStream，
        // 让 ClientStream.isConnectionLost 触发自动重连，避免画面停住/黑屏不恢复
        stream.close();
      }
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
      if (!closed) {
        PublicTools.logToast("scrcpy", "audio: " + e.getMessage(), false);
        stream.close();
      }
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
  private ScrcpyProtocol.Frame readFrame(ByteStream bs) throws Exception {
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
      if (!closed) stream.close();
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
        long inFrames = videoInputFrames.getAndSet(0);
        long outFrames = videoRenderedFrames.getAndSet(0);
        double inFps = elapsed > 0 ? inFrames * 1000.0 / elapsed : 0;
        double outFps = elapsed > 0 ? outFrames * 1000.0 / elapsed : 0;
        android.util.Log.i("Easycontrol_perf", String.format(java.util.Locale.ROOT,
          "inFps=%.1f outFps=%.1f mbps=%.2f decodeMs=%d q=%d decQ=%s",
          inFps, outFps, lastMbps, VideoStats.getDecodeLatencyMs(), stream.videoStream != null ? stream.videoStream.getSize() : -1,
          VideoStats.takeQueueLatencyStats()));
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
    rawAudioQueue.clear();
    synchronized (audioLock) { audioLock.notifyAll(); }
    if (videoDecoder != null) videoDecoder.release();
    if (audioDecoder != null) audioDecoder.release();
    // 断开时的亮屏/锁屏由 Client.close() 用独立 ADB 连接统一处理（见“断开时操作”配置），
    // 不在这里通过即将关闭的 control 通道发送，避免时序问题。
    stream.close();
  }
}
