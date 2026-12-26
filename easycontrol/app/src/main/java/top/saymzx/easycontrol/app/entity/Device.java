package top.saymzx.easycontrol.app.entity;

import java.util.Objects;

public class Device {
  public static final int TYPE_NETWORK = 1;
  public static final int TYPE_LINK = 2;
  public final String uuid;
  public final int type;
  public String name;
  public String address = "";
  public String startApp = "";
  // 自定义虚拟屏 PPI（density），0=使用被控端默认
  public int ppi = 0;
  public int adbPort = 5555;
  public int serverPort = 25166;
  public boolean listenClip=true;
  public boolean isAudio = false;
  // 画面最大边长（控制清晰度）：0 = 跟随分辨率（scrcpy max_size=0，不缩放）
  public int maxSize = 0;
  // 码流最大宽度：独立限制视频码流分辨率（长边上限），0 = 不限制/跟随目标分辨率。
  // 与目标渲染分辨率（customResolutionWidth/Height）解耦，可单独压低编码码流清晰度。
  public int streamMaxWidth = 0;
  public int maxFps = 60;
  public int maxVideoBit = 10;
  public boolean useH265 = false;
  public boolean connectOnStart = false;
  public boolean customResolutionOnConnect = false;
  public boolean wakeOnConnect = true;
  public boolean lightOffOnConnect = false;
  public boolean showNavBarOnConnect = true;
  public boolean changeToFullOnConnect = false;
  public boolean keepWakeOnRunning = true;
  public boolean changeResolutionOnRunning = false;
  // 拖拽自适应：仅扩展屏/单应用生效。开启后虚拟屏分辨率=本机真实分辨率，小窗拖动时实时改虚拟屏分辨率
  public boolean dragResize = false;
  public boolean smallToMiniOnRunning = false;
  public boolean fullToMiniOnRunning = true;
  public boolean miniTimeoutOnRunning = false;
  // 【旧字段，仅用于数据库升级迁移，UI 与运行时不再使用】
  public boolean lockOnClose = false;
  public boolean screenOffOnClose = false;
  public boolean lightOnClose = false;
  // 自动重连
  public boolean reconnectOnClose = false;
  // ===== 连接后 ADB 操作（非工具，独立 ADB 连接执行）=====
  // 亮屏/熄屏互斥（背光层），锁屏/解锁互斥（keyguard 层）
  public boolean wakeOnConnectAdb = false;   // 连接后亮屏
  public boolean sleepOnConnectAdb = false;  // 连接后熄屏
  public boolean lockOnConnectAdb = false;   // 连接后锁屏
  public boolean unlockOnConnectAdb = false; // 连接后解锁
  public int connectOpDelay = 2;             // 连接后操作延迟（秒）
  // ===== 断开后 ADB 操作（非工具，独立 ADB 连接执行）=====
  public boolean wakeOnCloseAdb = false;     // 断开后亮屏
  public boolean sleepOnCloseAdb = false;    // 断开后熄屏
  public boolean lockOnCloseAdb = false;     // 断开后锁屏
  public boolean unlockOnCloseAdb = false;   // 断开后解锁
  // 断开时操作延迟（秒）：断开后等待 server cleanUp 完成再判断屏幕状态，默认 2 秒
  public int closeDelay = 2;
  // 宽高都留空时默认不生效；宽高都填写后自动生效（0 表示该参数为空）
  public int customResolutionWidth = 0;
  public int customResolutionHeight = 0;
  public int smallX = 200;
  public int smallY = 200;
  public int smallLength = 800;
  public int smallXLan = 200;
  public int smallYLan = 200;
  public int smallLengthLan = 800;
  public int miniX = 0;
  public int miniY = 200;
  // 设备列表排序序号（拖动排序后持久化）
  public int sortOrder = 0;

  // ===== 投屏方式选择（运行时字段，不写数据库）=====
  // 镜像 / 空扩展屏(虚拟屏无应用) / 单应用(虚拟屏+指定应用)
  public int castMode = CastMode.MIRROR;
  // 临时投屏配置：由投屏方式选择临时 clone 出来，close 时不写回设备默认配置
  public boolean ephemeral = false;
  // 设备身份 id：同一设备可有多个投屏实例，每个实例 uuid 不同，但 originUuid 相同（不写数据库）
  public String originUuid = null;

  public Device(String uuid, int type) {
    this.uuid = uuid;
    this.type = type;
    this.name = uuid;
  }

  // 设备身份 id：clone 出来的实例返回原始设备 uuid，否则返回自身 uuid
  public String getOriginUuid() {
    return originUuid == null ? uuid : originUuid;
  }

  public boolean isNetworkDevice() {
    return type == TYPE_NETWORK;
  }

  public boolean isLinkDevice() {
    return type == TYPE_LINK;
  }

  public boolean isTempDevice() {
    return Objects.equals(name, "----");
  }

  public Device clone(String uuid) {
    Device newDevice = new Device(uuid, type);
    newDevice.name = name;
    newDevice.address = address;
    newDevice.startApp = startApp;
    newDevice.ppi = ppi;
    newDevice.adbPort = adbPort;
    newDevice.serverPort = serverPort;
    newDevice.listenClip = listenClip;
    newDevice.isAudio = isAudio;
    newDevice.maxSize = maxSize;
    newDevice.streamMaxWidth = streamMaxWidth;
    newDevice.maxFps = maxFps;
    newDevice.maxVideoBit = maxVideoBit;
    newDevice.useH265 = useH265;
    newDevice.connectOnStart = connectOnStart;
    newDevice.customResolutionOnConnect = customResolutionOnConnect;
    newDevice.wakeOnConnect = wakeOnConnect;
    newDevice.lightOffOnConnect = lightOffOnConnect;
    newDevice.showNavBarOnConnect = showNavBarOnConnect;
    newDevice.changeToFullOnConnect = changeToFullOnConnect;
    newDevice.keepWakeOnRunning = keepWakeOnRunning;
    newDevice.changeResolutionOnRunning = changeResolutionOnRunning;
    newDevice.dragResize = dragResize;
    newDevice.smallToMiniOnRunning = smallToMiniOnRunning;
    newDevice.fullToMiniOnRunning = fullToMiniOnRunning;
    newDevice.miniTimeoutOnRunning = miniTimeoutOnRunning;
    newDevice.lockOnClose = lockOnClose;
    newDevice.screenOffOnClose = screenOffOnClose;
    newDevice.lightOnClose = lightOnClose;
    newDevice.reconnectOnClose = reconnectOnClose;
    newDevice.wakeOnConnectAdb = wakeOnConnectAdb;
    newDevice.sleepOnConnectAdb = sleepOnConnectAdb;
    newDevice.lockOnConnectAdb = lockOnConnectAdb;
    newDevice.unlockOnConnectAdb = unlockOnConnectAdb;
    newDevice.connectOpDelay = connectOpDelay;
    newDevice.wakeOnCloseAdb = wakeOnCloseAdb;
    newDevice.sleepOnCloseAdb = sleepOnCloseAdb;
    newDevice.lockOnCloseAdb = lockOnCloseAdb;
    newDevice.unlockOnCloseAdb = unlockOnCloseAdb;
    newDevice.closeDelay = closeDelay;

    newDevice.customResolutionWidth = customResolutionWidth;
    newDevice.customResolutionHeight = customResolutionHeight;
    newDevice.smallX = smallX;
    newDevice.smallY = smallY;
    newDevice.smallLength = smallLength;
    newDevice.smallXLan = smallXLan;
    newDevice.smallYLan = smallYLan;
    newDevice.smallLengthLan = smallLengthLan;
    newDevice.miniX = miniX;
    newDevice.miniY = miniY;
    newDevice.sortOrder = sortOrder;
    newDevice.castMode = castMode;
    newDevice.ephemeral = ephemeral;
    newDevice.originUuid = getOriginUuid();
    return newDevice;
  }
}
