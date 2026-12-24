package top.saymzx.easycontrol.app.scrcpy;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;
import android.view.Surface;

import androidx.annotation.NonNull;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;

import top.saymzx.easycontrol.app.client.decode.DecodecTools;
import top.saymzx.easycontrol.app.entity.AppData;

/**
 * scrcpy 视频解码：MediaCodec 硬解 + 零缓冲渲染。
 * 支持编码重置（旋转/分辨率变化）时用新的尺寸和 csd 重建解码器。
 */
public class ScrcpyVideoDecoder {
  private MediaCodec decodec;
  private final LinkedBlockingQueue<Integer> inputQueue = new LinkedBlockingQueue<>();
  private final Surface surface;
  private final boolean h265;
  private final Handler playHandler;
  private int width;
  private int height;
  private final Object lock = new Object();
  // 记录不支持 KEY_LOW_LATENCY 的解码器，后续连接不再重复尝试失败配置
  private static final java.util.Set<String> LOW_LATENCY_UNSUPPORTED =
    java.util.concurrent.ConcurrentHashMap.newKeySet();

  // 解码耗时采样：ptsUs -> 入队时刻(nanoTime)，仅在性能 HUD 开启时记录，避免每帧 Map 操作与装箱
  private final Map<Long, Long> decodeStartTime = new ConcurrentHashMap<>();
  private volatile boolean trackDecodeTime = false;
  // 只渲染最新帧：连续到达的输出帧只显示最后一帧，其余丢弃（解码已完成，丢显示帧不影响参考链）。
  // 与"输入侧丢帧会破坏 H.264 参考链导致花屏"本质不同，这里丢弃的是解码后的显示缓冲。
  private int pendingOutputIndex = -1;
  private final Runnable renderLatest = () -> {
    int idx;
    synchronized (lock) {
      idx = pendingOutputIndex;
      pendingOutputIndex = -1;
    }
    MediaCodec codec = decodec;
    if (idx >= 0 && codec != null) {
      try {
        codec.releaseOutputBuffer(idx, true);
      } catch (IllegalStateException ignored) {
      }
    }
  };
  // 真实输出尺寸回调（MediaCodec 实际输出可能与 session meta 不一致，旋转时尤其明显）
  public interface OnOutputSizeChanged {
    void onOutputSizeChanged(int width, int height);
  }
  private OnOutputSizeChanged sizeListener;

  public void setOnOutputSizeChanged(OnOutputSizeChanged listener) {
    this.sizeListener = listener;
  }

  private final MediaCodec.Callback callback = new MediaCodec.Callback() {
    @Override
    public void onInputBufferAvailable(@NonNull MediaCodec codec, int inIndex) {
      synchronized (lock) {
        if (codec == decodec) inputQueue.offer(inIndex);
      }
    }

    @Override
    public void onOutputBufferAvailable(@NonNull MediaCodec codec, int outIndex, @NonNull MediaCodec.BufferInfo info) {
      synchronized (lock) {
        // 解码耗时：用 pts 取回入队时刻，算送入到解码完成的时间（仅 HUD 开启时记录）
        if (trackDecodeTime && !decodeStartTime.isEmpty()) {
          Long start = decodeStartTime.remove(info.presentationTimeUs);
          if (start != null) {
            long costNs = System.nanoTime() - start;
            if (costNs >= 0 && costNs < 5_000_000_000L) VideoStats.addDecodeSample(costNs / 1000);
          }
        }
        // 已重建解码器：旧 codec 的输出直接丢弃，避免混用
        if (codec != decodec) {
          try { codec.releaseOutputBuffer(outIndex, false); } catch (IllegalStateException ignored) { }
          return;
        }
        // 有一帧还没渲染：先丢弃旧的，只保留最新
        if (pendingOutputIndex >= 0 && pendingOutputIndex != outIndex) {
          try { codec.releaseOutputBuffer(pendingOutputIndex, false); } catch (IllegalStateException ignored) { }
          VideoStats.addDroppedFrame();
        }
        pendingOutputIndex = outIndex;
        // 取消尚未执行的渲染任务，只把"渲染最新帧"排一次。
        // onOutputBufferAvailable 在 playHandler 线程执行，连续到达的帧会在本轮 callback 结束后
        // 只触发一次 renderLatest，渲染最后到达的那一帧 —— 实现零缓冲、最低延迟。
        if (playHandler != null) {
          playHandler.removeCallbacks(renderLatest);
          playHandler.post(renderLatest);
        } else {
          try { codec.releaseOutputBuffer(outIndex, true); } catch (IllegalStateException ignored) { }
        }
      }
    }

    @Override
    public void onError(@NonNull MediaCodec codec, @NonNull MediaCodec.CodecException e) {
      VideoStats.addDecodeError();
    }

    @Override
    public void onOutputFormatChanged(@NonNull MediaCodec codec, @NonNull MediaFormat format) {
      int w = format.containsKey(MediaFormat.KEY_WIDTH) ? format.getInteger(MediaFormat.KEY_WIDTH) : -1;
      int h = format.containsKey(MediaFormat.KEY_HEIGHT) ? format.getInteger(MediaFormat.KEY_HEIGHT) : -1;
      int rot = format.containsKey(MediaFormat.KEY_ROTATION) ? format.getInteger(MediaFormat.KEY_ROTATION) : 0;
      int cl = format.containsKey("crop-left") ? format.getInteger("crop-left") : 0;
      int cr = format.containsKey("crop-right") ? format.getInteger("crop-right") : (w - 1);
      int ct = format.containsKey("crop-top") ? format.getInteger("crop-top") : 0;
      int cb = format.containsKey("crop-bottom") ? format.getInteger("crop-bottom") : (h - 1);
      // 计算真实显示尺寸：crop 区域，rotation 90/270 时宽高互换
      int dispW = Math.max(1, cr - cl + 1);
      int dispH = Math.max(1, cb - ct + 1);
      if (rot == 90 || rot == 270) {
        int t = dispW; dispW = dispH; dispH = t;
      }
      if (sizeListener != null) sizeListener.onOutputSizeChanged(dispW, dispH);
    }
  };

  public ScrcpyVideoDecoder(int width, int height, boolean h265, ByteBuffer csd0, ByteBuffer csd1,
                            Surface surface, Handler playHandler) throws Exception {
    this.h265 = h265;
    this.surface = surface;
    this.playHandler = playHandler;
    this.width = width;
    this.height = height;
    VideoStats.reset();
    createDecoder(csd0, csd1);
  }

  private void createDecoder(ByteBuffer csd0, ByteBuffer csd1) throws Exception {
    String mime = h265 ? MediaFormat.MIMETYPE_VIDEO_HEVC : MediaFormat.MIMETYPE_VIDEO_AVC;
    String codecName = DecodecTools.getVideoDecoder(h265);
    // 记录解码器信息供性能面板显示：名称含 google/android 的是软解，否则视为硬解；
    // 名称为空表示 fallback 到 createDecoderByType（可能是软解）
    boolean hw = codecName != null && !codecName.isEmpty()
      && !codecName.toLowerCase(java.util.Locale.ROOT).contains("google")
      && !codecName.toLowerCase(java.util.Locale.ROOT).contains("android");
    VideoStats.setDecoder(codecName == null || codecName.isEmpty() ? mime : codecName,
      hw, h265 ? "H265" : "H264");
    MediaCodec newDecoder = null;
    // API 30+ 优先尝试 low-latency 模式；旧 OMX 硬解多数不支持该配置，Codec2 解码器尝试失败则自动回退普通模式
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
      && codecName != null && !codecName.isEmpty()
      && !codecName.startsWith("OMX.")
      && !LOW_LATENCY_UNSUPPORTED.contains(codecName)) {
      try {
        MediaFormat lowLatencyFormat = createFormat(mime, csd0, csd1);
        lowLatencyFormat.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        newDecoder = buildAndStartDecoder(codecName, mime, lowLatencyFormat);
      } catch (Throwable ignored) {
        LOW_LATENCY_UNSUPPORTED.add(codecName);
        newDecoder = null;
      }
    }
    if (newDecoder == null) {
      MediaFormat format = createFormat(mime, csd0, csd1);
      newDecoder = buildAndStartDecoder(codecName, mime, format);
    }
    synchronized (lock) {
      inputQueue.clear();
      pendingOutputIndex = -1;
      if (playHandler != null) playHandler.removeCallbacks(renderLatest);
      decodec = newDecoder;
    }
  }

  private MediaFormat createFormat(String mime, ByteBuffer csd0, ByteBuffer csd1) {
    MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
    // scrcpy server 编码端使用 COLOR_RANGE_LIMITED（TV range 16-235），解码端必须匹配，
    // 否则 YUV→RGB 转换按 FULL range 解析会产生偏色/绿膜。
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
      format.setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED);
    if (csd0 != null) format.setByteBuffer("csd-0", csd0);
    if (csd1 != null) format.setByteBuffer("csd-1", csd1);
    return format;
  }

  private MediaCodec buildAndStartDecoder(String codecName, String mime, MediaFormat format) throws Exception {
    MediaCodec decoder = (codecName != null && !codecName.isEmpty())
      ? MediaCodec.createByCodecName(codecName) : MediaCodec.createDecoderByType(mime);
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && playHandler != null)
        decoder.setCallback(callback, playHandler);
      else decoder.setCallback(callback);
      decoder.configure(format, surface, null, 0);
      decoder.start();
      return decoder;
    } catch (Exception e) {
      try { decoder.release(); } catch (Exception ignored) { }
      throw e;
    }
  }

  /**
   * 编码重置（旋转/分辨率变化）：用新尺寸与新的 csd 重建解码器。
   */
  public void reset(int newWidth, int newHeight, ByteBuffer csd0, ByteBuffer csd1) {
    try {
      MediaCodec old;
      synchronized (lock) {
        old = decodec;
        decodec = null; // 阻止旧 callback 继续入队
        inputQueue.clear();
        decodeStartTime.clear();
        trackDecodeTime = false;
        pendingOutputIndex = -1;
        if (playHandler != null) playHandler.removeCallbacks(renderLatest);
      }
      try { if (old != null) { old.stop(); old.release(); } } catch (Exception ignored) { }
      this.width = newWidth;
      this.height = newHeight;
      createDecoder(csd0, csd1);
    } catch (Exception ignored) {
    }
  }

  public void decode(ByteBuffer data, long ptsUs) throws InterruptedException {
    while (true) {
      MediaCodec codec;
      synchronized (lock) {
        codec = decodec;
      }
      if (codec == null) return; // 正在重建，丢弃该帧
      // 阻塞等待可用输入 buffer（替代 sleep(2) 轮询，消除每帧最多 2ms 的轮询延迟）。
      // 用带超时的 poll：解码器重建时 decodec 变 null，超时后重新检查即可退出。
      Integer polled = inputQueue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS);
      if (polled == null) continue;
      int inIndex = polled;
      // 等待期间解码器可能已重建，重新取一次并核对，避免用旧 codec + 新 index
      synchronized (lock) {
        if (decodec != codec) return;
      }
      try {
        ByteBuffer in = codec.getInputBuffer(inIndex);
        if (in == null) continue;
        int size = data.remaining();
        in.clear();
        in.put(data);
        codec.queueInputBuffer(inIndex, 0, size, ptsUs, 0);
        // 记录入队时刻，输出时按 pts 算解码耗时（HUD 未开启时不做 Map 读写/装箱）
        trackDecodeTime = AppData.setting != null && AppData.setting.getPerfHudEnabled();
        if (trackDecodeTime) {
          decodeStartTime.put(ptsUs, System.nanoTime());
          if (decodeStartTime.size() > 64) decodeStartTime.clear();
        } else if (!decodeStartTime.isEmpty()) {
          decodeStartTime.clear();
        }
        return;
      } catch (IllegalStateException ignored) {
        return;
      }
    }
  }

  public void release() {
    MediaCodec old;
    synchronized (lock) {
      old = decodec;
      decodec = null;
      inputQueue.clear();
      decodeStartTime.clear();
      trackDecodeTime = false;
      pendingOutputIndex = -1;
      if (playHandler != null) playHandler.removeCallbacks(renderLatest);
    }
    try { if (old != null) { old.stop(); old.release(); } } catch (Exception ignored) { }
  }
}
