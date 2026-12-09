package top.saymzx.easycontrol.app.scrcpy;

/**
 * 被控端远程性能统计：由 ClientController 的后台线程通过 ADB shell 采集，
 * 供 HUD 显示。用静态字段避免层层传递；连接建立时 reset。
 * 采集低频（3 秒）且按需（仅勾选了对应 HUD 项时）执行，避免额外开销。
 */
public final class RemoteStats {
  private RemoteStats() {}

  private static volatile String cpuLoad = "";       // CPU 平均负载 "a / b / c"
  private static volatile String memory = "";        // 内存摘要（可用/总量）
  private static volatile int batteryLevel = -1;     // 电量百分比，-1 表示未知
  private static volatile float temperature = -1;    // 温度摄氏度，-1 表示未知
  private static volatile String charging = "";      // 充电状态
  private static volatile int wifiRssi = Integer.MIN_VALUE; // WiFi 信号 dBm
  private static volatile long pingMs = -1;          // 网络往返延迟 ms，-1 表示未知/失败

  public static void reset() {
    cpuLoad = "";
    memory = "";
    batteryLevel = -1;
    temperature = -1;
    charging = "";
    wifiRssi = Integer.MIN_VALUE;
    pingMs = -1;
  }

  public static void setCpuLoad(String v) { cpuLoad = v; }
  public static void setMemory(String v) { memory = v; }
  public static void setBattery(int level, float temp, String charge) {
    batteryLevel = level;
    temperature = temp;
    charging = charge;
  }
  public static void setWifiRssi(int v) { wifiRssi = v; }
  public static void setPingMs(long v) { pingMs = v; }

  public static String getCpuLoad() { return cpuLoad; }
  public static String getMemory() { return memory; }
  public static int getBatteryLevel() { return batteryLevel; }
  public static float getTemperature() { return temperature; }
  public static String getCharging() { return charging; }
  public static int getWifiRssi() { return wifiRssi; }
  public static long getPingMs() { return pingMs; }
}
