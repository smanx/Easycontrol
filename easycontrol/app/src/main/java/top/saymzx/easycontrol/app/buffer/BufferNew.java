package top.saymzx.easycontrol.app.buffer;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public class BufferNew {
  // 跨线程可见性：write/close 由生产端（ADB handleIn）调用，read 由消费端调用。
  // 不能把 write 也加 synchronized：消费端在 readInto 持有对象锁并阻塞在 takeFirst 上等待数据，
  // 生产端若再来抢同一把锁会直接死锁。因此用原子变量 + 并发队列保证线程安全。
  private volatile boolean isClosed = false;
  private final AtomicBoolean closeGuard = new AtomicBoolean(false);
  private final LinkedBlockingDeque<ByteBuffer> dataQueue = new LinkedBlockingDeque<>();
  // 当前缓存字节数（O(1) 维护），替代原先每次遍历求和的 getSize()；读写线程并发，必须原子更新
  private final AtomicLong sizeBytes = new AtomicLong(0);

  public void write(ByteBuffer data) {
    if (data == null) return;
    sizeBytes.addAndGet(data.remaining());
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
        sizeBytes.addAndGet(-remaining);
      } else {
        tmpData.get(dst, pos, bytesToRead);
        sizeBytes.addAndGet(-bytesToRead);
        bytesToRead = 0;
        dataQueue.offerFirst(tmpData);
      }
      if (onProgress != null) onProgress.run();
    }
  }

  // 零拷贝读取：若当前队首块剩余字节足够，直接返回共享底层数组的 slice，不再复制到新数组；
  // 跨块时才回退到拷贝拼接。视频帧走这条路可省掉一次 memcpy。
  public synchronized ByteBuffer readByteBuffer(int len, Runnable onProgress) throws InterruptedException, IOException {
    if (len < 0 || isClosed) throw new IOException("BufferNew error");
    if (len == 0) return ByteBuffer.allocate(0);
    ByteBuffer first = dataQueue.pollFirst();
    if (first == null) first = dataQueue.takeFirst();
    if (isClosed) throw new IOException("BufferNew error");
    if (first.remaining() >= len) {
      ByteBuffer slice = first.slice();
      slice.limit(len);
      first.position(first.position() + len);
      sizeBytes.addAndGet(-len);
      if (first.hasRemaining()) dataQueue.offerFirst(first);
      if (onProgress != null) onProgress.run();
      return slice;
    }
    // 跨块回退：一次性拷贝拼接成连续 ByteBuffer
    byte[] out = new byte[len];
    int pos = 0;
    ByteBuffer chunk = first;
    while (pos < len) {
      if (chunk == null) {
        chunk = dataQueue.takeFirst();
        if (isClosed) throw new IOException("BufferNew error");
      }
      int take = Math.min(chunk.remaining(), len - pos);
      if (take > 0) {
        chunk.get(out, pos, take);
        pos += take;
        sizeBytes.addAndGet(-take);
      }
      if (chunk.hasRemaining()) dataQueue.offerFirst(chunk);
      chunk = null;
      if (onProgress != null) onProgress.run();
    }
    return ByteBuffer.wrap(out);
  }

  public synchronized ByteBuffer readNext() throws InterruptedException, IOException {
    if (isClosed) throw new IOException("BufferNew error");
    ByteBuffer byteBuffer = dataQueue.takeFirst();
    if (isClosed) throw new IOException("BufferNew error");
    sizeBytes.addAndGet(-byteBuffer.remaining());
    return byteBuffer;
  }

  public synchronized ByteBuffer readByteArrayBeforeClose() {
    ByteBuffer byteBuffer = ByteBuffer.allocate(Math.max(getSize(), 1));
    for (ByteBuffer tmpBuffer : dataQueue) byteBuffer.put(tmpBuffer.duplicate());
    byteBuffer.flip();
    return byteBuffer;
  }

  public boolean isEmpty() {
    return dataQueue.isEmpty();
  }

  public int getSize() {
    long s = sizeBytes.get();
    return s > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) s;
  }

  public long getSizeLong() {
    return sizeBytes.get();
  }

  public void close() {
    if (!closeGuard.compareAndSet(false, true)) return;
    isClosed = true;
    // 哨兵字节用于唤醒阻塞中的 read()（takeFirst），必须同步计入 sizeBytes，
    // 否则 close 后 readByteArrayBeforeClose() 按 getSize() 分配容量会少 1 字节，
    // 遍历 dataQueue 时多出的哨兵导致 BufferOverflowException（表现为 adb cat/应用列表读取失败）。
    sizeBytes.addAndGet(1);
    dataQueue.offerLast(ByteBuffer.allocate(1));
  }
}
