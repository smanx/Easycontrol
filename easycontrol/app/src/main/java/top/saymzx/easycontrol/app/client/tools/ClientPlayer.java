package top.saymzx.easycontrol.app.client.tools;

import android.view.Surface;

import java.nio.ByteBuffer;

import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.scrcpy.ScrcpyPlayer;

/**
 * scrcpy 播放器适配层：用 ScrcpyPlayer 替代旧的解码流程，保持对外的 close 接口。
 */
public class ClientPlayer {
  private boolean isClose = false;
  private ScrcpyPlayer scrcpyPlayer;

  public ClientPlayer(String uuid, ClientStream clientStream) {
    if (clientStream == null || clientStream.getScrcpyStream() == null) {
      scrcpyPlayer = null;
      return;
    }
    ClientController controller = Client.getClientController(uuid);
    if (controller == null) {
      scrcpyPlayer = null;
      return;
    }
    try {
      // 注入视频尺寸：驱动触摸坐标换算与画面缩放（scrcpy 方案无 updateVideoSize 消息）
      controller.setScrcpyVideoSize(clientStream.getScrcpyStream().videoWidth, clientStream.getScrcpyStream().videoHeight);
      // 虚拟屏(new_display，单应用/空扩展屏)创建后初始 state=OFF，server 在点亮前不推送任何视频帧；
      // 且单应用的 START_APP 必须在 ScrcpyPlayer 构造的 readFrame 之前发出，否则构造卡在等第一帧、
      // START_APP 永远发不出去，虚拟屏就是「空的扩展屏」。故在 new ScrcpyPlayer 之前用 stream 同步直发：
      // 先点亮虚拟屏，再启动指定应用（此时 control socket 已建立）。
      top.saymzx.easycontrol.app.scrcpy.ScrcpyStream stream = clientStream.getScrcpyStream();
      boolean isMirror = controller.getDevice().castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
      if (!isMirror) {
        stream.writeControl(top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.setDisplayPower(true));
        String pkg = stream.startAppPackage;
        if (pkg != null && !pkg.isEmpty()) {
          stream.writeControl(top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.startApp(pkg));
        }
      }
      Surface surface = controller.getCurrentSurface();
      if (surface == null || !surface.isValid()) throw new Exception("surface not ready");
      // 虚拟屏模式必须传 turnScreenOff=false：否则 ScrcpyPlayer 构造末尾会按 lightOffOnConnect(=1)
      // 再发 SET_DISPLAY_POWER(false) 把刚点亮的虚拟屏关掉，且 server cleanUp 退出时执行
      // powerOffScreen 关闭主屏、触发系统 Dozing —— 这是单应用投屏白屏的根因。
      // 「连接时关背光」只对镜像模式(真实主屏)有意义。
      boolean turnScreenOff = controller.getDevice().lightOffOnConnect && isMirror;
      scrcpyPlayer = new ScrcpyPlayer(stream, surface, controller.getDevice().isAudio, uuid,
        turnScreenOff);
      controller.setClientPlayer(this);
      // 单应用 START_APP 已在上面、readFrame 之前发出（避免构造阻塞导致应用无法启动）。
    } catch (Exception e) {
      PublicTools.logToast("player", "scrcpy: " + e.getMessage(), false);
      scrcpyPlayer = null;
    }
  }

  // 无缝切换 APP：在已有 scrcpy 控制通道上发送 START_APP（不重建数据流）
  public void sendControl(ByteBuffer data) {
    if (scrcpyPlayer != null) scrcpyPlayer.sendControl(data);
  }

  public void updateSurface(Surface surface) {
    if (scrcpyPlayer != null) scrcpyPlayer.setSurface(surface);
  }

  public void onSurfaceDestroyed() {
    if (scrcpyPlayer != null) scrcpyPlayer.onSurfaceDestroyed();
  }

  public void close() {
    if (isClose) return;
    isClose = true;
    if (scrcpyPlayer != null) scrcpyPlayer.close();
  }
}
