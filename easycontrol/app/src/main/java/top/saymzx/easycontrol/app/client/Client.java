package top.saymzx.easycontrol.app.client;

import android.app.Dialog;
import android.util.Pair;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Objects;

import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.client.tools.ClientPlayer;
import top.saymzx.easycontrol.app.client.tools.ClientStream;
import top.saymzx.easycontrol.app.client.tools.ControlPacket;
import top.saymzx.easycontrol.app.databinding.ItemLoadingBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;

public class Client {
  private static final HashMap<String, Client> allClient = new HashMap<>();
  private boolean isClosed = false;

  // 组件
  private ClientStream clientStream = null;
  private ClientController clientController = null;
  private ClientPlayer clientPlayer = null;
  private Device device;

  public Client(Device device) {
    if (allClient.containsKey(device.uuid)) return;
    this.device = device;
    Pair<ItemLoadingBinding, Dialog> loading = ViewTools.createLoading(AppData.mainActivity);
    loading.second.show();
    // 连接
    clientStream = new ClientStream(device, bool -> {
      if (bool) {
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
      if (loading.second.isShowing()) loading.second.cancel();
    });
  }

  public static void startDevice(Device device) {
    if (device == null) return;
    Client client = allClient.get(device.uuid);
    if (client != null) {
      // 设备仍在投屏中（例如当前处于小窗/迷你窗），此时重新点击投屏不应静默忽略，
      // 而应把已有的画面重新唤出为全屏，否则用户会感觉“点了没反应”。
      if (client.clientController != null && !client.isClosed) {
        // 按设备原有的“连接时进入的界面”设置重新唤出画面
        client.clientController.handleAction(device.changeToFullOnConnect ? "changeToFull" : "changeToSmall", null, 0);
      }
      return;
    }
    new Client(device);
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
    // 临时设备
    boolean isTempDevice = device.isTempDevice();
    // 更新数据库
    if (!isTempDevice) AppData.dbHelper.update(device);
    allClient.remove(device.uuid);
    // 运行断开时操作：用独立 ADB 连接执行，不走即将关闭的 scrcpy control 通道。
    // 之前通过 handleAction 异步 post 到 handler，紧接着就关闭了组件，消息来不及发出去导致失效。
    if (!isTempDevice) {
      // 延迟执行：断开瞬间 server cleanUp 会熄屏（power_off_on_close），系统也可能因解锁/媒体路由点亮屏幕，
      // 这些动作时序不可控。等它们都完成后（约 1.5s）再执行断开时操作，确保是最后一步、不被覆盖。
      if (device.lockOnClose) {
        // 断开时锁定：延时后若屏幕还亮着则按电源键熄屏锁定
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
