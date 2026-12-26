package top.saymzx.easycontrol.app.scrcpy;

/**
 * 视频解码统计：由 ScrcpyVideoDecoder 采集，供投屏菜单的性能信息显示读取。
 * 用静态字段避免层层传递；连接建立时 reset。
 */
public final class VideoStats {
  private VideoStats() {}

  private static volatile String codecName = "";      // 解码器名称
  private static volatile boolean hardware = true;    // 是否硬解
  private static volatile String codec = "H264";      // 视频格式 H264/H265
  private static volatile long decodeLatencyUs = 0;   // 解码耗时（滑动窗口均值，微秒）
  private static volatile long droppedFrames = 0;     // 主动丢弃的帧数（拥塞/等待关键帧/队列满）
  private static volatile long decodeErrors = 0;      // MediaCodec 解码错误次数

  // 解码排队延迟统计：送入 MediaCodec 到出队回调的耗时（含解码器内部多帧流水线等待）
  private static final java.util.concurrent.atomic.AtomicLong qLatSumUs = new java.util.concurrent.atomic.AtomicLong();
  private static final java.util.concurrent.atomic.AtomicLong qLatCount = new java.util.concurrent.atomic.AtomicLong();
  private static final java.util.concurrent.atomic.AtomicLong qLatMaxUs = new java.util.concurrent.atomic.AtomicLong();

  public static void addQueueLatency(long latencyUs) {
    if (latencyUs < 0 || latencyUs > 5_000_000L) return;
    qLatSumUs.addAndGet(latencyUs);
    qLatCount.incrementAndGet();
    qLatMaxUs.accumulateAndGet(latencyUs, Math::max);
  }

  public static String takeQueueLatencyStats() {
    long count = qLatCount.getAndSet(0);
    long sum = qLatSumUs.getAndSet(0);
    long max = qLatMaxUs.getAndSet(0);
    if (count == 0) return "0/0";
    return String.format(java.util.Locale.ROOT, "%.1f/%.1f", sum / 1000.0 / count, max / 1000.0);
  }

  // 最近若干帧的解码耗时样本。用固定窗口均值并剔除单个最大值，避免偶发卡顿
  // （如静止后补发的陈旧帧）把显示值长时间拉高；同时保留对真实持续高耗时的反映。
  private static final int SAMPLE_WINDOW = 16;
  private static final long[] samples = new long[SAMPLE_WINDOW];
  private static int sampleCount = 0;
  private static int sampleIndex = 0;

  public static synchronized void reset() {
    codecName = "";
    hardware = true;
    codec = "H264";
    decodeLatencyUs = 0;
    droppedFrames = 0;
    decodeErrors = 0;
    sampleCount = 0;
    sampleIndex = 0;
    qLatSumUs.set(0);
    qLatCount.set(0);
    qLatMaxUs.set(0);
  }

  public static void setDecoder(String name, boolean hw, String videoCodec) {
    codecName = name;
    hardware = hw;
    codec = videoCodec;
  }

  // 记录一帧解码耗时样本并重算滑动窗口均值
  public static synchronized void addDecodeSample(long latencyUs) {
    samples[sampleIndex] = latencyUs;
    sampleIndex = (sampleIndex + 1) % SAMPLE_WINDOW;
    if (sampleCount < SAMPLE_WINDOW) sampleCount++;
    long sum = 0;
    long max = Long.MIN_VALUE;
    for (int i = 0; i < sampleCount; i++) {
      long v = samples[i];
      sum += v;
      if (v > max) max = v;
    }
    if (sampleCount > 2) decodeLatencyUs = (sum - max) / (sampleCount - 1);
    else decodeLatencyUs = sum / sampleCount;
  }

  public static void addDroppedFrame() { droppedFrames++; }
  public static void addDroppedFrames(long count) { if (count > 0) droppedFrames += count; }
  public static void addDecodeError() { decodeErrors++; }

  public static String getCodecName() { return codecName; }
  public static boolean isHardware() { return hardware; }
  public static String getCodec() { return codec; }
  public static long getDecodeLatencyMs() { return decodeLatencyUs / 1000; }
  public static long getDroppedFrames() { return droppedFrames; }
  public static long getDecodeErrors() { return decodeErrors; }
}
