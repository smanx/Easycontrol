package top.saymzx.easycontrol.app.buffer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingDeque;

public class BufferNew {
  private boolean isClosed = false;
  private final LinkedBlockingDeque<ByteBuffer> dataQueue = new LinkedBlockingDeque<>();
  // 当前缓存字节数（O(1) 维护），替代原先每次遍历求和的 getSize()
  private long sizeBytes = 0;

  public void write(ByteBuffer data) {
    if (data == null) return;
    sizeBytes += data.remaining();
    dataQueue.offerLast(data);
  }

  public ByteBuffer read(int len) throws InterruptedException, IOException {
    return read(len, null);
  }

  public synchronized ByteBuffer read(int len, Runnable onProgress) throws InterruptedException, IOException {
    if (len < 0 || isClosed) throw new IOException("BufferNew error");
    byte[] bytes = new byte[len];
    readInto(bytes, 0, len, onProgress);
    return ByteBuffer.wrap(bytes);
  }

  // 读取定长数据到调用方复用缓冲区，避免每帧分配 ByteBuffer/byte[]
  public synchronized void readInto(byte[] dst, int offset, int len) throws InterruptedException, IOException {
    readInto(dst, offset, len, null);
  }

  // onProgress：每消费完一个队列块后回调，用于在等待下一块网络数据前及时释放 ADB 背压 OKAY，
  // 避免"一个逻辑帧跨多个 WRTE、但消费端为了读完整帧阻塞等待"时形成死锁。
  public synchronized void readInto(byte[] dst, int offset, int len, Runnable onProgress) throws InterruptedException, IOException {
    if (len < 0 || isClosed) throw new IOException("BufferNew error");
    int bytesToRead = len;
    int pos = offset;
    while (bytesToRead > 0) {
      ByteBuffer tmpData = dataQueue.takeFirst();
      if (isClosed) throw new IOException("BufferNew error");
      int remaining = tmpData.remaining();
      if (remaining <= bytesToRead) {
        tmpData.get(dst, pos, remaining);
        pos += remaining;
        bytesToRead -= remaining;
        sizeBytes -= remaining;
      } else {
        tmpData.get(dst, pos, bytesToRead);
        sizeBytes -= bytesToRead;
        bytesToRead = 0;
        dataQueue.offerFirst(tmpData);
      }
      if (onProgress != null) onProgress.run();
    }
  }

  public synchronized ByteBuffer readNext() throws InterruptedException, IOException {
    if (isClosed) throw new IOException("BufferNew error");
    ByteBuffer byteBuffer = dataQueue.takeFirst();
    if (isClosed) throw new IOException("BufferNew error");
    sizeBytes -= byteBuffer.remaining();
    return byteBuffer;
  }

  public ByteBuffer readByteArrayBeforeClose() {
    ByteBuffer byteBuffer = ByteBuffer.allocate(Math.max(getSize(), 1));
    for (ByteBuffer tmpBuffer : dataQueue) byteBuffer.put(tmpBuffer.duplicate());
    byteBuffer.flip();
    return byteBuffer;
  }

  public boolean isEmpty() {
    return dataQueue.isEmpty();
  }

  public int getSize() {
    long s = sizeBytes;
    return s > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) s;
  }

  public long getSizeLong() {
    return sizeBytes;
  }

  public void close() {
    if (isClosed) return;
    isClosed = true;
    // 哨兵字节用于唤醒阻塞中的 read()（takeFirst），必须同步计入 sizeBytes，
    // 否则 close 后 readByteArrayBeforeClose() 按 getSize() 分配容量会少 1 字节，
    // 遍历 dataQueue 时多出的哨兵导致 BufferOverflowException（表现为 adb cat/应用列表读取失败）。
    sizeBytes += 1;
    dataQueue.offer(ByteBuffer.allocate(1));
  }

}
