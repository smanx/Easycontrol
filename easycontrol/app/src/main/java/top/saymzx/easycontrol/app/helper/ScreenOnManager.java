package top.saymzx.easycontrol.app.helper;

import android.content.Context;
import android.os.PowerManager;

import top.saymzx.easycontrol.app.entity.AppData;

/**
 * 本机屏幕常亮策略管理：按投屏视图模式（全屏/悬浮小窗/悬浮按钮）应用配置。
 * - 配置为"一直亮"：持有 SCREEN_BRIGHT_WAKE_LOCK，屏幕持续常亮
 * - 配置为"超时"：持有带超时的 WakeLock，用户无操作超过设定秒数后自动释放，屏幕进入系统锁屏
 * 用户任何触摸都会重置超时计时。使用 WakeLock 而非窗口 flag，避免影响悬浮窗的焦点状态管理。
 */
public final class ScreenOnManager {
  public static final int MODE_FULL = 0;
  public static final int MODE_SMALL = 1;
  public static final int MODE_MINI = 2;

  private static PowerManager.WakeLock wakeLock = null;
  private static boolean keepOn = true;
  private static int currentMode = -1;
  private static final Object lock = new Object();

  // 视图进入时调用
  public static void start(int mode) {
    synchronized (lock) {
      release();
      currentMode = mode;
      keepOn = AppData.setting.getScreenOn(mode);
      int timeoutSec = AppData.setting.getScreenOnTimeout(mode);
      lastTouch = System.currentTimeMillis();
      acquire(keepOn, timeoutSec);
    }
  }

  private static long lastTouch = 0;

  // 用户触摸时调用：重置常亮（仅超时模式需要）
  public static void touch() {
    synchronized (lock) {
      if (wakeLock == null || keepOn || currentMode < 0) return;
      lastTouch = System.currentTimeMillis();
      if (wakeLock.isHeld()) wakeLock.release();
      acquire(false, AppData.setting.getScreenOnTimeout(currentMode));
    }
  }

  private static void acquire(boolean keep, int timeoutSec) {
    try {
      PowerManager pm = (PowerManager) AppData.applicationContext.getSystemService(Context.POWER_SERVICE);
      if (pm == null) return;
      int level = PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP;
      wakeLock = pm.newWakeLock(level, "easycontrol:screen_on");
      wakeLock.setReferenceCounted(false);
      if (keep) wakeLock.acquire();
      else wakeLock.acquire(Math.max(10, timeoutSec) * 1000L);
    } catch (Exception ignored) {
    }
  }

  // 视图退出时调用
  public static void release() {
    synchronized (lock) {
      try {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
      } catch (Exception ignored) {
      }
      wakeLock = null;
      currentMode = -1;
    }
  }
}
