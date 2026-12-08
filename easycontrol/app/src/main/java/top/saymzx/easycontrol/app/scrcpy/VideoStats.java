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
  private static volatile long decodeLatencyUs = 0;   // 解码耗时（滑动平均，微秒）
  private static volatile long droppedFrames = 0;     // 主动丢弃的显示帧数（只渲染最新帧机制）
  private static volatile long decodeErrors = 0;      // MediaCodec 解码错误次数

  public static void reset() {
    codecName = "";
    hardware = true;
    codec = "H264";
    decodeLatencyUs = 0;
    droppedFrames = 0;
    decodeErrors = 0;
  }

  public static void setDecoder(String name, boolean hw, String videoCodec) {
    codecName = name;
    hardware = hw;
    codec = videoCodec;
  }

  // 用耗时样本更新滑动平均（简单 EMA）
  public static void addDecodeSample(long latencyUs) {
    long cur = decodeLatencyUs;
    decodeLatencyUs = cur == 0 ? latencyUs : (cur * 4 + latencyUs) / 5;
  }

  public static void addDroppedFrame() { droppedFrames++; }
  public static void addDecodeError() { decodeErrors++; }

  public static String getCodecName() { return codecName; }
  public static boolean isHardware() { return hardware; }
  public static String getCodec() { return codec; }
  public static long getDecodeLatencyMs() { return decodeLatencyUs / 1000; }
  public static long getDroppedFrames() { return droppedFrames; }
  public static long getDecodeErrors() { return decodeErrors; }
}
