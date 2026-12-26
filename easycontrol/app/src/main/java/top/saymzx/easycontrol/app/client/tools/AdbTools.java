package top.saymzx.easycontrol.app.client.tools;

import android.hardware.usb.UsbDevice;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.UUID;
import java.util.regex.Pattern;

import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.helper.PublicTools;

public class AdbTools {
  private static final HashMap<String, Adb> allAdbConnect = new HashMap<>();
  // 投屏串流使用的 ADB 单包上限：比文件传输的 1MB 小，避免一次灌入多帧削弱流控、增加画面/音频缓冲延迟
  public static final int CAST_ADB_MAX_DATA = 64 * 1024;
  // 投屏 TCP 连接使用大收发缓冲 2MB：Nova 2S（Android 9/WiFi）实测 64KB 会触发 TCP 零窗口长时间停顿、
  // 512KB 仍偶发卡顿；加大缓冲余量避免瞬时读取抖动放大成数秒停顿
  public static final int CAST_TCP_BUFFER = 2 * 1024 * 1024;
  public static final ArrayList<Device> devicesList = new ArrayList<>();
  public static final HashMap<String, UsbDevice> usbDevicesList = new HashMap<>();

  // 连接ADB（复用缓存连接）
  public static Adb connectADB(Device device) throws Exception {
    String addressId = device.isLinkDevice() ? device.address : device.address + ":" + device.adbPort;
    Adb adb = allAdbConnect.get(addressId);
    if (adb == null || adb.isClosed()) {
      adb = newAdb(device);
      allAdbConnect.put(addressId, adb);
    }
    return adb;
  }

  // 新建一条独立 ADB 连接（不进缓存）。用于 scrcpy 控制通道分离：
  // 让 control 走独立的 TCP 连接，避免被 video/audio 的大流量和 OKAY 包队头阻塞，降低操控延迟。
  public static Adb newAdb(Device device) throws Exception {
    return newAdb(device, 0);
  }

  // maxData：TCP ADB 声明的最大包大小；0=默认（文件传输用 1MB；投屏应传 CAST_ADB_MAX_DATA）
  public static Adb newAdb(Device device, int maxData) throws Exception {
    return newAdb(device, maxData, 0);
  }

  public static Adb newAdb(Device device, int maxData, int socketBufferSize) throws Exception {
    return newAdb(device, maxData, socketBufferSize, 0);
  }

  public static Adb newAdb(Device device, int maxData, int socketBufferSize, int readTimeoutMs) throws Exception {
    if (device.isLinkDevice()) return new Adb(usbDevicesList.get(device.address), AppData.keyPair);
    return new Adb(PublicTools.getIp(device.address), device.adbPort, AppData.keyPair, maxData, socketBufferSize, readTimeoutMs);
  }

  public static void runOnceCmd(Device device, String cmd, MyInterface.MyFunctionBoolean handle) {
    new Thread(() -> {
      try {
        Adb adb = connectADB(device);
        adb.runAdbCmd(cmd);
        handle.run(true);
      } catch (Exception ignored) {
        handle.run(false);
      }
    }).start();
  }

  // 获取被控端所有应用（包名 + 应用名称），通过 app_process 运行 AppListHelper 反射 PackageManager
  public static void getAppList(Device device, MyInterface.MyFunctionString handle) {
    new Thread(() -> {
      try {
        Adb adb = connectADB(device);
        // 用专用路径每次强制推送，避免投屏时推送的旧版 jar（不含 AppListHelper）被复用导致找不到类
        String jarPath = "/data/local/tmp/easycontrol_applist_helper.jar";
        adb.runAdbCmd("rm -f " + jarPath);
        adb.pushFile(AppData.applicationContext.getResources().openRawResource(top.saymzx.easycontrol.app.R.raw.easycontrol_server), jarPath, null);
        String resultFile = "/data/local/tmp/easycontrol_applist.txt";
        adb.runAdbCmd("rm -f " + resultFile);
        adb.runAdbCmd("app_process -Djava.class.path=" + jarPath + " / top.saymzx.easycontrol.server.helper.AppListHelper");
        // stdout 会把中文编码成 UTF-16，改从 UTF-8 结果文件读取
        String output = adb.runAdbCmdUtf8("cat " + resultFile + " 2>/dev/null");
        AppData.uiHandler.post(() -> handle.run(output));
      } catch (Exception e) {
        AppData.uiHandler.post(() -> handle.run(null));
      }
    }).start();
  }

  public static void restartOnTcpip(Device device, MyInterface.MyFunctionBoolean handle) {
    new Thread(() -> {
      try {
        Adb adb = connectADB(device);
        String output = adb.restartOnTcpip(5555);
        handle.run(output.contains("restarting"));
      } catch (Exception ignored) {
        handle.run(false);
      }
    }).start();
  }

  public static void pushFile(Device device, InputStream file, String fileName, MyInterface.MyFunctionInt handleProcess) {
    new Thread(() -> {
      Adb adb = null;
      try {
        String tempFileName = fileName;
        // 临时独立 ADB 通道传输文件，避免占用常驻/投屏通道
        adb = newAdb(device);
        // 因为糟糕的ADB，如果使用中文名的话，会崩溃，所以此处使用随机名词
        if (!Pattern.compile("^[a-zA-Z0-9\\(\\)\\-\\_\\[\\]\\.]+$").matcher(tempFileName).matches()) {
          int dotIndex = tempFileName.lastIndexOf(".");
          tempFileName = UUID.randomUUID() + (dotIndex == -1 ? "" : tempFileName.substring(dotIndex));
        }
        adb.pushFile(file, "/sdcard/Download/Easycontrol/" + tempFileName, handleProcess);
      } catch (Exception ignored) {
        handleProcess.run(-1);
      } finally {
        if (adb != null) adb.close();
      }
    }).start();
  }

  // 安装 APK 到被控端：专用 ADB 通道推送临时文件再 pm install，完成后关闭通道
  public static void installApk(Device device, InputStream apk, MyInterface.MyFunctionBoolean handle) {
    new Thread(() -> {
      Adb adb = null;
      try {
        adb = newAdb(device);
        String remote = "/data/local/tmp/easycontrol_install_" + UUID.randomUUID() + ".apk";
        adb.pushFile(apk, remote, null);
        adb.runAdbCmd("chmod 644 " + remote);
        // -r 覆盖安装，-t 允许测试包
        String result = adb.runAdbCmd("pm install -r -t " + remote);
        adb.runAdbCmd("rm -f " + remote);
        boolean ok = result != null && result.toLowerCase().contains("success");
        AppData.uiHandler.post(() -> handle.run(ok));
      } catch (Exception e) {
        AppData.uiHandler.post(() -> handle.run(false));
      } finally {
        if (adb != null) adb.close();
      }
    }).start();
  }

  // 获取被控端某个包的 APK 路径：pm path <pkg> 输出 "package:/data/app/.../base.apk"
  public static String getApkPath(Device device, String pkg) throws Exception {
    Adb adb = connectADB(device);
    String out = adb.runAdbCmd("pm path " + pkg);
    return parseApkPath(out);
  }

  private static String parseApkPath(String out) {
    if (out == null) return null;
    for (String line : out.split("\\r?\\n")) {
      String s = line.trim();
      if (s.startsWith("package:")) return s.substring("package:".length()).trim();
    }
    return null;
  }

  // 从被控端拉取某个包的 APK 到本地输出流（导出/安装到本机）：使用专用 ADB 通道，完成后关闭
  public static void pullApk(Device device, String pkg, java.io.OutputStream out, MyInterface.MyFunctionBoolean handle) {
    new Thread(() -> {
      final long PULL_STALL_TIMEOUT_MS = 30000L;
      final java.util.concurrent.atomic.AtomicReference<Adb> adbRef = new java.util.concurrent.atomic.AtomicReference<>();
      final java.util.concurrent.atomic.AtomicLong lastProgressMs = new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
      final java.util.concurrent.atomic.AtomicBoolean finished = new java.util.concurrent.atomic.AtomicBoolean(false);
      // 看门狗：真机上若 adbd/同步通道在发送前或传输中失联，read 可能永久阻塞导致 loading 一直转圈；
      // 30 秒内没有任何字节进度（pullFile 每收到一个 sync DATA 块都会回调 onActivity）则主动关闭连接，
      // 让上层按失败结束 loading。进度按字节块更新而非每 MB，避免慢速链路第一 MB 未到 30s 就被误杀。
      Thread watchdog = new Thread(() -> {
        try {
          while (!finished.get()) {
            Thread.sleep(1000);
            Adb cur = adbRef.get();
            if (cur != null && System.currentTimeMillis() - lastProgressMs.get() > PULL_STALL_TIMEOUT_MS) {
              android.util.Log.e("Easycontrol_pull", "pull stalled > " + PULL_STALL_TIMEOUT_MS + "ms, closing: " + pkg);
              cur.close();
              break;
            }
          }
        } catch (InterruptedException ignored) {
        }
      }, "adb-pull-watchdog");
      watchdog.setDaemon(true);
      watchdog.start();
      Adb adb = null;
      boolean ok = false;
      try {
        android.util.Log.i("Easycontrol_pull", "start pkg=" + pkg);
        // 拉取连接开启 25s SO_TIMEOUT：握手/等 pm path/等 sync 数据时长时间无任何字节直接超时异常，
        // 不会卡死在 channel.read 上（看门狗是第二道兜底）。
        adb = newAdb(device, 0, 0, 25000);
        adbRef.set(adb);
        lastProgressMs.set(System.currentTimeMillis());
        long tPath = System.currentTimeMillis();
        String path = parseApkPath(adb.runAdbCmd("pm path " + pkg));
        android.util.Log.i("Easycontrol_pull", "pm path (" + (System.currentTimeMillis() - tPath) + "ms): " + path);
        if (path == null || path.isEmpty()) {
          android.util.Log.e("Easycontrol_pull", "pm path empty for " + pkg);
        } else {
          lastProgressMs.set(System.currentTimeMillis());
          adb.pullFile(path, out, null, () -> lastProgressMs.set(System.currentTimeMillis()));
          ok = true;
          android.util.Log.i("Easycontrol_pull", "pull success pkg=" + pkg);
        }
      } catch (Throwable e) {
        android.util.Log.e("Easycontrol_pull", "pullApk failed: " + pkg, e);
      } finally {
        finished.set(true);
        watchdog.interrupt();
        try {
          out.close();
        } catch (Exception ignored) {
        }
        if (adb != null) adb.close();
      }
      final boolean result = ok;
      AppData.uiHandler.post(() -> handle.run(result));
    }).start();
  }
}
