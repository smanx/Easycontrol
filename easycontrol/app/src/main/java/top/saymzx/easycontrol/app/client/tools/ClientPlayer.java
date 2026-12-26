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
      // 虚拟屏(new_display，单应用/空扩展屏)：START_APP 必须在 ScrcpyPlayer 构造的 readFrame 之前发出，
      // 否则构造卡在等第一帧、START_APP 永远发不出去，虚拟屏就是「空的扩展屏」。
      // 注意：虚拟屏模式绝不能发 SET_DISPLAY_POWER(true)，scrcpy 该指令在 Android10+ 会把
      // 物理主屏 SurfaceControl powerMode 强制置为 On（绕过 PowerManager），熄屏时会出现
      // “有背光但黑屏”的异常状态且断开后不恢复；物理屏唤醒由 ScrcpyStream 用 KEYCODE_WAKEUP 正规完成。
      top.saymzx.easycontrol.app.scrcpy.ScrcpyStream stream = clientStream.getScrcpyStream();
      boolean isMirror = controller.getDevice().castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
      if (!isMirror) {
        String pkg = stream.startAppPackage;
        if (pkg != null && !pkg.isEmpty()) {
          stream.writeControl(top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol.startApp(pkg));
        }
      }
      Surface surface = controller.getCurrentSurface();
      if (surface == null || !surface.isValid()) throw new Exception("surface not ready");
      // 连接时关闭背光（scrcpy 工具参数，两种投屏方式都生效）：
      // - 屏幕原本亮着：连接建立、视频就绪后用 SET_DISPLAY_POWER(false) 关背光（并注册 cleanUp 断开恢复亮屏）；
      // - 屏幕原本已熄灭：连接前已跳过预唤醒，这里不再发任何电源指令，保持全程熄灭且断开后不被 cleanUp 点亮；
      // - 未开启关闭背光：不处理。
      boolean turnScreenOff = controller.getDevice().lightOffOnConnect && stream.initialScreenOn;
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
