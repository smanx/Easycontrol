/*
 * 独立入口：由 app_process 启动，输出被控端所有应用（包名 + 应用名称）。
 * 输出格式每行：APP|<包名>|<应用名称>
 * 主控端据此在下拉列表中同时显示包名与名称，并支持模糊匹配。
 */
package top.saymzx.easycontrol.server.helper;

public final class AppListHelper {

  // stdout 在此环境被以 UTF-16 编码，中文会乱码；改为写 UTF-8 临时文件，主控端用 adb cat 读取
  private static final java.util.List<String> lines = new java.util.ArrayList<>();

  private static void out(String s) {
    lines.add(s);
  }

  public static void main(String[] args) {
    try {
      // app_process 的主线程默认没有 Looper，创建系统 Context 需要先准备 Looper
      try { android.os.Looper.prepare(); } catch (Throwable ignored) { }
      android.content.Context context = null;
      // 方式1：AppGlobals.getInitialApplication()
      try {
        Class<?> appGlobals = Class.forName("android.app.AppGlobals");
        Object app = appGlobals.getMethod("getInitialApplication").invoke(null);
        if (app instanceof android.content.Context) context = (android.content.Context) app;
      } catch (Throwable ignored) { }
      // 方式2：ActivityThread.systemMain + getSystemContext
      if (context == null) {
        Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
        Object activityThread = activityThreadClass.getMethod("systemMain").invoke(null);
        context = (android.content.Context) activityThreadClass.getMethod("getSystemContext").invoke(activityThread);
      }
      if (context == null) throw new IllegalStateException("no context");
      android.content.pm.PackageManager pm = context.getPackageManager();
      java.util.List<android.content.pm.ApplicationInfo> apps = pm.getInstalledApplications(0);
      for (android.content.pm.ApplicationInfo app : apps) {
        String name = "";
        try {
          CharSequence label = pm.getApplicationLabel(app);
          if (label != null) name = label.toString();
        } catch (Throwable ignored) {
        }
        // 去掉可能导致解析错乱的换行/竖线
        name = name.replace("\n", " ").replace("\r", " ").replace("|", " ");
        out("APP|" + app.packageName + "|" + name);
      }
    } catch (Throwable t) {
      Throwable root = t;
      while (root.getCause() != null) root = root.getCause();
      out("ERR|" + root.getClass().getName() + ": " + (root.getMessage() == null ? "" : root.getMessage()));
    } finally {
      // 写 UTF-8 文件（stdout 通道会破坏中文编码）
      java.io.FileOutputStream fos = null;
      try {
        fos = new java.io.FileOutputStream("/data/local/tmp/easycontrol_applist.txt");
        for (String line : lines) fos.write((line + "\n").getBytes("UTF-8"));
      } catch (Throwable ignored) {
      } finally {
        if (fos != null) try { fos.close(); } catch (Throwable ignored) { }
      }
    }
  }
}
