package top.saymzx.easycontrol.app.buffer;

import java.io.IOException;
import java.nio.ByteBuffer;

import top.saymzx.easycontrol.app.scrcpy.ByteStream;

public class BufferStream implements ByteStream {
  private volatile boolean isClosed = false;
  private volatile boolean canWrite;
  private final boolean canMultipleSend;

  private final BufferNew source = new BufferNew();
  private final BufferNew sink = new BufferNew();
  private final UnderlySocketFunction underlySocketFunction;

  // ===== 接收侧背压（高水位流控）=====
  // ADB 是 WRTE->OKAY 停等协议：server 每发一个包都要等客户端回 OKAY 才发下一个。
  // 原实现无条件立即回 OKAY，导致 server 全速灌入，客户端 source 无界积压 -> 延迟持续增长。
  // 现在：source 超过 highWater 时挂起 OKAY（server 自动阻塞），消费端把 source 降到
  // lowWater 后再补发 OKAY，形成端到端背压。背压发生在传输层，帧仍按序完整编码，不会花屏。
  // highWater <= 0 表示不启用背压（保持原行为，用于 control 等低流量通道）。
  private final long highWater;
  private final long lowWater;
  // 背压 OKAY 挂起状态：handleIn 写、消费线程读/补发，必须保证跨线程可见并用锁保护
  private volatile boolean okayPending = false;
  private int pendingArg1 = 0;
  private int pendingArg0 = 0;

  // canWrite的设立，是为了兼容某些底层连接不能随时发送，例如adb协议规定需等待对方回复确认后才可以开始下一次发送，因此使用canWrite限制发送
  // canMultipleSend的设立，是为了兼容某些上层应用需逐次发送的场景，即上层的一次写入对应底层的一次写入，不会将上层多次写入合并在一起写入底层连接
  public BufferStream(boolean canWrite, boolean canMultipleSend, UnderlySocketFunction underlySocketFunction) throws Exception {
    this(canWrite, canMultipleSend, underlySocketFunction, 0);
  }

  // 带背压水位的构造（highWater 字节；lowWater = highWater/4）
  public BufferStream(boolean canWrite, boolean canMultipleSend, UnderlySocketFunction underlySocketFunction, long highWater) throws Exception {
    this.canWrite = canWrite;
    this.canMultipleSend = canMultipleSend;
    this.underlySocketFunction = underlySocketFunction;
    this.highWater = highWater;
    this.lowWater = highWater / 4;
    underlySocketFunction.connect(this);
  }

  public BufferStream(boolean canWrite, UnderlySocketFunction underlySocketFunction) throws Exception {
    this(canWrite, true, underlySocketFunction);
  }

  public BufferStream(UnderlySocketFunction underlySocketFunction) throws Exception {
    this(true, true, underlySocketFunction);
  }

  public void pushSource(ByteBuffer byteBuffer) {
    if (byteBuffer != null) source.write(byteBuffer);
  }

  /**
   * 收包 + 背压决策。返回 true 表示应立即回 OKAY，false 表示本次 OKAY 已挂起。
   * arg1/arg0 是 OKAY 消息需要的 localId/remoteId。
   */
  public boolean pushSourceWithAck(ByteBuffer byteBuffer, int arg1, int arg0) {
    if (byteBuffer != null) source.write(byteBuffer);
    if (highWater > 0) {
      synchronized (this) {
        if (source.getSizeLong() >= highWater) {
          // 超水位：挂起 OKAY，让 server 端阻塞
          okayPending = true;
          pendingArg1 = arg1;
          pendingArg0 = arg0;
          return false;
        }
      }
    }
    return true;
  }

  // 消费后由读取侧调用：source 降到低水位（或已空）时补发挂起的 OKAY
  private void checkPendingOkay() {
    if (highWater <= 0 || !okayPending) return;
    int arg1;
    int arg0;
    synchronized (this) {
      if (!okayPending) return;
      long size = source.getSizeLong();
      if (size > lowWater && size != 0) return;
      okayPending = false;
      arg1 = pendingArg1;
      arg0 = pendingArg0;
    }
    // 在锁外发送，避免与 handleIn 写通道形成锁顺序问题
    try {
      underlySocketFunction.sendOkay(this, arg1, arg0);
    } catch (Exception ignored) {
      // 补发失败由底层 close 处理
    }
  }

  public byte readByte() throws InterruptedException, IOException {
    return readByteArray(1).get();
  }

  public short readShort() throws InterruptedException, IOException {
    return readByteArray(2).getShort();
  }

  public int readInt() throws InterruptedException, IOException {
    return readByteArray(4).getInt();
  }

  public long readLong() throws InterruptedException, IOException {
    return readByteArray(8).getLong();
  }

  public ByteBuffer readAllBytes() throws InterruptedException, IOException {
    return readByteArray(getSize());
  }

  public ByteBuffer readByteArray(int size) throws InterruptedException, IOException {
    if (isClosed) throw new IOException("connection is closed");
    ByteBuffer result = source.read(size, this::checkPendingOkay);
    return result;
  }

  // 直接读入复用数组，减少流式读取的临时对象分配
  public void readInto(byte[] dst, int offset, int len) throws InterruptedException, IOException {
    if (isClosed) throw new IOException("connection is closed");
    source.readInto(dst, offset, len, this::checkPendingOkay);
  }

  // 零拷贝/尽量少拷贝地读取一帧视频数据（块内共享 slice，跨块才拼接）
  public ByteBuffer readByteBuffer(int size) throws InterruptedException, IOException {
    if (isClosed) throw new IOException("connection is closed");
    return source.readByteBuffer(size, this::checkPendingOkay);
  }

  public ByteBuffer readByteArrayBeforeClose() {
    return source.readByteArrayBeforeClose();
  }

  public void write(ByteBuffer byteBuffer) throws Exception {
    if (isClosed) throw new IOException("connection is closed");
    sink.write(byteBuffer);
    pollSink();
  }

  public synchronized void setCanWrite(boolean canWrite) throws Exception {
    if (isClosed) return;
    this.canWrite = canWrite;
    if (canWrite) pollSink();
  }

  private synchronized void pollSink() throws Exception {
    if (canWrite && !sink.isEmpty()) underlySocketFunction.write(this, canMultipleSend ? sink.read(sink.getSize()) : sink.readNext());
  }

  public boolean isEmpty() {
    return source.isEmpty();
  }

  public int getSize() {
    return source.getSize();
  }

  public boolean isClosed() {
    return isClosed;
  }

  public void flush() throws Exception {
    underlySocketFunction.flush(this);
  }

  public synchronized void close() {
    if (isClosed) return;
    isClosed = true;
    source.close();
    sink.close();
    try {
      underlySocketFunction.close(this);
    } catch (Exception ignored) {
    }
  }

  public interface UnderlySocketFunction {
    void connect(BufferStream bufferStream) throws Exception;

    void write(BufferStream bufferStream, ByteBuffer buffer) throws Exception;

    void flush(BufferStream bufferStream) throws Exception;

    void close(BufferStream bufferStream) throws Exception;

    // 补发被背压挂起的 OKAY（默认空实现，兼容旧实现）
    default void sendOkay(BufferStream bufferStream, int arg1, int arg0) throws Exception {
    }
  }
}
