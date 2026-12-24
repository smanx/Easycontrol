package top.saymzx.easycontrol.app.adb;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;

public class TcpChannel implements AdbChannel {
  private final Socket socket;
  private final InputStream inputStream;
  private final OutputStream outputStream;

  public TcpChannel(String host, int port) throws IOException {
    socket = new Socket(host, port);
    // 关闭 Nagle：触摸/控制是小包，Nagle 会等待 ACK 累积小包，带来最高 40ms 延迟。
    // 视频/音频/控制都走这条 TCP 连接，关闭后三路延迟都降低。
    socket.setTcpNoDelay(true);
    try {
      socket.setSendBufferSize(512 * 1024);
      socket.setReceiveBufferSize(512 * 1024);
    } catch (Exception ignored) {
    }
    inputStream = socket.getInputStream();
    outputStream = socket.getOutputStream();
  }

  @Override
  public void write(ByteBuffer data) throws IOException {
    if (data.hasArray()) {
      outputStream.write(data.array(), data.arrayOffset() + data.position(), data.remaining());
    } else {
      byte[] tmp = new byte[data.remaining()];
      data.duplicate().get(tmp);
      outputStream.write(tmp);
    }
  }

  @Override
  public void flush() throws IOException {
    outputStream.flush();
  }

  @Override
  public ByteBuffer read(int size) throws IOException {
    byte[] buffer = new byte[size];
    int bytesRead = 0;
    while (bytesRead < size) {
      int read = inputStream.read(buffer, bytesRead, size - bytesRead);
      if (read == -1) break;
      bytesRead += read;
    }
    return ByteBuffer.wrap(buffer);
  }

  @Override
  public void close() {
    try {
      outputStream.close();
      inputStream.close();
      socket.close();
    } catch (Exception ignored) {
    }
  }
}
