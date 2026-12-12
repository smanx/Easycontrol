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
  public int maxFps = 60;
  public int maxVideoBit = 4;
  public boolean useH265 = true;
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
  // 断开时操作三者互斥：锁定（按电源键触发 keyguard）、息屏（仅关背光不锁屏）、恢复背光
  public boolean lockOnClose = false;   // 断开时锁定：默认关闭
  public boolean screenOffOnClose = false; // 断开时息屏：默认关闭（power_off_on_close 关背光，不锁屏）
  public boolean lightOnClose = false;
  public boolean reconnectOnClose = false;
  public int customResolutionWidth = 1080;
  public int customResolutionHeight = 2400;
  public int smallX = 200;
  public int smallY = 200;
  public int smallLength = 800;
  public int smallXLan = 200;
  public int smallYLan = 200;
  public int smallLengthLan = 800;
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

    newDevice.customResolutionWidth = customResolutionWidth;
    newDevice.customResolutionHeight = customResolutionHeight;
    newDevice.smallX = smallX;
    newDevice.smallY = smallY;
    newDevice.smallLength = smallLength;
    newDevice.smallXLan = smallXLan;
    newDevice.smallYLan = smallYLan;
    newDevice.smallLengthLan = smallLengthLan;
    newDevice.miniY = miniY;
    newDevice.sortOrder = sortOrder;
    newDevice.castMode = castMode;
    newDevice.ephemeral = ephemeral;
    newDevice.originUuid = getOriginUuid();
    return newDevice;
  }
}
