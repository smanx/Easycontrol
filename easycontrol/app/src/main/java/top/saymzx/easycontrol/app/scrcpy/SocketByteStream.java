package top.saymzx.easycontrol.app.scrcpy;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;

/**
 * 直连 TCP 的 scrcpy 流：绕开 adbd/ADB 协议中转，降低视频延迟与抖动。
 * 读满固定长度才返回（阻塞读天然形成对服务端的 TCP 背压）。
 */
public final class SocketByteStream implements ByteStream {
  private final Socket socket;
  private final InputStream in;
  private final OutputStream out;
  private volatile boolean closed = false;
  private byte[] scratch = new byte[0];

  public SocketByteStream(String host, int port, int receiveBufferSize, int connectTimeoutMs) throws IOException {
    Socket s = new Socket();
    if (receiveBufferSize > 0) {
      try {
        s.setReceiveBufferSize(receiveBufferSize);
      } catch (Exception ignored) {
      }
    }
    s.connect(new InetSocketAddress(host, port), connectTimeoutMs);
    s.setTcpNoDelay(true);
    // 握手阶段先设读超时，避免误连到非 scrcpy 服务时无限阻塞；读完流头后由调用方清除
    try {
      s.setSoTimeout(4000);
    } catch (Exception ignored) {
    }
    socket = s;
    in = s.getInputStream();
    out = s.getOutputStream();
  }

  private void readFully(byte[] dst, int offset, int len) throws IOException {
    int total = 0;
    while (total < len) {
      int n = in.read(dst, offset + total, len - total);
      if (n < 0) throw new EOFException("scrcpy stream closed");
      total += n;
    }
  }

  @Override
  public void readInto(byte[] dst, int offset, int len) throws Exception {
    readFully(dst, offset, len);
  }

  @Override
  public ByteBuffer readByteArray(int size) throws Exception {
    byte[] bytes = new byte[size];
    readFully(bytes, 0, size);
    return ByteBuffer.wrap(bytes);
  }

  @Override
  public ByteBuffer readByteBuffer(int size) throws Exception {
    byte[] bytes = new byte[size];
    readFully(bytes, 0, size);
    return ByteBuffer.wrap(bytes);
  }

  @Override
  public void write(ByteBuffer data) throws Exception {
    if (closed) throw new IOException("stream closed");
    if (data == null || !data.hasRemaining()) return;
    if (data.hasArray()) {
      int offset = data.arrayOffset() + data.position();
      int len = data.remaining();
      out.write(data.array(), offset, len);
      data.position(data.limit());
    } else {
      int len = data.remaining();
      if (scratch.length < len) scratch = new byte[len];
      ByteBuffer dup = data.duplicate();
      dup.get(scratch, 0, len);
      out.write(scratch, 0, len);
      data.position(data.limit());
    }
  }

  public void setReadTimeout(int timeoutMs) {
    try {
      socket.setSoTimeout(timeoutMs);
    } catch (Exception ignored) {
    }
  }

  @Override
  public int getSize() {
    return 0;
  }

  @Override
  public boolean isClosed() {
    return closed || socket.isClosed();
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    try {
      socket.close();
    } catch (Exception ignored) {
    }
  }
}
