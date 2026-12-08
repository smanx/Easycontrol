package top.saymzx.easycontrol.app.client;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import top.saymzx.easycontrol.app.MainActivity;
import top.saymzx.easycontrol.app.R;

/**
 * 投屏保活前台服务。
 *
 * 背景：主控 app 进入后台约 1 分钟后，系统因后台优先级限制会重置其网络 socket，
 * 导致 ADB 连接断开（SocketException: Software caused connection abort），投屏假死。
 * 解决：投屏期间以「前台服务 + WakeLock + WifiLock」提升进程优先级并保持网络/CPU 活跃，
 * 让系统不限制后台网络，从根本上避免断连。
 *
 * 支持多设备同时投屏：用引用计数，最后一个连接断开时才真正停止服务、释放锁。
 */
public class KeepAliveService extends Service {
  private static final String ACTION_START = "start";
  private static final String ACTION_STOP = "stop";
  private static final String CHANNEL_ID = "easycontrol_keepalive";
  private static final int NOTIFICATION_ID = 1001;

  private static int refCount = 0;
  private PowerManager.WakeLock wakeLock = null;
  private WifiManager.WifiLock wifiLock = null;

  // 供 Client 调用：增加保活引用（有多个投屏时只启一次服务）
  public static void acquire(Context context) {
    refCount++;
    start(context, ACTION_START);
  }

  // 供 Client 调用：减少保活引用，归零时停止服务
  public static void release(Context context) {
    if (refCount > 0) refCount--;
    if (refCount == 0) start(context, ACTION_STOP);
  }

  private static void start(Context context, String action) {
    Intent intent = new Intent(context, KeepAliveService.class);
    intent.putExtra("action", action);
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        context.startForegroundService(intent);
      else
        context.startService(intent);
    } catch (Exception ignored) {
    }
  }

  @Override
  public void onCreate() {
    super.onCreate();
    acquireLocks();
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    // 前台服务必须在启动后尽快调用 startForeground（API 26+ 5 秒内），否则系统杀进程
    startForeground(NOTIFICATION_ID, buildNotification());
    String action = intent == null ? null : intent.getStringExtra("action");
    if (ACTION_STOP.equals(action)) {
      if (refCount <= 0) {
        stopSelf();
      }
    }
    // 被系统杀死后不自动重建（连接已经没了，重建无意义）
    return START_NOT_STICKY;
  }

  private void acquireLocks() {
    try {
      PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
      if (pm != null) {
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "easycontrol:cast_keepalive");
        wakeLock.setReferenceCounted(false);
        wakeLock.acquire();
      }
    } catch (Exception ignored) {
    }
    try {
      WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
      if (wm != null) {
        int lockType = Build.VERSION.SDK_INT >= Build.VERSION_CODES.HONEYCOMB_MR2
          ? WifiManager.WIFI_MODE_FULL_HIGH_PERF : WifiManager.WIFI_MODE_FULL;
        wifiLock = wm.createWifiLock(lockType, "easycontrol:cast_keepalive");
        wifiLock.setReferenceCounted(false);
        wifiLock.acquire();
      }
    } catch (Exception ignored) {
    }
  }

  private void releaseLocks() {
    try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) { }
    try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Exception ignored) { }
    wakeLock = null;
    wifiLock = null;
  }

  private Notification buildNotification() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      NotificationChannel channel = new NotificationChannel(
        CHANNEL_ID, getString(R.string.keepalive_channel_name), NotificationManager.IMPORTANCE_LOW);
      NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
      if (nm != null) nm.createNotificationChannel(channel);
    }
    Intent openIntent = new Intent(this, MainActivity.class);
    openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent,
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
        ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        : PendingIntent.FLAG_UPDATE_CURRENT);
    Notification.Builder builder;
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      builder = new Notification.Builder(this, CHANNEL_ID);
    } else {
      builder = new Notification.Builder(this);
    }
    return builder
      .setSmallIcon(R.mipmap.ic_launcher)
      .setContentTitle(getString(R.string.keepalive_notification_title))
      .setContentText(getString(R.string.keepalive_notification_text))
      .setContentIntent(pi)
      .setOngoing(true)
      .build();
  }

  @Override
  public void onDestroy() {
    releaseLocks();
    super.onDestroy();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
