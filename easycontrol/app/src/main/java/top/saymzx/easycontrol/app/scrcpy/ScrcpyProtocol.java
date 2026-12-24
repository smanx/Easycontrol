package top.saymzx.easycontrol.app.scrcpy;

import java.nio.ByteBuffer;

/**
 * scrcpy v5.0.1 协议工具：帧元数据解析、控制消息封装。
 * 与 scrcpy-server v5.0.1 (commit dc8a55a) 严格对应。
 */
public final class ScrcpyProtocol {
  private ScrcpyProtocol() {}

  // ===== 帧头 flag（ptsAndFlags 的高位）=====
  public static final long PACKET_FLAG_SESSION = 1L << 63;
  public static final long PACKET_FLAG_CONFIG = 1L << 62;
  public static final long PACKET_FLAG_KEY_FRAME = 1L << 61;

  // ===== 流头 codec id（4 字节大端，对应 scrcpy AudioCodec/VideoCodec 的 id）=====
  public static final int CODEC_H264 = 0x68323634; // "h264"
  public static final int CODEC_H265 = 0x68323635; // "h265"
  // 注意：scrcpy 的音频 id 是小写入 4 字节（高位可为 0），旧值 "OPUS"/"RAW\0" 是错的，
  // 之前被 "非 OPUS 即 AAC" 的兜底掩盖。切 raw 必须修正。
  public static final int CODEC_OPUS = 0x6f707573; // "opus"
  public static final int CODEC_AAC  = 0x00616163; // "\0aac"
  public static final int CODEC_RAW  = 0x00726177; // "\0raw"

  // ===== Control 消息类型 =====
  public static final int TYPE_INJECT_KEYCODE = 0;
  public static final int TYPE_INJECT_TEXT = 1;
  public static final int TYPE_INJECT_TOUCH_EVENT = 2;
  public static final int TYPE_INJECT_SCROLL_EVENT = 3;
  public static final int TYPE_BACK_OR_SCREEN_ON = 4;
  public static final int TYPE_GET_CLIPBOARD = 8;
  public static final int TYPE_SET_CLIPBOARD = 9;
  public static final int TYPE_SET_DISPLAY_POWER = 10;
  public static final int TYPE_ROTATE_DEVICE = 11;
  public static final int TYPE_RESIZE_DISPLAY = 21;

  // ===== 帧包：从流中读一帧 =====
  // 帧格式：[long ptsAndFlags][int packetSize][data]
  public static final class Frame {
    public long ptsAndFlags;
    public byte[] data;
    // 视频帧数据（零拷贝 slice 或跨块拼接结果）；data/dataBuffer 二选一
    public ByteBuffer dataBuffer;
    // data/dataBuffer 中有效字节数（配合对象池，data 容量可能大于帧长度）
    public int size;
    // 视频帧接收时刻（nanoTime），用于低延迟排队判断
    public long enqueueTimeNs;
    public boolean isConfig() { return (ptsAndFlags & PACKET_FLAG_CONFIG) != 0; }
    public boolean isKeyFrame() { return (ptsAndFlags & PACKET_FLAG_KEY_FRAME) != 0; }
    public boolean isSession() { return (ptsAndFlags & PACKET_FLAG_SESSION) != 0; }
    public long pts() { return ptsAndFlags & ~(PACKET_FLAG_SESSION | PACKET_FLAG_CONFIG | PACKET_FLAG_KEY_FRAME); }
  }

  /**
   * 读取帧元数据（12 字节），调用方据此读 packetSize 字节数据。
   * 返回 long ptsAndFlags，数据大小由 getPacketSize() 提供。
   */
  public static long readFrameMeta(ByteBuffer header) {
    return header.getLong();
  }

  public static int getPacketSize(ByteBuffer header) {
    return header.getInt();
  }

  // ===== Control 消息封装 =====
  public static ByteBuffer injectKeycode(int action, int keycode, int repeat, int metaState) {
    ByteBuffer b = ByteBuffer.allocate(1 + 1 + 4 + 4 + 4);
    b.put((byte) TYPE_INJECT_KEYCODE);
    b.put((byte) action);
    b.putInt(keycode);
    b.putInt(repeat);
    b.putInt(metaState);
    b.flip();
    return b;
  }

  public static ByteBuffer injectText(String text) {
    byte[] data = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    ByteBuffer b = ByteBuffer.allocate(1 + 4 + data.length);
    b.put((byte) TYPE_INJECT_TEXT);
    b.putInt(data.length);
    b.put(data);
    b.flip();
    return b;
  }

  /**
   * 触摸事件。scrcpy v5 用绝对像素坐标 + 屏幕尺寸。
   * action: MotionEvent.ACTION_DOWN(0)/UP(1)/MOVE(2)
   * pressure: 0~1，编码为 u16 定点（value*0xFFFF）
   */
  public static ByteBuffer injectTouch(int action, long pointerId, int x, int y,
                                       int screenWidth, int screenHeight, float pressure,
                                       int actionButton, int buttons) {
    ByteBuffer b = ByteBuffer.allocate(1 + 1 + 8 + 4 + 4 + 2 + 2 + 2 + 4 + 4);
    b.put((byte) TYPE_INJECT_TOUCH_EVENT);
    b.put((byte) action);
    b.putLong(pointerId);
    b.putInt(x);
    b.putInt(y);
    b.putShort((short) screenWidth);
    b.putShort((short) screenHeight);
    b.putShort((short) Math.round(pressure * 0xFFFF));
    b.putInt(actionButton);
    b.putInt(buttons);
    b.flip();
    return b;
  }

  public static ByteBuffer backOrScreenOn(int action) {
    ByteBuffer b = ByteBuffer.allocate(1 + 1);
    b.put((byte) TYPE_BACK_OR_SCREEN_ON);
    b.put((byte) action);
    b.flip();
    return b;
  }

  public static ByteBuffer setDisplayPower(boolean on) {
    ByteBuffer b = ByteBuffer.allocate(1 + 1);
    b.put((byte) TYPE_SET_DISPLAY_POWER);
    b.put((byte) (on ? 1 : 0));
    b.flip();
    return b;
  }

  public static ByteBuffer rotateDevice() {
    ByteBuffer b = ByteBuffer.allocate(1);
    b.put((byte) TYPE_ROTATE_DEVICE);
    b.flip();
    return b;
  }

  // 运行时改变虚拟屏尺寸（TYPE_RESIZE_DISPLAY=21，u16 大端宽高）。仅 flex_display 虚拟屏有效。
  public static ByteBuffer resizeDisplay(int width, int height) {
    width = Math.max(1, Math.min(65535, width));
    height = Math.max(1, Math.min(65535, height));
    ByteBuffer b = ByteBuffer.allocate(1 + 2 + 2);
    b.put((byte) TYPE_RESIZE_DISPLAY);
    b.putShort((short) width);
    b.putShort((short) height);
    b.flip();
    return b;
  }

  // 请求被控端重新编码并立即产生关键帧（解决连接初期/旋转后花屏）
  public static ByteBuffer resetVideo() {
    ByteBuffer b = ByteBuffer.allocate(1);
    b.put((byte) 17); // TYPE_RESET_VIDEO
    b.flip();
    return b;
  }

  public static ByteBuffer startApp(String name) {
    byte[] data = name.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    if (data.length > 255) data = java.util.Arrays.copyOf(data, 255);
    ByteBuffer b = ByteBuffer.allocate(1 + 1 + data.length);
    b.put((byte) 16); // TYPE_START_APP
    b.put((byte) data.length);
    b.put(data);
    b.flip();
    return b;
  }

  public static ByteBuffer setClipboard(String text, boolean paste) {
    byte[] data = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    ByteBuffer b = ByteBuffer.allocate(1 + 8 + 1 + 4 + data.length);
    b.put((byte) TYPE_SET_CLIPBOARD);
    b.putLong(0); // sequence
    b.put((byte) (paste ? 1 : 0));
    b.putInt(data.length);
    b.put(data);
    b.flip();
    return b;
  }
}
