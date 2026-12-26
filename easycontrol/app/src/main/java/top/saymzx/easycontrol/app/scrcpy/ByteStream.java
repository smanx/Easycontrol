package top.saymzx.easycontrol.app.scrcpy;

import java.nio.ByteBuffer;

/**
 * scrcpy 数据通道抽象：既可由 ADB localabstract 隧道（BufferStream）承载，
 * 也可由直连 TCP socket（SocketByteStream）承载。
 */
public interface ByteStream {
  void readInto(byte[] dst, int offset, int len) throws Exception;

  ByteBuffer readByteArray(int size) throws Exception;

  ByteBuffer readByteBuffer(int size) throws Exception;

  void write(ByteBuffer data) throws Exception;

  int getSize();

  boolean isClosed();

  void close();
}
