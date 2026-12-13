package top.saymzx.easycontrol.app.client;

import android.app.Dialog;
import android.util.Pair;

import java.nio.ByteBuffer;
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
  // 多实例下 UI 线程（列表标识 isCasting/onBind）与后台线程（连接回调/close）会并发访问，
  // 用 ConcurrentHashMap 避免遍历时 ConcurrentModificationException 导致闪退。
  private static final java.util.concurrent.ConcurrentHashMap<String, Client> allClient = new java.util.concurrent.ConcurrentHashMap<>();
  // 自动重连冷却：避免后台被 ROM 反复切断时疯狂重连
  private static final java.util.concurrent.ConcurrentHashMap<String, Long> lastReconnectTime = new java.util.concurrent.ConcurrentHashMap<>();
  private static final long RECONNECT_COOLDOWN_MS = 10000;
  // 断线重连前记录的视图状态（1=悬浮图标 2=悬浮窗 3=全屏），重连成功后按此恢复
  private static final java.util.concurrent.ConcurrentHashMap<String, Integer> reconnectViewMode = new java.util.concurrent.ConcurrentHashMap<>();
  private boolean isClosed = false;

  // 组件
  private ClientStream clientStream = null;
  private ClientController clientController = null;
  private ClientPlayer clientPlayer = null;
  private Device device;
  // 连接结果回调（成功 true / 失败 false），供投屏方式选择界面决定何时关闭
  private MyInterface.MyFunctionBoolean connectCallback = null;
  // 当前投屏方式与 APP（用于无缝切换判断）
  private int currentCastMode = top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
  private String currentApp = "";

  public Client(Device device) {
    this(device, null);
  }

  // 带连接结果回调：连接成功/失败时通知调用方
  public Client(Device device, Integer maxSizeOverride, MyInterface.MyFunctionBoolean callback) {
    this(device, maxSizeOverride, callback, null);
  }

  // loadingHost：loading 依附的 Activity（从投屏选择界面发起时传该界面，避免 loading 被盖住）
  public Client(Device device, Integer maxSizeOverride, MyInterface.MyFunctionBoolean callback, android.app.Activity loadingHost) {
    this(device, maxSizeOverride, callback, loadingHost, null);
  }

  // 带外部 loading 的构造：预检阶段已显示 loading，连接阶段复用同一个，避免闪断
  public Client(Device device, Integer maxSizeOverride, MyInterface.MyFunctionBoolean callback, android.app.Activity loadingHost,
                Pair<ItemLoadingBinding, Dialog> reusedLoading) {
    this.connectCallback = callback;
    doConnect(device, maxSizeOverride, loadingHost, reusedLoading);
  }

  // maxSizeOverride：连接前预检+用户弹框决定后的有效 max_size（null=按 device 原配置）
  public Client(Device device, Integer maxSizeOverride) {
    doConnect(device, maxSizeOverride, null, null);
  }

  private void doConnect(Device device, Integer maxSizeOverride, android.app.Activity loadingHost,
                         Pair<ItemLoadingBinding, Dialog> reusedLoading) {
    // 允许同一设备多个实例：不再按 uuid 阻断
    this.device = device;
    // loading 依附发起投屏的界面，确保可见；未指定时用 mainActivity（自启动等入口）
    android.app.Activity host = loadingHost != null ? loadingHost : AppData.mainActivity;
    Pair<ItemLoadingBinding, Dialog> loading = reusedLoading != null ? reusedLoading : ViewTools.createLoading(host);
    if (!loading.second.isShowing()) loading.second.show();
    // 连接
    clientStream = new ClientStream(device, bool -> {
      if (bool) {
        // 记录当前投屏方式与 APP
        currentCastMode = device.castMode;
        currentApp = device.startApp == null ? "" : device.startApp;
        // 通知调用方连接成功
        if (connectCallback != null) connectCallback.run(true);
        // 投屏保活：提升进程优先级，防止后台期间 ADB socket 被系统重置导致断连
        KeepAliveService.acquire(AppData.applicationContext);
        allClient.put(device.uuid, this);
        // 投屏连接建立：刷新设备列表，立即显示投屏中流动边框
        notifyDeviceListUpdated();
        // 控制器、播放器
        clientController = new ClientController(device, clientStream, () -> clientPlayer = new ClientPlayer(device.uuid, clientStream));
        // 临时设备
        boolean isTempDevice = device.isTempDevice();
        // 启动界面：重连时优先恢复断线前的视图状态，否则按连接配置
        Integer savedMode = reconnectViewMode.remove(device.uuid);
        if (savedMode != null && savedMode == 1) clientController.handleAction("changeToMini", null, 0);
        else if (savedMode != null && savedMode == 3) clientController.handleAction("changeToFull", null, 0);
        else clientController.handleAction(device.changeToFullOnConnect ? "changeToFull" : "changeToSmall", null, 0);
        // 运行启动时操作：自定义分辨率仅虚拟屏(扩展屏/单应用)有效。
        // 镜像模式捕获真实主屏，server 收到 TYPE_RESIZE_DISPLAY 会强转 ScreenCapture 失败而崩溃。
        if (device.customResolutionOnConnect && device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR) clientController.handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent(device.customResolutionWidth, device.customResolutionHeight), 0);
        // “连接时唤醒”与“连接时关闭背光”语义冲突：若选了关背光，就跳过唤醒，
        // 否则会先亮屏再黑屏（唤醒默认开启）。关屏延迟也去掉，连接后直接熄屏。
        // 连接时唤醒：关背光（turnScreenOff）已由 ScrcpyPlayer 在视频流就绪后用 scrcpy 原生
        // SET_DISPLAY_POWER 处理并靠 cleanup 恢复；这里只在不需要关屏时执行唤醒，
        // 避免“先亮屏再黑屏”。
        if (!isTempDevice && device.wakeOnConnect && !device.lightOffOnConnect) clientController.handleAction("buttonWake", null, 0);
        // 连接后 ADB 电源操作（非工具，独立 ADB 连接，带延迟）：亮屏/熄屏/锁屏/解锁
        runPowerActions(device, true);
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
    startDevice(device, callback, host, false);
  }

  // 每次调用都新建一个独立投屏实例；同一设备可同时存在多个实例，互不覆盖。
  // forceRebuild 参数保留兼容（配置冲突弹框“使用新配置”走这里），但语义已变为“新建实例”。
  public static void startDevice(Device device, MyInterface.MyFunctionBoolean callback, android.app.Activity host, boolean forceRebuild) {
    if (device == null) return;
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
    // 是否重连只看配置 reconnectOnClose，与充电状态无关：
    // 有配置 → 记录断线前视图状态后重连；无配置 → 关闭连接并弹“连接断开”提示
    final int savedViewMode = client.clientController != null ? client.clientController.viewMode : 0;
    AppData.uiHandler.post(() -> {
      if (device.reconnectOnClose) {
        reconnectViewMode.put(uuid, savedViewMode); // 暂存视图状态，重连成功后恢复
        client.close(null);                         // 静默关闭（不弹断开提示）
        startDevice(device);
      } else {
        // 不重连：弹提示并彻底关闭
        java.nio.ByteBuffer msg = java.nio.ByteBuffer.wrap(
          AppData.applicationContext.getString(R.string.toast_stream_closed).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        client.close(msg);
      }
    });
  }

  // 预检分辨率是否需要降低，需要则在 UI 线程弹框，用户选择后再真正连接。
  private static void preCheckQuality(Device device, MyInterface.MyFunctionBoolean callback, android.app.Activity host) {
    boolean isMirror = device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
    if (!isMirror) {
      new Client(device, null, callback, host);
      return;
    }
    // 点击投屏瞬间就显示 loading（镜像预检耗时，不能等预检完才显示）
    final android.app.Activity dialogHost = host != null ? host : AppData.mainActivity;
    final Pair<ItemLoadingBinding, Dialog>[] earlyLoading = new Pair[]{null};
    final boolean[] loadingShown = {false};
    AppData.uiHandler.post(() -> {
      try {
        earlyLoading[0] = ViewTools.createLoading(dialogHost);
        earlyLoading[0].second.show();
        loadingShown[0] = true;
      } catch (Exception ignored) {
      }
    });
    new Thread(() -> {
      // 等 loading 真正 show 出来再开始预检，避免预检太快导致 loading 晚于连接
      try { Thread.sleep(80); } catch (InterruptedException ignored) {}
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
          // 弹框依附发起投屏的界面（CastActivity），否则会被前台的投屏选择界面盖住，用户看不到、像假死
          AppData.uiHandler.post(() -> {
            try {
              // 询问弹框出现时先隐藏 loading，选完再恢复，避免两者叠加
              if (earlyLoading[0] != null && earlyLoading[0].second.isShowing()) earlyLoading[0].second.dismiss();
              android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(dialogHost)
                .setTitle(top.saymzx.easycontrol.app.R.string.reduce_title)
                .setMessage(dialogHost.getString(top.saymzx.easycontrol.app.R.string.reduce_message, limit))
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
          final boolean needRestore = earlyLoading[0] != null && !earlyLoading[0].second.isShowing();
          if (needRestore) AppData.uiHandler.post(() -> earlyLoading[0].second.show());
          if (decision[0] == 1) effectiveMaxSize = decoderMax; // 用户同意降低
          // 不降低或超时/弹框消失：effectiveMaxSize 保持 null，按原配置（可能黑屏，用户已知情）
        }
      } catch (Exception ignored) {
        // 预检失败：不干预，按原配置连接
      }
      final Integer finalMax = effectiveMaxSize;
      AppData.uiHandler.post(() -> new Client(device, finalMax, callback, host, earlyLoading[0]));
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

  // 通知设备列表刷新“投屏中”标识（连接建立/关闭时调用）
  private static void notifyDeviceListUpdated() {
    AppData.uiHandler.post(() -> {
      android.content.Intent intent = new android.content.Intent(
        top.saymzx.easycontrol.app.helper.MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST);
      intent.setPackage(AppData.applicationContext.getPackageName());
      AppData.applicationContext.sendBroadcast(intent);
    });
  }

  // 按设备身份找任意一个活跃实例（多实例时取第一个）
  private static Client findByOriginUuid(String uuid) {
    for (Client c : allClient.values()) {
      if (!c.isClosed && c.device != null && uuid.equals(c.device.getOriginUuid())) return c;
    }
    return null;
  }

  // 设备是否正在投屏（列表标识用）：按设备身份判断，多实例任一活跃即算投屏中
  public static boolean isCasting(String uuid) {
    return findByOriginUuid(uuid) != null;
  }

  // 当前连接实际生效的配置快照（首次投屏时的配置；无缝切换不更新，符合“上一个应用配置”语义）
  public static Device getCurrentConfig(String uuid) {
    Client client = allClient.get(uuid);
    return client == null || client.isClosed ? null : client.device;
  }

  // 比较“当前连接生效配置”与目标配置的关键启动参数是否一致（这些参数连接建立后不可变）
  public static boolean isSameStreamConfig(String uuid, Device target) {
    Client client = allClient.get(uuid);
    if (client == null || client.isClosed || client.device == null || target == null) return false;
    Device cur = client.device;
    return cur.customResolutionOnConnect == target.customResolutionOnConnect
        && cur.customResolutionWidth == target.customResolutionWidth
        && cur.customResolutionHeight == target.customResolutionHeight
        && cur.maxSize == target.maxSize
        && cur.ppi == target.ppi
        && cur.maxFps == target.maxFps
        && cur.maxVideoBit == target.maxVideoBit
        && cur.useH265 == target.useH265
        && cur.isAudio == target.isAudio;
  }

  public static int getCastMode(String uuid) {
    Client client = allClient.get(uuid);
    return client == null ? -1 : client.currentCastMode;
  }

  public static String getCurrentApp(String uuid) {
    Client client = allClient.get(uuid);
    return client == null ? null : client.currentApp;
  }

  // 无缝切换扩展屏上的 APP：仅发 TYPE_START_APP，不重建数据流
  public static boolean switchApp(String uuid, String pkg) {
    Client client = allClient.get(uuid);
    if (client == null || client.clientController == null || client.isClosed) return false;
    client.currentApp = pkg == null ? "" : pkg;
    if (client.clientPlayer == null) return false;
    if (client.currentApp.isEmpty()) {
      // 空扩展屏：Android 的 HOME 键只会回到主屏、无法作用于虚拟屏；
      // 改为在被控端查默认桌面包名，用 START_APP 在虚拟屏上打开空桌面（会 force-stop 当前 APP），数据流不断
      new Thread(() -> {
        try {
          String out = client.clientStream.runShell(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -n 1 | cut -d/ -f1");
          if (out != null && !out.trim().isEmpty())
            client.clientPlayer.sendControl(
              top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.startApp(out.trim()));
        } catch (Exception ignored) {
        }
      }, "switch-empty-display").start();
      return true;
    }
    // 直接在已有 scrcpy 控制通道发送 START_APP（与首次启动 APP 同一路径），数据流不断
    client.clientPlayer.sendControl(
      top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.startApp(client.currentApp));
    return true;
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

  /**
   * 连接后/断开后的 ADB 电源操作（非工具，走独立 ADB 连接）。
   * 亮屏/熄屏管背光层（KEYCODE_WAKEUP=224 / KEYCODE_SLEEP=223，均幂等）；
   * 锁屏/解锁均用 POWER 键 toggle + 状态判定：按主屏背光(Display State)判断锁定/解锁态——
   * 亮屏(ON)=解锁态、熄屏(OFF)=锁定态；锁屏仅亮屏时按 POWER 熄灭、解锁仅熄屏时按 POWER 点亮，
   * 已是目标态则跳过，避免反复翻转。（部分 ROM 如 ColorOS 的 POWER 只切背光、mWakefulness 恒为 Awake，
   * 故用 Display State 判定更可靠。）两组互斥各自二选一，可各执行一个；带延迟等待状态稳定。
   */
  public static void runPowerActions(Device device, boolean onConnect) {
    if (device == null || device.isTempDevice()) return;
    boolean wake, sleep, lock, unlock;
    int delaySec;
    if (onConnect) {
      wake = device.wakeOnConnectAdb; sleep = device.sleepOnConnectAdb;
      lock = device.lockOnConnectAdb; unlock = device.unlockOnConnectAdb;
      delaySec = device.connectOpDelay;
    } else {
      wake = device.wakeOnCloseAdb; sleep = device.sleepOnCloseAdb;
      lock = device.lockOnCloseAdb; unlock = device.unlockOnCloseAdb;
      delaySec = device.closeDelay;
    }
    if (!wake && !sleep && !lock && !unlock) return;
    if (delaySec < 0 || delaySec > 60) delaySec = 2;
    StringBuilder cmd = new StringBuilder("sleep ").append(delaySec).append("; ");
    // 背光层：亮屏 / 熄屏（互斥，二选一）
    if (wake) cmd.append("input keyevent 224; ");       // KEYCODE_WAKEUP
    else if (sleep) cmd.append("input keyevent 223; "); // KEYCODE_SLEEP
    // 锁屏 / 解锁（互斥，二选一）：均用 POWER 键 toggle，带状态判定避免反复翻转。
    // 用主屏背光状态判断：亮屏(ON)=解锁态、熄屏(OFF)=锁定态（部分 ROM 的 mWakefulness 恒为 Awake，不可靠）。
    // - 锁屏：仅当背光仍亮(ON，解锁态)时才按 POWER 熄灭锁定；已熄屏(OFF)则跳过
    // - 解锁：仅当背光已灭(OFF，锁定态)时才按 POWER 点亮解锁；已亮(ON)则跳过
    final String displayState = "dumpsys display | grep -m1 'Display State='";
    if (lock) cmd.append(displayState).append(" | grep -q 'ON' && input keyevent 26; ");
    else if (unlock) cmd.append(displayState).append(" | grep -q 'OFF' && input keyevent 26; ");
    AdbTools.runOnceCmd(device, cmd.toString(), ignored -> { });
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
    // 投屏连接关闭：刷新设备列表，立即移除投屏中流动边框（无需跳转页面/onResume）
    notifyDeviceListUpdated();
    // 断开后 ADB 电源操作：用独立 ADB 连接执行，不走即将关闭的 scrcpy control 通道。
    runPowerActions(device, false);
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
