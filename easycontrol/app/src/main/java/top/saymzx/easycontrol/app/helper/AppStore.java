package top.saymzx.easycontrol.app.helper;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

/**
 * 投屏方式选择相关的按设备隔离存储：APP 收藏、最近运行、APP 独立配置。
 * - 收藏/最近/配置均以设备 uuid 为维度隔离。
 * - APP 配置复用 DbHelper 的 Device<->JSON 序列化，存完整设备配置。
 */
public final class AppStore {
  private static final String PREF = "app_store";
  // 列表数据版本号：供 CastActivity 在 onResume 时判断是否需要刷新，避免每次返回都整表重建造成卡顿
  private static final java.util.concurrent.atomic.AtomicLong favVersion = new java.util.concurrent.atomic.AtomicLong();
  private static final java.util.concurrent.atomic.AtomicLong configVersion = new java.util.concurrent.atomic.AtomicLong();
  private static final java.util.concurrent.atomic.AtomicLong recentVersion = new java.util.concurrent.atomic.AtomicLong();
  public static long getFavVersion() { return favVersion.get(); }
  public static long getConfigVersion() { return configVersion.get(); }
  public static long getRecentVersion() { return recentVersion.get(); }
  private static SharedPreferences sp() {
    return AppData.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE);
  }

  // ===== 收藏 =====
  public static Set<String> getFavorites(String uuid) {
    LinkedHashSet<String> set = new LinkedHashSet<>();
    try {
      String s = sp().getString("fav_" + uuid, "");
      JSONArray arr = new JSONArray(s);
      for (int i = 0; i < arr.length(); i++) set.add(arr.getString(i));
    } catch (Exception ignored) {
    }
    return set;
  }

  public static void setFavorites(String uuid, Set<String> pkgs) {
    JSONArray arr = new JSONArray();
    for (String p : pkgs) arr.put(p);
    sp().edit().putString("fav_" + uuid, arr.toString()).apply();
    favVersion.incrementAndGet();
  }

  public static void toggleFavorite(String uuid, String pkg) {
    Set<String> set = getFavorites(uuid);
    if (!set.add(pkg)) set.remove(pkg);
    setFavorites(uuid, set);
  }

  // ===== 最近运行（按时间倒序，最多 20 条）=====
  public static final class RecentApp {
    public final String pkg;
    public final String name;
    public final long ts;
    public RecentApp(String pkg, String name, long ts) {
      this.pkg = pkg; this.name = name; this.ts = ts;
    }
  }

  public static List<RecentApp> getRecents(String uuid) {
    List<RecentApp> list = new ArrayList<>();
    try {
      JSONArray arr = new JSONArray(sp().getString("recent_" + uuid, "[]"));
      for (int i = 0; i < arr.length(); i++) {
        JSONObject o = arr.getJSONObject(i);
        list.add(new RecentApp(o.optString("pkg", ""), o.optString("name", ""), o.optLong("ts", 0)));
      }
    } catch (Exception ignored) {
    }
    return list;
  }

  public static void addRecent(String uuid, String pkg, String name) {
    List<RecentApp> list = getRecents(uuid);
    list.removeIf(r -> r.pkg.equals(pkg)); // 去重，旧的移到最前
    list.add(0, new RecentApp(pkg, name, System.currentTimeMillis()));
    if (list.size() > 20) list = list.subList(0, 20);
    JSONArray arr = new JSONArray();
    for (RecentApp r : list) {
      JSONObject o = new JSONObject();
      try {
        o.put("pkg", r.pkg); o.put("name", r.name); o.put("ts", r.ts);
      } catch (Exception ignored) {
      }
      arr.put(o);
    }
    sp().edit().putString("recent_" + uuid, arr.toString()).apply();
    recentVersion.incrementAndGet();
  }

  // ===== APP 独立配置（完整 Device 配置）=====
  private static String cfgKey(String uuid, String pkg) {
    return "cfg_" + uuid + "|" + pkg;
  }

  public static boolean hasConfig(String uuid, String pkg) {
    return sp().contains(cfgKey(uuid, pkg));
  }

  public static void saveConfig(String uuid, String pkg, Device device) {
    try {
      sp().edit().putString(cfgKey(uuid, pkg), DbHelper.deviceToJson(device).toString()).apply();
      configVersion.incrementAndGet();
    } catch (Exception ignored) {
    }
  }

  public static Device getConfig(String uuid, String pkg) {
    try {
      String s = sp().getString(cfgKey(uuid, pkg), null);
      if (s == null) return null;
      return DbHelper.jsonToDevice(new JSONObject(s));
    } catch (Exception e) {
      return null;
    }
  }

  // 把 APP 独立配置覆盖到目标设备（投屏相关的连接参数），供投屏入口统一复用
  public static void applyConfig(Device target, Device cfg) {
    if (cfg == null) return;
    target.maxFps = cfg.maxFps;
    target.maxVideoBit = cfg.maxVideoBit;
    target.maxSize = cfg.maxSize;
    target.streamMaxWidth = cfg.streamMaxWidth;
    target.useH265 = cfg.useH265;
    target.ppi = cfg.ppi;
    target.customResolutionOnConnect = cfg.customResolutionOnConnect;
    target.customResolutionWidth = cfg.customResolutionWidth;
    target.customResolutionHeight = cfg.customResolutionHeight;
    target.isAudio = cfg.isAudio;
    target.listenClip = cfg.listenClip;
    target.wakeOnConnect = cfg.wakeOnConnect;
    target.lightOffOnConnect = cfg.lightOffOnConnect;
    target.showNavBarOnConnect = cfg.showNavBarOnConnect;
    target.changeToFullOnConnect = cfg.changeToFullOnConnect;
    target.keepWakeOnRunning = cfg.keepWakeOnRunning;
    target.changeResolutionOnRunning = cfg.changeResolutionOnRunning;
    target.dragResize = cfg.dragResize;
    target.smallToMiniOnRunning = cfg.smallToMiniOnRunning;
    target.fullToMiniOnRunning = cfg.fullToMiniOnRunning;
    target.miniTimeoutOnRunning = cfg.miniTimeoutOnRunning;
    target.lockOnClose = cfg.lockOnClose;
    target.screenOffOnClose = cfg.screenOffOnClose;
    target.lightOnClose = cfg.lightOnClose;
    target.reconnectOnClose = cfg.reconnectOnClose;
    target.wakeOnConnectAdb = cfg.wakeOnConnectAdb;
    target.sleepOnConnectAdb = cfg.sleepOnConnectAdb;
    target.lockOnConnectAdb = cfg.lockOnConnectAdb;
    target.unlockOnConnectAdb = cfg.unlockOnConnectAdb;
    target.connectOpDelay = cfg.connectOpDelay;
    target.wakeOnCloseAdb = cfg.wakeOnCloseAdb;
    target.sleepOnCloseAdb = cfg.sleepOnCloseAdb;
    target.lockOnCloseAdb = cfg.lockOnCloseAdb;
    target.unlockOnCloseAdb = cfg.unlockOnCloseAdb;
    target.closeDelay = cfg.closeDelay;
  }

  public static void removeConfig(String uuid, String pkg) {
    sp().edit().remove(cfgKey(uuid, pkg)).apply();
    configVersion.incrementAndGet();
  }

  private AppStore() {}
}
