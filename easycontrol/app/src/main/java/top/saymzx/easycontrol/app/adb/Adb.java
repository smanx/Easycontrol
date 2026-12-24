package top.saymzx.easycontrol.app.adb;

import android.hardware.usb.UsbDevice;
import android.util.Pair;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.HashMap;
import java.util.Map;

import top.saymzx.easycontrol.app.buffer.BufferStream;
import top.saymzx.easycontrol.app.entity.MyInterface;

// 此部分代码摘抄借鉴了tananaev大佬的开源代码(https://github.com/tananaev/adblib)以及开源库dadb(https://github.com/mobile-dev-inc/dadb)
// 因为官方adb协议文档写的十分糟糕，因此此部分代码的实现参考了cstyan大佬所整理的文档，再次进行感谢：https://github.com/cstyan/adbDocumentation
public class Adb {
  private boolean isClosed = false;
  private final AdbChannel channel;
  // 0=按通道类型自动选择（TCP 1MB / USB 15KB）；投屏流可传较小值以保持低延迟背压精度
  private final int requestedMaxData;
  private int localIdPool = 1;
  private int MAX_DATA = AdbProtocol.CONNECT_MAXDATA;
  private final ConcurrentHashMap<Integer, BufferStream> connectionStreams = new ConcurrentHashMap<>(10);
  private final ConcurrentHashMap<Integer, BufferStream> openStreams = new ConcurrentHashMap<>(5);
  // open() 在发起连接时登记每个 localId 的背压水位，createNewStream() 读取（仅连接阶段短暂存在）
  private final Map<Integer, Long> streamHighWater = new HashMap<>();

  private final Thread handleInThread = new Thread(this::handleIn);

  public Adb(String address,int port, AdbKeyPair keyPair) throws Exception {
    this(address, port, keyPair, 0, 0);
  }

  public Adb(String address, int port, AdbKeyPair keyPair, int maxData) throws Exception {
    this(address, port, keyPair, maxData, 0);
  }

  public Adb(String address, int port, AdbKeyPair keyPair, int maxData, int socketBufferSize) throws Exception {
    this.requestedMaxData = maxData;
    channel = new TcpChannel(address, port, socketBufferSize);
    connect(keyPair);
  }

  public Adb(UsbDevice usbDevice, AdbKeyPair keyPair) throws Exception {
    if (usbDevice == null) throw new IOException("no usb connect");
    this.requestedMaxData = 0;
    channel = new UsbChannel(usbDevice);
    connect(keyPair);
  }

  private void connect(AdbKeyPair keyPair) throws Exception {
    boolean isTcp = channel instanceof TcpChannel;
    int defaultMaxData = isTcp ? AdbProtocol.CONNECT_MAXDATA_TCP : AdbProtocol.CONNECT_MAXDATA;
    int localMaxData = requestedMaxData > 0 ? Math.min(requestedMaxData, defaultMaxData) : defaultMaxData;
    if (!isTcp) localMaxData = Math.min(localMaxData, AdbProtocol.CONNECT_MAXDATA);
    // 连接ADB并认证
    channel.write(AdbProtocol.generateConnect(localMaxData));
    AdbProtocol.AdbMessage message = AdbProtocol.AdbMessage.parseAdbMessage(channel);
    if (message.command == AdbProtocol.CMD_AUTH) {
      channel.write(AdbProtocol.generateAuth(AdbProtocol.AUTH_TYPE_SIGNATURE, keyPair.signPayload(message.payload)));
      message = AdbProtocol.AdbMessage.parseAdbMessage(channel);
      if (message.command == AdbProtocol.CMD_AUTH) {
        channel.write(AdbProtocol.generateAuth(AdbProtocol.AUTH_TYPE_RSA_PUBLIC, keyPair.publicKeyBytes));
        message = AdbProtocol.AdbMessage.parseAdbMessage(channel);
      }
    }
    if (message.command != AdbProtocol.CMD_CNXN) {
      channel.close();
      throw new Exception("ADB连接失败");
    }
    int remoteMaxData = message.arg1 > 0 ? message.arg1 : localMaxData;
    MAX_DATA = Math.min(remoteMaxData, localMaxData);
    // 启动后台进程
    handleInThread.setPriority(Thread.MAX_PRIORITY);
    handleInThread.start();
  }

  private BufferStream open(String destination, boolean canMultipleSend) throws InterruptedException {
    return open(destination, canMultipleSend, 0);
  }

  private BufferStream open(String destination, boolean canMultipleSend, long highWater) throws InterruptedException {
    int localId = localIdPool++ * (canMultipleSend ? 1 : -1);
    // 记录该 localId 期望的背压水位，createNewStream 时取用
    streamHighWater.put(localId, highWater);
    writeToChannel(AdbProtocol.generateOpen(localId, destination));
    BufferStream bufferStream;
    do {
      synchronized (this) {
        wait();
      }
      bufferStream = openStreams.get(localId);
    } while (!isClosed && bufferStream == null);
    openStreams.remove(localId);
    streamHighWater.remove(localId);
    return bufferStream;
  }

  public String restartOnTcpip(int port) throws InterruptedException {
    BufferStream bufferStream = open("tcpip:" + port, false);
    do {
      synchronized (this) {
        wait();
      }
    } while (!bufferStream.isClosed());
    return new String(bufferStream.readByteArrayBeforeClose().array());
  }

  public void pushFile(InputStream file, String remotePath, MyInterface.MyFunctionInt handleProcess) throws Exception {
    // 打开链接
    BufferStream bufferStream = open("sync:", false);
    // 发送信令，建立push通道（头部与路径合并为一次写入）
    String sendString = remotePath + ",33206";
    byte[] bytes = sendString.getBytes();
    ByteBuffer sendPacket = ByteBuffer.allocate(8 + bytes.length);
    sendPacket.put(AdbProtocol.generateSyncHeader("SEND", bytes.length));
    sendPacket.put(bytes);
    sendPacket.flip();
    bufferStream.write(sendPacket);
    // 发送文件：sync 协议单块最大 64KB，同时不超过 ADB 单包上限
    int chunkSize = Math.max(1024, Math.min(64 * 1024, MAX_DATA - 128));
    byte[] byteArray = new byte[chunkSize];
    long hasSendLen = 0;
    long allNeedSendLen = file.available();
    int lastProcess = 0;
    int len = file.read(byteArray, 0, byteArray.length);
    do {
      ByteBuffer dataPacket = ByteBuffer.allocate(8 + len);
      dataPacket.put(AdbProtocol.generateSyncHeader("DATA", len));
      dataPacket.put(byteArray, 0, len);
      dataPacket.flip();
      bufferStream.write(dataPacket);
      hasSendLen += len;
      int newProcess = allNeedSendLen > 0 ? (int) (((double) hasSendLen / allNeedSendLen) * 100) : 100;
      if (newProcess != lastProcess) {
        lastProcess = newProcess;
        if (handleProcess != null) handleProcess.run(lastProcess);
      }
      len = file.read(byteArray, 0, byteArray.length);
    } while (len > 0);
    file.close();
    // 传输完成，为了方便，文件日期定为2024.1.1 0:0
    bufferStream.write(AdbProtocol.generateSyncHeader("DONE", 1704038400));
    bufferStream.write(AdbProtocol.generateSyncHeader("QUIT", 0));
    do {
      synchronized (this) {
        wait();
      }
    } while (!bufferStream.isClosed());
  }

  // 从被控端拉取文件到本地输出流（ADB sync RECV 协议）
  public void pullFile(String remotePath, java.io.OutputStream out, MyInterface.MyFunctionInt handleProcess) throws Exception {
    BufferStream bufferStream = open("sync:", false);
    byte[] pathBytes = (remotePath + "\0").getBytes("UTF-8");
    ByteBuffer recvPacket = ByteBuffer.allocate(8 + pathBytes.length);
    recvPacket.put(AdbProtocol.generateSyncHeader("RECV", pathBytes.length));
    recvPacket.put(pathBytes);
    recvPacket.flip();
    bufferStream.write(recvPacket);
    long total = 0;
    int lastProcess = 0;
    byte[] header = new byte[8];
    while (true) {
      byte[] h = bufferStream.readByteArray(8).array();
      String id = new String(h, 0, 4, "UTF-8");
      int size = ByteBuffer.wrap(h, 4, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();
      if ("DATA".equals(id)) {
        byte[] data = bufferStream.readByteArray(size).array();
        out.write(data);
        total += size;
        if (handleProcess != null && total > 0) {
          int p = (int) (total / 1048576); // 每 MB 回调一次进度
          if (p != lastProcess) { lastProcess = p; handleProcess.run(p); }
        }
      } else if ("DONE".equals(id)) {
        break;
      } else if ("FAIL".equals(id)) {
        byte[] err = bufferStream.readByteArray(size).array();
        throw new Exception("pull failed: " + new String(err, "UTF-8"));
      } else {
        break;
      }
    }
    out.flush();
    bufferStream.write(AdbProtocol.generateSyncHeader("QUIT", 0));
    bufferStream.close();
  }

  public String runAdbCmd(String cmd) throws Exception {
    BufferStream bufferStream = open("shell:" + cmd, true);
    do {
      synchronized (this) {
        wait();
      }
    } while (!bufferStream.isClosed());
    return new String(bufferStream.readByteArrayBeforeClose().array());
  }

  // 以 UTF-8 解码命令输出（用于读取含中文的文本文件）
  public String runAdbCmdUtf8(String cmd) throws Exception {
    BufferStream bufferStream = open("shell:" + cmd, true);
    do {
      synchronized (this) {
        wait();
      }
    } while (!bufferStream.isClosed());
    return new String(bufferStream.readByteArrayBeforeClose().array(), java.nio.charset.StandardCharsets.UTF_8);
  }

  public BufferStream getShell() throws InterruptedException {
    return open("shell:", true);
  }

  public BufferStream tcpForward(int port) throws IOException, InterruptedException {
    BufferStream bufferStream = open("tcp:" + port, true);
    if (bufferStream.isClosed()) throw new IOException("error forward");
    return bufferStream;
  }

  public BufferStream localSocketForward(String socketName) throws IOException, InterruptedException {
    return localSocketForward(socketName, 0);
  }

  // highWater > 0 时启用接收侧背压（video/audio 用），control 等低流量通道传 0 不启用
  public BufferStream localSocketForward(String socketName, long highWater) throws IOException, InterruptedException {
    BufferStream bufferStream = open("localabstract:" + socketName, true, highWater);
    if (bufferStream.isClosed()) throw new IOException("error forward");
    return bufferStream;
  }

  private void handleIn() {
    try {
      while (!Thread.interrupted()) {
        AdbProtocol.AdbMessage message = AdbProtocol.AdbMessage.parseAdbMessage(channel);
        BufferStream bufferStream = connectionStreams.get(message.arg1);
        boolean isNeedNotify = bufferStream == null;
        // 新连接
        if (isNeedNotify) bufferStream = createNewStream(message.arg1, message.arg0, message.arg1 > 0);
        switch (message.command) {
          case AdbProtocol.CMD_OKAY:
            bufferStream.setCanWrite(true);
            break;
          case AdbProtocol.CMD_WRTE:
            // 背压：未超水位立即回 OKAY；超水位则挂起，等消费端降到低水位后由 sendOkay 补发。
            // 这样 server 端全速灌入时会自然阻塞，source 不再无界积压。
            if (bufferStream.pushSourceWithAck(message.payload, message.arg1, message.arg0))
              writeToChannel(AdbProtocol.generateOkay(message.arg1, message.arg0));
            break;
          case AdbProtocol.CMD_CLSE:
            bufferStream.close();
            isNeedNotify = true;
            break;
        }
        if (isNeedNotify) {
          synchronized (this) {
            notifyAll();
          }
        }
      }
    } catch (Exception ignored) {
      close();
    }
  }

  private void writeToChannel(ByteBuffer byteBuffer) {
    synchronized (channel) {
      try {
        channel.write(byteBuffer);
      } catch (Exception ignored) {
        close();
      }
    }
  }

  private BufferStream createNewStream(int localId, int remoteId, boolean canMultipleSend) throws Exception {
    Long highWater = streamHighWater.get(localId);
    return new BufferStream(false, canMultipleSend, new BufferStream.UnderlySocketFunction() {
      @Override
      public void connect(BufferStream bufferStream) {
        connectionStreams.put(localId, bufferStream);
        openStreams.put(localId, bufferStream);
      }

      @Override
      public void write(BufferStream bufferStream, ByteBuffer buffer) {
        while (buffer.hasRemaining()) {
          byte[] byteArray = new byte[Math.min(MAX_DATA - 128, buffer.remaining())];
          buffer.get(byteArray);
          writeToChannel(AdbProtocol.generateWrite(localId, remoteId, byteArray));
        }
      }

      @Override
      public void flush(BufferStream bufferStream) {
        writeToChannel(AdbProtocol.generateOkay(localId, remoteId));
      }

      @Override
      public void close(BufferStream bufferStream) {
        connectionStreams.remove(localId);
        writeToChannel(AdbProtocol.generateClose(localId, remoteId));
      }

      @Override
      public void sendOkay(BufferStream bufferStream, int arg1, int arg0) {
        // 背压补发：arg1=localId, arg0=remoteId（与 handleIn 收到 WRTE 时一致）
        writeToChannel(AdbProtocol.generateOkay(arg1, arg0));
      }
    }, highWater == null ? 0 : highWater);
  }

  public boolean isClosed() {
    return isClosed;
  }

  public void close() {
    if (isClosed) return;
    isClosed = true;
    handleInThread.interrupt();
    for (Object bufferStream : connectionStreams.values().toArray()) ((BufferStream) bufferStream).close();
    channel.close();
    synchronized (this) {
      notifyAll();
    }
  }

}
