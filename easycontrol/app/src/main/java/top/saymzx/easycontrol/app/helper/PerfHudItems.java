package top.saymzx.easycontrol.app.helper;

import top.saymzx.easycontrol.app.R;

/** HUD 可显示的信息项定义与勾选状态存取（勾选结果以逗号分隔的 id 存 SharedPreferences）。 */
public final class PerfHudItems {
  public static final String[] IDS = {
    "fps", "bitrate", "resolution", "codec", "hwdec", "decode", "dropped", "errors", "name",
    "cpu", "mem", "battery", "temp", "charging", "wifi", "ping"
  };
  public static final int[] LABELS = {
    R.string.hud_item_fps, R.string.hud_item_bitrate, R.string.hud_item_resolution,
    R.string.hud_item_codec, R.string.hud_item_hwdec, R.string.hud_item_decode,
    R.string.hud_item_dropped, R.string.hud_item_errors, R.string.hud_item_name,
    R.string.hud_item_cpu, R.string.hud_item_mem, R.string.hud_item_battery,
    R.string.hud_item_temp, R.string.hud_item_charging, R.string.hud_item_wifi,
    R.string.hud_item_ping
  };
  // 远端项默认不勾选：避免默认开启就产生 ADB shell / ping 开销
  public static final String DEFAULT = "fps,bitrate,resolution,codec,hwdec,decode,dropped,errors,name";
  // 远端项 id，用于按需采集判断
  public static final String[] REMOTE_IDS = {"cpu", "mem", "battery", "temp", "charging", "wifi", "ping"};
  public static boolean isRemote(String id) {
    for (String r : REMOTE_IDS) if (r.equals(id)) return true;
    return false;
  }

  private PerfHudItems() {}

  public static boolean has(String csv, String id) {
    if (csv == null) return false;
    for (String s : csv.split(",")) if (s.equals(id)) return true;
    return false;
  }

  public static boolean[] checked(String csv) {
    boolean[] r = new boolean[IDS.length];
    for (int i = 0; i < IDS.length; i++) r[i] = has(csv, IDS[i]);
    return r;
  }

  public static String toCsv(boolean[] checked) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < IDS.length && i < checked.length; i++) {
      if (checked[i]) {
        if (sb.length() > 0) sb.append(',');
        sb.append(IDS[i]);
      }
    }
    return sb.toString();
  }
}
