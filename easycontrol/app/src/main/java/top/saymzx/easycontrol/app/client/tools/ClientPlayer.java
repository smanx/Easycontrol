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
      Surface surface = new Surface(controller.getTextureView().getSurfaceTexture());
      scrcpyPlayer = new ScrcpyPlayer(clientStream.getScrcpyStream(), surface, controller.getDevice().isAudio, uuid,
        controller.getDevice().lightOffOnConnect);
      // 单应用投屏：连接后通过 control 消息启动指定应用
      String pkg = clientStream.getScrcpyStream().startAppPackage;
      if (pkg != null && !pkg.isEmpty()) {
        scrcpyPlayer.sendControl(top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.startApp(pkg));
      }
    } catch (Exception e) {
      PublicTools.logToast("player", "scrcpy: " + e.getMessage(), false);
      scrcpyPlayer = null;
    }
  }

  // 无缝切换 APP：在已有 scrcpy 控制通道上发送 START_APP（不重建数据流）
  public void sendControl(ByteBuffer data) {
    if (scrcpyPlayer != null) scrcpyPlayer.sendControl(data);
  }

  public void close() {
    if (isClose) return;
    isClose = true;
    if (scrcpyPlayer != null) scrcpyPlayer.close();
  }
}
