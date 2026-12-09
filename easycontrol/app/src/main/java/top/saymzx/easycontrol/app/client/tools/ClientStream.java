package top.saymzx.easycontrol.app.client.tools;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;

import top.saymzx.easycontrol.app.BuildConfig;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.adb.Adb;
import top.saymzx.easycontrol.app.buffer.BufferStream;
import top.saymzx.easycontrol.app.client.decode.DecodecTools;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.scrcpy.ScrcpyProtocol;
import top.saymzx.easycontrol.app.scrcpy.ScrcpyStream;

public class ClientStream {
  private boolean isClose = false;
  private boolean connectDirect = false;
  private Adb adb;
  private Socket mainSocket;
  private Socket videoSocket;
  private OutputStream mainOutputStream;
  private DataInputStream mainDataInputStream;
  private DataInputStream videoDataInputStream;
  private BufferStream mainBufferStream;
  private BufferStream videoBufferStream;
  private BufferStream shell;
  private Thread connectThread = null;
  // scrcpy 后端
  private ScrcpyStream scrcpyStream;
  public ScrcpyStream getScrcpyStream() { return scrcpyStream; }

  // 检测 ADB 连接是否已丢失：被控端休眠/系统后台管控会重置 TCP socket，
  // 此时 Adb.handleIn 异常关闭所有 BufferStream，controlStream.isClosed() 变 true。
  public boolean isConnectionLost() {
    if (isClose) return true;
    if (scrcpyStream == null) return false; // 还在连接中，不算丢失
    return scrcpyStream.isClosed || scrcpyStream.controlStream == null || scrcpyStream.controlStream.isClosed();
  }
  private static final String serverName = "/data/local/tmp/easycontrol_server_" + BuildConfig.VERSION_CODE + ".jar";
  private static final boolean supportH265 = DecodecTools.isSupportH265();
  private static final boolean supportOpus = DecodecTools.isSupportOpus();

  private static final int timeoutDelay = 1000 * 15;

  public ClientStream(Device device, MyInterface.MyFunctionBoolean handle) {
    this(device, handle, null);
  }

  // maxSizeOverride：Client 层预检+用户弹框决定后的有效 max_size（null=按 device 原配置）
  public ClientStream(Device device, MyInterface.MyFunctionBoolean handle, Integer maxSizeOverride) {
    // 超时
    Thread timeOutThread = new Thread(() -> {
      try {
        Thread.sleep(timeoutDelay);
        PublicTools.logToast("stream", AppData.applicationContext.getString(R.string.toast_timeout), true);
        handle.run(false);
        if (connectThread != null) connectThread.interrupt();
      } catch (InterruptedException ignored) {
      }
    });
    // 连接
    connectThread = new Thread(() -> {
      try {
        adb = AdbTools.connectADB(device);
        // ========== scrcpy 后端 ==========
        scrcpyStream = new ScrcpyStream(device, device.isAudio, maxSizeOverride);
        handle.run(true);
      } catch (Exception e) {
        // 虚拟屏模式失败时只弹友好提示（由 Client 回调），不叠加原始异常
        if (device.castMode == top.saymzx.easycontrol.app.entity.CastMode.MIRROR)
          PublicTools.logToast("stream", e.toString(), true);
        else android.util.Log.e("Easycontrol_stream", e.toString());
        handle.run(false);
      } finally {
        timeOutThread.interrupt();
      }
    });
    connectThread.start();
    timeOutThread.start();
  }

  // 启动Server
  private void startServer(Device device) throws Exception {
    if (BuildConfig.ENABLE_DEBUG_FEATURE || !adb.runAdbCmd("ls /data/local/tmp/easycontrol_*").contains(serverName)) {
      adb.runAdbCmd("rm /data/local/tmp/easycontrol_* ");
      adb.pushFile(AppData.applicationContext.getResources().openRawResource(R.raw.easycontrol_server), serverName, null);
    }
    shell = adb.getShell();
    shell.write(ByteBuffer.wrap(("app_process -Djava.class.path=" + serverName + " / top.saymzx.easycontrol.server.Server"
      + " serverPort=" + device.serverPort
      + " listenClip=" + (device.listenClip ? 1 : 0)
      + " isAudio=" + (device.isAudio ? 1 : 0)
      + " maxSize=" + device.maxSize
      + " maxFps=" + device.maxFps
      + " maxVideoBit=" + device.maxVideoBit
      + " keepAwake=" + (device.keepWakeOnRunning ? 1 : 0)
      + " supportH265=" + ((device.useH265 && supportH265) ? 1 : 0)
      + " supportOpus=" + (supportOpus ? 1 : 0)
      + " startApp=" + device.startApp
      + " ppi=" + device.ppi + " \n").getBytes()));
  }

  // 连接Server
  private void connectServer(Device device) throws Exception {
    Thread.sleep(50);
    int reTry = 40;
    int reTryTime = timeoutDelay / reTry;
    if (!device.isLinkDevice()) {
      long startTime = System.currentTimeMillis();
      boolean mainConn = false;
      InetSocketAddress inetSocketAddress = new InetSocketAddress(PublicTools.getIp(device.address), device.serverPort);
      for (int i = 0; i < reTry; i++) {
        try {
          if (!mainConn) {
            mainSocket = new Socket();
            mainSocket.setTcpNoDelay(true);
            mainSocket.connect(inetSocketAddress, timeoutDelay / 2);
            mainConn = true;
          }
          videoSocket = new Socket();
          videoSocket.setTcpNoDelay(true);
          videoSocket.connect(inetSocketAddress, timeoutDelay / 2);
          mainOutputStream = mainSocket.getOutputStream();
          mainDataInputStream = new DataInputStream(mainSocket.getInputStream());
          videoDataInputStream = new DataInputStream(videoSocket.getInputStream());
          connectDirect = true;
          return;
        } catch (Exception ignored) {
          if (mainSocket != null) mainSocket.close();
          if (videoSocket != null) videoSocket.close();
          // 如果超时，直接跳出循环
          if (System.currentTimeMillis() - startTime >= timeoutDelay / 2 - 1000) i = reTry;
          else Thread.sleep(reTryTime);
        }
      }
    }
    // 直连失败尝试ADB中转
    for (int i = 0; i < reTry; i++) {
      try {
        if (mainBufferStream == null) mainBufferStream = adb.tcpForward(device.serverPort);
        // 为了减少adb同步阻塞的问题，此处分开音视频流
        if (videoBufferStream == null) videoBufferStream = adb.tcpForward(device.serverPort);
        return;
      } catch (Exception ignored) {
        Thread.sleep(reTryTime);
      }
    }
    throw new Exception(AppData.applicationContext.getString(R.string.toast_connect_server));
  }

  public String runShell(String cmd) throws Exception {
    return adb.runAdbCmd(cmd);
  }

  public byte readByteFromMain() throws IOException, InterruptedException {
    if (connectDirect) return mainDataInputStream.readByte();
    else return mainBufferStream.readByte();
  }

  public byte readByteFromVideo() throws IOException, InterruptedException {
    if (connectDirect) return videoDataInputStream.readByte();
    else return videoBufferStream.readByte();
  }

  public int readIntFromMain() throws IOException, InterruptedException {
    if (connectDirect) return mainDataInputStream.readInt();
    else return mainBufferStream.readInt();
  }

  public long readLongFromMain() throws IOException, InterruptedException {
    if (connectDirect) return mainDataInputStream.readLong();
    else return mainBufferStream.readLong();
  }

  public int readIntFromVideo() throws IOException, InterruptedException {
    if (connectDirect) return videoDataInputStream.readInt();
    else return videoBufferStream.readInt();
  }

  public ByteBuffer readByteArrayFromMain(int size) throws IOException, InterruptedException {
    if (connectDirect) {
      byte[] buffer = new byte[size];
      mainDataInputStream.readFully(buffer);
      return ByteBuffer.wrap(buffer);
    } else return mainBufferStream.readByteArray(size);
  }

  public ByteBuffer readByteArrayFromVideo(int size) throws IOException, InterruptedException {
    if (connectDirect) {
      byte[] buffer = new byte[size];
      videoDataInputStream.readFully(buffer);
      return ByteBuffer.wrap(buffer);
    }
    return videoBufferStream.readByteArray(size);
  }

  public ByteBuffer readFrameFromMain() throws Exception {
    if (!connectDirect) mainBufferStream.flush();
    return readByteArrayFromMain(readIntFromMain());
  }

  public ByteBuffer readFrameFromVideo() throws Exception {
    if (!connectDirect) videoBufferStream.flush();
    int size = readIntFromVideo();
    return readByteArrayFromVideo(size);
  }

  // 把旧的 ControlPacket 命令翻译成 scrcpy control 消息
  public void writeToMain(ByteBuffer byteBuffer) throws Exception {
    if (scrcpyStream == null) return;
    if (byteBuffer == null) return;
    byteBuffer.rewind();
    int type = byteBuffer.get() & 0xFF;
    switch (type) {
      case 1: { // 触摸：byte action, byte p, float x(0~1), float y(0~1), int offsetTime
        int action = byteBuffer.get() & 0xFF;
        long pointerId = byteBuffer.get() & 0xFF;
        float nx = byteBuffer.getFloat();
        float ny = byteBuffer.getFloat();
        int w = scrcpyStream.videoWidth;
        int h = scrcpyStream.videoHeight;
        int x = Math.round(nx * w);
        int y = Math.round(ny * h);
        float pressure = (action == android.view.MotionEvent.ACTION_UP) ? 0f : 1f;
        int actionButton = (action == android.view.MotionEvent.ACTION_DOWN
          || action == android.view.MotionEvent.ACTION_UP)
          ? android.view.MotionEvent.BUTTON_PRIMARY : 0;
        scrcpyStream.writeControl(ScrcpyProtocol.injectTouch(action, pointerId, x, y, w, h, pressure, actionButton, 0));
        break;
      }
      case 2: { // 按键：int key, int meta
        int key = byteBuffer.getInt();
        int meta = byteBuffer.getInt();
        int action = android.view.KeyEvent.ACTION_DOWN;
        scrcpyStream.writeControl(ScrcpyProtocol.injectKeycode(action, key, 0, meta));
        scrcpyStream.writeControl(ScrcpyProtocol.injectKeycode(android.view.KeyEvent.ACTION_UP, key, 0, meta));
        break;
      }
      case 3: { // 剪切板：int len, bytes
        int len = byteBuffer.getInt();
        byte[] data = new byte[len];
        byteBuffer.get(data);
        scrcpyStream.writeControl(ScrcpyProtocol.setClipboard(new String(data, java.nio.charset.StandardCharsets.UTF_8), false));
        break;
      }
      case 4: // 心跳：scrcpy 不需要
        break;
      case 6: // 旋转
        scrcpyStream.writeControl(ScrcpyProtocol.rotateDevice());
        break;
      case 8: { // 电源：int mode (-1翻转,1唤醒,0锁定)
        int mode = byteBuffer.getInt();
        if (mode == 1) scrcpyStream.writeControl(ScrcpyProtocol.setDisplayPower(true));
        else if (mode == 0) scrcpyStream.writeControl(ScrcpyProtocol.setDisplayPower(false));
        else {
          // -1 翻转：用 BACK_OR_SCREEN_ON 近似（电源键语义）
          scrcpyStream.writeControl(ScrcpyProtocol.backOrScreenOn(android.view.KeyEvent.ACTION_DOWN));
        }
        break;
      }
      case 7: { // 背光：byte mode（Display.STATE_UNKNOWN=0 关屏 / STATE_OFF=1 / STATE_ON=2 亮屏）
        int mode = byteBuffer.get() & 0xFF;
        // scrcpy 用 setDisplayPower(on/off) 控制被控端物理屏电源（内部走 SurfaceControl.setDisplayPowerMode）。
        // 旧版 CREATE_LIGHT_EVENT：关背光发 STATE_UNKNOWN(0)、亮屏发 STATE_ON(2)。
        // 映射到 scrcpy：0/1 → 熄屏(false)，2 → 亮屏(true)。
        scrcpyStream.writeControl(ScrcpyProtocol.setDisplayPower(mode == 2));
        break;
      }
      case 5: // 按比例改分辨率：scrcpy 无对应命令
      case 9: // 指定分辨率：scrcpy 无对应命令
      default:
        break;
    }
  }

  public void close() {
    if (isClose) return;
    isClose = true;
    if (scrcpyStream != null) scrcpyStream.close();
    if (shell != null) {
      try { shell.close(); } catch (Exception ignored) { }
    }
  }
}
