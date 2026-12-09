package top.saymzx.easycontrol.app.client;

import android.app.Dialog;
import android.util.Pair;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Objects;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.client.tools.ClientPlayer;
import top.saymzx.easycontrol.app.client.tools.ClientStream;
import top.saymzx.easycontrol.app.client.tools.ControlPacket;
import top.saymzx.easycontrol.app.databinding.ItemLoadingBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;

public class Client {
  private static final HashMap<String, Client> allClient = new HashMap<>();
  // 自动重连冷却：避免后台被 ROM 反复切断时疯狂重连
  private static final HashMap<String, Long> lastReconnectTime = new HashMap<>();
  private static final long RECONNECT_COOLDOWN_MS = 10000;
  private boolean isClosed = false;

  // 组件
  private ClientStream clientStream = null;
  private ClientController clientController = null;
  private ClientPlayer clientPlayer = null;
  private Device device;
  // 连接结果回调（成功 true / 失败 false），供投屏方式选择界面决定何时关闭
  private MyInterface.MyFunctionBoolean connectCallback = null;

  public Client(Device device) {
    this(device, null);
  }

  // 带连接结果回调：连接成功/失败时通知调用方
  public Client(Device device, Integer maxSizeOverride, MyInterface.MyFunctionBoolean callback) {
    this(device, maxSizeOverride, callback, null);
  }

  // loadingHost：loading 依附的 Activity（从投屏选择界面发起时传该界面，避免 loading 被盖住）
  public Client(Device device, Integer maxSizeOverride, MyInterface.MyFunctionBoolean callback, android.app.Activity loadingHost) {
    this.connectCallback = callback;
    doConnect(device, maxSizeOverride, loadingHost);
  }

  // maxSizeOverride：连接前预检+用户弹框决定后的有效 max_size（null=按 device 原配置）
  public Client(Device device, Integer maxSizeOverride) {
    doConnect(device, maxSizeOverride, null);
  }

  private void doConnect(Device device, Integer maxSizeOverride, android.app.Activity loadingHost) {
    if (allClient.containsKey(device.uuid)) return;
    this.device = device;
    // loading 依附发起投屏的界面，确保可见；未指定时用 mainActivity（自启动等入口）
    android.app.Activity host = loadingHost != null ? loadingHost : AppData.mainActivity;
    Pair<ItemLoadingBinding, Dialog> loading = ViewTools.createLoading(host);
    loading.second.show();
    // 连接
    clientStream = new ClientStream(device, bool -> {
      if (bool) {
        // 通知调用方连接成功
        if (connectCallback != null) connectCallback.run(true);
        // 投屏保活：提升进程优先级，防止后台期间 ADB socket 被系统重置导致断连
        KeepAliveService.acquire(AppData.applicationContext);
        allClient.put(device.uuid, this);
        // 控制器、播放器
        clientController = new ClientController(device, clientStream, () -> clientPlayer = new ClientPlayer(device.uuid, clientStream));
        // 临时设备
        boolean isTempDevice = device.isTempDevice();
        // 启动界面
        clientController.handleAction(device.changeToFullOnConnect ? "changeToFull" : "changeToSmall", null, 0);
        // 运行启动时操作
        if (device.customResolutionOnConnect) clientController.handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent(device.customResolutionWidth, device.customResolutionHeight), 0);
        // “连接时唤醒”与“连接时关闭背光”语义冲突：若选了关背光，就跳过唤醒，
        // 否则会先亮屏再黑屏（唤醒默认开启）。关屏延迟也去掉，连接后直接熄屏。
        // 连接时唤醒：关背光（turnScreenOff）已由 ScrcpyPlayer 在视频流就绪后用 scrcpy 原生
        // SET_DISPLAY_POWER 处理并靠 cleanup 恢复；这里只在不需要关屏时执行唤醒，
        // 避免“先亮屏再黑屏”。
        if (!isTempDevice && device.wakeOnConnect && !device.lightOffOnConnect) clientController.handleAction("buttonWake", null, 0);
      }
      if (!bool) {
        // 虚拟屏模式失败多为被控端 Android 15 的 ADD_TRUSTED_DISPLAY 权限限制
        if (device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR) {
          AppData.uiHandler.post(() -> android.widget.Toast.makeText(
            AppData.applicationContext, R.string.toast_virtual_display_fail, android.widget.Toast.LENGTH_LONG).show());
        }
        if (connectCallback != null) connectCallback.run(false);
      }
      if (loading.second.isShowing()) loading.second.cancel();
    }, maxSizeOverride);
  }

  public static void startDevice(Device device) {
    startDevice(device, null);
  }

  // 带连接结果回调的启动入口
  public static void startDevice(Device device, MyInterface.MyFunctionBoolean callback) {
    startDevice(device, callback, null);
  }

  // 带 loading 宿主的启动入口：host 为发起投屏的 Activity，保证 loading 可见
  public static void startDevice(Device device, MyInterface.MyFunctionBoolean callback, android.app.Activity host) {
    if (device == null) return;
    Client client = allClient.get(device.uuid);
    if (client != null) {
      // 设备仍在投屏中（例如当前处于小窗/迷你窗），此时重新点击投屏不应静默忽略，
      // 而应把已有的画面重新唤出为全屏，否则用户会感觉“点了没反应”。
      if (client.clientController != null && !client.isClosed) {
        // 按设备原有的“连接时进入的界面”设置重新唤出画面
        client.clientController.handleAction(device.changeToFullOnConnect ? "changeToFull" : "changeToSmall", null, 0);
        if (callback != null) callback.run(true); // 已在投屏，视为成功
      } else if (callback != null) callback.run(false);
      return;
    }
    // 连接前预检：镜像投屏时若被控端画面超过本机解码上限，弹框询问是否降低画质。
    // 只在镜像投屏（startApp 为空）判断；单应用投屏尺寸由自定义分辨率控制，不参与。
    preCheckQuality(device, callback, host);
  }

  // 连接被系统切断后自动重连（带冷却），不弹误导的"连接断开"错误。
  // 由 ClientController.otherService 检测到 control 流关闭时调用。
  public static void requestReconnect(String uuid) {
    Long last = lastReconnectTime.get(uuid);
    long now = System.currentTimeMillis();
    if (last != null && now - last < RECONNECT_COOLDOWN_MS) return;
    lastReconnectTime.put(uuid, now);
    Client client = allClient.get(uuid);
    if (client == null || client.isClosed) return;
    final Device device = client.device;
    // 清理旧连接（传 null 避免弹"连接断开"错误），再重新连接
    AppData.uiHandler.post(() -> {
      client.close(null);
      startDevice(device);
    });
  }

  // 预检分辨率是否需要降低，需要则在 UI 线程弹框，用户选择后再真正连接。
  private static void preCheckQuality(Device device, MyInterface.MyFunctionBoolean callback, android.app.Activity host) {
    boolean isMirror = device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
    if (!isMirror) {
      new Client(device, null, callback, host);
      return;
    }
    new Thread(() -> {
      Integer effectiveMaxSize = null; // null=按 device 原配置（不降低）
      int decoderMax = top.saymzx.easycontrol.app.client.decode.DecodecTools.getVideoDecoderMaxDimension(device.useH265);
      try {
        int targetLong = 0;
        if (device.maxSize > 0) {
          // 用户手动设了分辨率：目标长边即为该值
          targetLong = device.maxSize;
        } else {
          // 跟随分辨率：读被控端主屏长边（wm size 输出如 "Physical size: 1080x2400"）
          top.saymzx.easycontrol.app.adb.Adb adb = AdbTools.connectADB(device);
          String size = adb.runAdbCmd("wm size");
          targetLong = parseWmSizeLong(size);
        }
        if (decoderMax > 0 && targetLong > decoderMax) {
          final int limit = decoderMax;
          // 需要降低：在 UI 线程弹框询问，阻塞等待用户选择
          final int[] decision = {0};       // 1=降低, 2=不降低
          final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
          AppData.uiHandler.post(() -> {
            try {
              android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(AppData.mainActivity)
                .setTitle(top.saymzx.easycontrol.app.R.string.reduce_title)
                .setMessage(AppData.mainActivity.getString(top.saymzx.easycontrol.app.R.string.reduce_message, limit))
                .setCancelable(false)
                .setPositiveButton(top.saymzx.easycontrol.app.R.string.reduce_yes, (d, w) -> {
                  decision[0] = 1;
                  latch.countDown();
                })
                .setNegativeButton(top.saymzx.easycontrol.app.R.string.reduce_no, (d, w) -> {
                  decision[0] = 2;
                  latch.countDown();
                })
                .create();
              // 弹框因任何原因消失（Activity 销毁/旋转等）都必须释放阻塞，否则后台线程永久卡死
              dialog.setOnDismissListener(d -> latch.countDown());
              dialog.show();
            } catch (Exception e) {
              latch.countDown(); // 弹框失败也要释放
            }
          });
          // 带超时等待：即使弹框异常，也不会永久阻塞后台线程
          latch.await(60, java.util.concurrent.TimeUnit.SECONDS);
          if (decision[0] == 1) effectiveMaxSize = decoderMax; // 用户同意降低
          // 不降低或超时/弹框消失：effectiveMaxSize 保持 null，按原配置（可能黑屏，用户已知情）
        }
      } catch (Exception ignored) {
        // 预检失败：不干预，按原配置连接
      }
      final Integer finalMax = effectiveMaxSize;
      AppData.uiHandler.post(() -> new Client(device, finalMax, callback, host));
    }, "easycontrol-precheck").start();
  }

  // 从 "wm size" 输出解析长边（取 Physical/Override 中的较大边）
  private static int parseWmSizeLong(String output) {
    if (output == null) return 0;
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)\\s*x\\s*(\\d+)").matcher(output);
    int max = 0;
    while (m.find()) {
      try {
        max = Math.max(max, Math.max(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))));
      } catch (NumberFormatException ignored) {
      }
    }
    return max;
  }

  public static Device getDevice(String uuid) {
    Client client = allClient.get(uuid);
    if (client == null) return null;
    return client.device;
  }

  public static ClientController getClientController(String uuid) {
    Client client = allClient.get(uuid);
    if (client == null) return null;
    return client.clientController;
  }

  public static void sendAction(String uuid, String action, ByteBuffer byteBuffer, int delay) {
    if (action == null || uuid == null) return;
    if (action.equals("start")) {
      for (Device device : AdbTools.devicesList) if (Objects.equals(device.uuid, uuid)) startDevice(device);
    } else {
      Client client = allClient.get(uuid);
      if (client == null) return;
      if (action.equals("close")) {
        client.close(byteBuffer);
      } else {
        if (client.clientController == null) return;
        client.clientController.handleAction(action, byteBuffer, delay);
      }
    }
  }

  private void close(ByteBuffer byteBuffer) {
    if (isClosed) return;
    isClosed = true;
    // 投屏保活：减少引用，最后一个连接断开时停止前台服务、释放锁
    KeepAliveService.release(AppData.applicationContext);
    // 临时设备
    boolean isTempDevice = device.isTempDevice();
    // 更新数据库：ephemeral 是投屏方式选择临时 clone 的配置，不写回设备默认配置
    if (!isTempDevice && !device.ephemeral) AppData.dbHelper.update(device);
    allClient.remove(device.uuid);
    // 运行断开时操作：用独立 ADB 连接执行，不走即将关闭的 scrcpy control 通道。
    // 之前通过 handleAction 异步 post 到 handler，紧接着就关闭了组件，消息来不及发出去导致失效。
    if (!isTempDevice) {
      // 延迟执行：断开瞬间 server cleanUp 会熄屏（power_off_on_close），系统也可能因解锁/媒体路由点亮屏幕，
      // 这些动作时序不可控。等它们都完成后（约 1.5s）再执行断开时操作，确保是最后一步、不被覆盖。
      if (device.lockOnClose) {
        // 断开时锁屏：若屏幕还亮着则按电源键熄灭锁定。
        // 主要靠 ScrcpyStream 的 power_off_on_close 让 server cleanUp 主动熄屏（不点亮），这里做兜底。
        AdbTools.runOnceCmd(device,
          "sleep 1.5; dumpsys power | grep -q 'mWakefulness=Awake' && input keyevent 26", ignored -> { });
      } else if (device.lightOnClose) {
        // 断开时恢复背光：延时后若屏幕已灭（Asleep/Doze）则按电源键点亮
        AdbTools.runOnceCmd(device,
          "sleep 1.5; dumpsys power | grep -Eq 'mWakefulness=(Asleep|Dozing)' && input keyevent 26", ignored -> { });
      }
    }
    // 关闭组件
    if (clientPlayer != null) clientPlayer.close();
    if (clientController != null) clientController.close();
    if (clientStream != null) clientStream.close();
    // 如果设置了自动重连
    if (byteBuffer != null) {
      PublicTools.logToast("Client", new String(byteBuffer.array()), true);
      if (device.reconnectOnClose) startDevice(device);
    }
  }

}
