package top.saymzx.easycontrol.app.client.tools;

import static android.content.ClipDescription.MIMETYPE_TEXT_PLAIN;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.provider.Settings;
import android.util.Pair;
import android.view.Display;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.ViewGroup;

import androidx.annotation.NonNull;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.view.FullActivity;
import top.saymzx.easycontrol.app.client.view.MiniView;
import top.saymzx.easycontrol.app.client.view.SmallView;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.scrcpy.VideoStats;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.helper.PublicTools;

public class ClientController implements TextureView.SurfaceTextureListener {
  private final Device device;
  private final ClientStream clientStream;
  private final MyInterface.MyFunction handle;
  private final TextureView textureView = new TextureView(AppData.applicationContext);
  private SurfaceTexture surfaceTexture;
  // 投屏性能信息（FPS/速率/分辨率），由全屏/小窗的按钮弹框订阅显示
  private long fpsFrameCount = 0;
  private long fpsLastTime = 0;
  private int lastFps = 0;
  private double lastMbps = 0;
  private java.lang.ref.WeakReference<android.widget.TextView> perfTextViewRef;

  // 网络传输速率（Mbps），由 ScrcpyPlayer 每秒更新
  public void setBitrate(double mbps) {
    lastMbps = mbps;
    updatePerfText();
  }

  // 按钮弹框注册一个 TextView 来显示性能信息
  public void registerPerfTextView(android.widget.TextView tv) {
    perfTextViewRef = new java.lang.ref.WeakReference<>(tv);
    updatePerfText();
  }

  public void unregisterPerfTextView(android.widget.TextView tv) {
    if (perfTextViewRef != null && perfTextViewRef.get() == tv) perfTextViewRef = null;
  }

  private SmallView smallView;
  private MiniView miniView;
  private FullActivity fullView;

  private Pair<Integer, Integer> videoSize;
  private Pair<Integer, Integer> maxSize;
  private Pair<Integer, Integer> surfaceSize;
  // 小窗拖拽时的自由宽高（直接指定 textureView 尺寸，绕开按比例 contain 缩放，保证跟手）
  private Pair<Integer, Integer> smallWindowSize;

  // 执行线程
  private final HandlerThread mainThread = new HandlerThread("easycontrol_client_main");
  private Handler mainHandler;

  public ClientController(Device device, ClientStream clientStream, MyInterface.MyFunction handle) {
    this.device = device;
    this.clientStream = clientStream;
    this.handle = handle;
    mainThread.start();
    mainHandler = new Handler(mainThread.getLooper());
    textureView.setSurfaceTextureListener(this);
    setTouchListener();
    // 启动子服务
    mainHandler.post(this::otherService);
  }

  public void handleAction(String action, ByteBuffer byteBuffer, int delay) {
    if (delay == 0) mainHandler.post(() -> handleAction(action, byteBuffer));
    else mainHandler.postDelayed(() -> handleAction(action, byteBuffer), delay);
  }

  private void handleAction(String action, ByteBuffer byteBuffer) {
    try {
      switch (action) {
        case "changeToSmall":
          changeToSmall();
          break;
        case "changeToFull":
          changeToFull();
          break;
        case "changeToMini":
          changeToMini(byteBuffer);
          break;
        case "changeToApp":
          changeToApp();
          break;
        case "buttonPower":
          clientStream.writeToMain(ControlPacket.createPowerEvent(-1));
          break;
        case "buttonWake":
          clientStream.writeToMain(ControlPacket.createPowerEvent(1));
          break;
        case "buttonLock":
          clientStream.writeToMain(ControlPacket.createPowerEvent(0));
          break;
        case "buttonLight":
          clientStream.writeToMain(ControlPacket.createLightEvent(Display.STATE_ON));
          clientStream.writeToMain(ControlPacket.createLightEvent(Display.STATE_OFF));
          break;
        case "buttonLightOff":
          clientStream.writeToMain(ControlPacket.createLightEvent(Display.STATE_UNKNOWN));
          break;
        case "buttonBack":
          clientStream.writeToMain(ControlPacket.createKeyEvent(4, 0));
          break;
        case "buttonHome":
          clientStream.writeToMain(ControlPacket.createKeyEvent(3, 0));
          break;
        case "buttonSwitch":
          clientStream.writeToMain(ControlPacket.createKeyEvent(187, 0));
          break;
        case "buttonRotate":
          clientStream.writeToMain(ControlPacket.createRotateEvent());
          break;
        case "keepAlive":
          clientStream.writeToMain(ControlPacket.createKeepAlive());
          break;
        case "checkSizeAndSite":
          checkSizeAndSite();
          break;
        case "checkClipBoard":
          checkClipBoard();
          break;
        case "updateSite":
          updateSite(byteBuffer);
          break;
        default:
          if (byteBuffer == null) break;
        case "writeByteBuffer":
          // 空载荷直接跳过，避免 writeToMain 内 rewind() 抛 NPE 被误判为连接断开
          if (byteBuffer != null) clientStream.writeToMain(byteBuffer);
          break;
        case "updateMaxSize":
          updateMaxSize(byteBuffer);
          break;
        case "setSmallWindowSize":
          setSmallWindowSize(byteBuffer);
          break;
        case "updateVideoSize":
          updateVideoSize(byteBuffer);
          break;
        case "runShell":
          runShell(byteBuffer);
          break;
        case "setClipBoard":
          setClipBoard(byteBuffer);
          break;
      }
    } catch (Exception ignored) {
      byte[] err = ("controller" + AppData.applicationContext.getString(R.string.toast_stream_closed) + action).getBytes(StandardCharsets.UTF_8);
      Client.sendAction(device.uuid, "close", ByteBuffer.wrap(err), 0);
    }
  }

  private void otherService() {
    // 检测 ADB 连接是否被系统切断（国产 ROM 后台会强制重置后台 app 的 socket）。
    // control 流被关说明整条 ADB 连接已断，触发自动重连；此检测不受网络限制影响（纯本地状态）。
    if (clientStream != null && clientStream.isConnectionLost()) {
      Client.requestReconnect(device.uuid);
      return; // 不再排下一轮心跳，重连会重建 controller
    }
    handleAction("checkClipBoard", null, 0);
    handleAction("keepAlive", null, 0);
    handleAction("checkSizeAndSite", null, 0);
    mainHandler.postDelayed(this::otherService, 2000);
  }

  public void setFullView(FullActivity fullView) {
    this.fullView = fullView;
  }

  public TextureView getTextureView() {
    return textureView;
  }

  public Device getDevice() {
    return device;
  }

  // scrcpy 方案：连接成功后注入视频尺寸，驱动触摸坐标换算与画面缩放
  public void setScrcpyVideoSize(int width, int height) {
    if (width <= 0 || height <= 0) return;
    this.videoSize = new Pair<>(width, height);
    this.surfaceSize = new Pair<>(width, height);
    this.maxSize = new Pair<>(width, height);
    updatePerfText();
    AppData.uiHandler.post(this::reCalculateTextureViewSize);
  }

  // decoder 真实输出尺寸校正：只更新视频比例，不覆盖全屏/小窗容器已设置的 maxSize，
  // 保证按容器可用空间 contain 缩放（长边完整显示，不裁切）。
  public void updateVideoAspect(int width, int height) {
    if (width <= 0 || height <= 0) return;
    if (videoSize != null && videoSize.first == width && videoSize.second == height) return;
    this.videoSize = new Pair<>(width, height);
    if (surfaceSize == null) this.surfaceSize = new Pair<>(width, height);
    updatePerfText();
    AppData.uiHandler.post(this::reCalculateTextureViewSize);
  }

  /** 当前视频画面尺寸（即被控设备按方向缩放后的宽高），用于小窗宽度适配。 */
  public Pair<Integer, Integer> getVideoSize() {
    return videoSize;
  }

  private synchronized void changeToFull() {
    // 必须在 uiHandler 里先移除小窗悬浮窗、再启动 FullActivity。
    // 若 startActivity 先于悬浮窗 removeView 执行，带 FLAG_NOT_FOCUSABLE 的悬浮窗会短暂盖在
    // 全屏 Activity 之上，导致 InputDispatcher 认为"有 focused application 但无 focused window"，
    // 按音量键(系统级按键)时等待焦点窗口超时 8 秒触发 ANR。
    hide();
    AppData.uiHandler.post(() -> {
      Intent intent = new Intent(AppData.mainActivity, FullActivity.class);
      intent.putExtra("uuid", device.uuid);
      AppData.mainActivity.startActivity(intent);
    });
  }

  private synchronized void changeToSmall() {
    hide();
    if (noFloatPermission()) {
      PublicTools.logToast("controller", AppData.applicationContext.getString(R.string.toast_float_per), true);
      changeToFull();
    } else {
      if (smallView == null) smallView = new SmallView(device.uuid);
      AppData.uiHandler.post(smallView::show);
      updateSite(null);
    }
  }

  private synchronized void changeToMini(ByteBuffer byteBuffer) {
    hide();
    if (noFloatPermission()) {
      PublicTools.logToast("controller", AppData.applicationContext.getString(R.string.toast_float_per), true);
      changeToFull();
    } else {
      if (miniView == null) miniView = new MiniView(device.uuid);
      AppData.uiHandler.post(() -> miniView.show(byteBuffer));
    }
  }

  // 检查悬浮窗权限
  private boolean noFloatPermission() {
    // 检查悬浮窗权限，防止某些设备如鸿蒙不兼容
    try {
      return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(AppData.applicationContext);
    } catch (Exception ignored) {
      return false;
    }
  }

  private synchronized void changeToApp() throws Exception {
    if (noFloatPermission()) {
      PublicTools.logToast("controller", AppData.applicationContext.getString(R.string.toast_float_per), true);
      return;
    }
    // 获取当前APP
    String output = clientStream.runShell("dumpsys window | grep mCurrentFocus=Window");
    // 创建匹配器
    Matcher matcher = Pattern.compile(" ([a-zA-Z0-9.]+)/").matcher(output);
    // 进行匹配
    if (matcher.find()) {
      Device tempDevice = device.clone(String.valueOf(UUID.randomUUID()));
      tempDevice.name = "----";
      tempDevice.startApp = matcher.group(1);
      // 为了错开界面
      tempDevice.smallX += 200;
      tempDevice.smallY += 200;
      tempDevice.smallLength -= 200;
      tempDevice.miniY += 200;
      Client.startDevice(tempDevice);
    }
  }

  private synchronized void hide() {
    if (fullView != null) AppData.uiHandler.post(fullView::hide);
    fullView = null;
    if (smallView != null) AppData.uiHandler.post(smallView::hide);
    if (miniView != null) AppData.uiHandler.post(miniView::hide);
  }

  public void close() {
    hide();
    mainThread.quitSafely();
    if (perfTextViewRef != null) perfTextViewRef.clear();
    if (surfaceTexture != null) surfaceTexture.release();
  }

  private static final int minLength = PublicTools.dp2px(200f);

  private void updateMaxSize(ByteBuffer byteBuffer) {
    int width = Math.max(byteBuffer.getInt(), minLength);
    int height = Math.max(byteBuffer.getInt(), minLength);
    this.maxSize = new Pair<>(width, height);
    // 尺寸重新由外部指定时，清除自由尺寸，回到按比例缩放
    this.smallWindowSize = null;
    AppData.uiHandler.post(this::reCalculateTextureViewSize);
  }

  // 小窗拖拽：按视频比例强制等比设置画面尺寸，保证比例永不被拖乱。
  // 注意：本方法运行在后台 HandlerThread，操作 View 必须切回主线程，否则会抛
  // CalledFromWrongThreadException 并被误判为“连接断开”。
  // 强制规则：只取传入宽度作为缩放依据，高度一律按 videoSize 比例换算；
  // 宽度不得小于按比例算出的最小宽度（短边=minLength），触底后宽高一起停。
  private void setSmallWindowSize(ByteBuffer byteBuffer) {
    int width = byteBuffer.getInt();
    final int finalWidth;
    final int finalHeight;
    if (videoSize != null && videoSize.first > 0 && videoSize.second > 0) {
      float ratio = (float) videoSize.first / videoSize.second;
      int minWidth = ratio >= 1f ? (int) (minLength * ratio) : minLength;
      width = Math.max(width, minWidth);
      finalWidth = width;
      finalHeight = (int) (width / ratio);
    } else {
      finalWidth = Math.max(width, 1);
      finalHeight = Math.max(byteBuffer.getInt(), 1);
    }
    AppData.uiHandler.post(() -> {
      smallWindowSize = new Pair<>(finalWidth, finalHeight);
      surfaceSize = smallWindowSize;
      ViewGroup.LayoutParams layoutParams = textureView.getLayoutParams();
      layoutParams.width = finalWidth;
      layoutParams.height = finalHeight;
      textureView.setLayoutParams(layoutParams);
    });
  }

  private void updateVideoSize(ByteBuffer byteBuffer) {
    int width = byteBuffer.getInt();
    int height = byteBuffer.getInt();
    if (width <= 100 || height <= 100) return;
    this.videoSize = new Pair<>(width, height);
    updateSite(null);
    AppData.uiHandler.post(this::reCalculateTextureViewSize);
  }

  private void updateSite(ByteBuffer byteBuffer) {
    if (smallView == null || videoSize == null || !smallView.isShow()) return;
    int x;
    int y;
    boolean isAuto = byteBuffer == null;
    if (videoSize.first < videoSize.second) {
      x = isAuto ? device.smallX : byteBuffer.getInt();
      y = isAuto ? device.smallY : byteBuffer.getInt();
      device.smallX = x;
      device.smallY = y;
    } else {
      x = isAuto ? device.smallXLan : byteBuffer.getInt();
      y = isAuto ? device.smallYLan : byteBuffer.getInt();
      device.smallXLan = x;
      device.smallYLan = y;
    }
    AppData.uiHandler.post(() -> smallView.updateView(x, y));
  }

  // 重新计算TextureView大小
  private void reCalculateTextureViewSize() {
    if (maxSize == null || videoSize == null) return;
    // 小窗自由拖拽期间，尺寸由 smallWindowSize 直接指定，不参与按比例缩放
    if (smallWindowSize != null && smallView != null && smallView.isShow()) return;
    Pair<Integer, Integer> maxSize = this.maxSize;
    if (smallView != null && smallView.isShow()) {
      if (videoSize.first < videoSize.second) maxSize = new Pair<>(this.maxSize.first, this.maxSize.first);
      else maxSize = new Pair<>(this.maxSize.second, this.maxSize.second);
    }
    // 根据原画面大小videoSize计算在maxSize空间内的最大缩放大小
    int tmp1 = videoSize.second * maxSize.first / videoSize.first;
    // 横向最大不会超出
    if (maxSize.second > tmp1) surfaceSize = new Pair<>(maxSize.first, tmp1);
      // 竖向最大不会超出
    else surfaceSize = new Pair<>(videoSize.first * maxSize.second / videoSize.second, maxSize.second);
    // 更新大小
    ViewGroup.LayoutParams layoutParams = textureView.getLayoutParams();
    layoutParams.width = surfaceSize.first;
    layoutParams.height = surfaceSize.second;
    textureView.setLayoutParams(layoutParams);
  }

  // 检查画面是否超出
  private void checkSizeAndSite() {
    // 碎碎念，感谢 波瑠卡 的关爱，今天一家四口一起去医院进年货去了，每人提了一袋子(´；ω；`)
    if (smallView != null) AppData.uiHandler.post(smallView::checkSizeAndSite);
  }

  // 设置视频区域触摸监听
  @SuppressLint("ClickableViewAccessibility")
  private void setTouchListener() {
    textureView.setOnTouchListener((view, event) -> {
      if (surfaceSize == null) return true;
      int action = event.getActionMasked();
      if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
        int i = event.getActionIndex();
        pointerDownTime[i] = event.getEventTime();
        createTouchPacket(event, MotionEvent.ACTION_DOWN, i);
      } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) createTouchPacket(event, MotionEvent.ACTION_UP, event.getActionIndex());
      else for (int i = 0; i < event.getPointerCount(); i++) createTouchPacket(event, MotionEvent.ACTION_MOVE, i);
      return true;
    });
  }

  // 从覆盖层（全屏左上角的三点按钮）透传一次点击到被控端。
  // 用屏幕绝对坐标并夹到 [0,1]，避开覆盖层 view 的 padding/rotation 造成的坐标偏差；
  // 这样点击三点所在区域就等价于点击被控端画面的同一位置（如左上角的返回）。
  public void forwardClick(float rawX, float rawY) {
    if (surfaceSize == null || textureView.getWidth() <= 0 || textureView.getHeight() <= 0) return;
    int[] loc = new int[2];
    textureView.getLocationOnScreen(loc);
    float x = (rawX - loc[0]) / textureView.getWidth();
    float y = (rawY - loc[1]) / textureView.getHeight();
    x = Math.max(0f, Math.min(1f, x));
    y = Math.max(0f, Math.min(1f, y));
    handleAction("writeByteBuffer", ControlPacket.createTouchEvent(MotionEvent.ACTION_DOWN, 0, x, y, 0), 0);
    handleAction("writeByteBuffer", ControlPacket.createTouchEvent(MotionEvent.ACTION_UP, 0, x, y, 0), 0);
  }

  private final int[] pointerList = new int[20];
  private final long[] pointerDownTime = new long[10];

  private void createTouchPacket(MotionEvent event, int action, int i) {
    int offsetTime = (int) (event.getEventTime() - pointerDownTime[i]);
    int x = (int) event.getX(i);
    int y = (int) event.getY(i);
    int p = event.getPointerId(i);
    if (action == MotionEvent.ACTION_MOVE) {
      // 减少发送小范围移动(小于4的圆内不做处理)
      int flipY = pointerList[10 + p] - y;
      if (flipY > -4 && flipY < 4) {
        int flipX = pointerList[p] - x;
        if (flipX > -4 && flipX < 4) return;
      }
    }
    pointerList[p] = x;
    pointerList[10 + p] = y;
    handleAction("writeByteBuffer", ControlPacket.createTouchEvent(action, p, (float) x / surfaceSize.first, (float) y / surfaceSize.second, offsetTime), 0);
  }

  // 剪切板
  private String nowClipboardText = "";

  private void checkClipBoard() {
    if (!device.listenClip) return;
    ClipData clipBoard = AppData.clipBoard.getPrimaryClip();
    if (clipBoard != null && clipBoard.getItemCount() > 0) {
      String newClipBoardText = String.valueOf(clipBoard.getItemAt(0).getText());
      if (!Objects.equals(nowClipboardText, newClipBoardText)) {
        nowClipboardText = newClipBoardText;
        handleAction("writeByteBuffer", ControlPacket.createClipboardEvent(nowClipboardText), 0);
      }
    }
  }

  private void setClipBoard(ByteBuffer byteBuffer) {
    nowClipboardText = new String(byteBuffer.array());
    AppData.clipBoard.setPrimaryClip(ClipData.newPlainText(MIMETYPE_TEXT_PLAIN, nowClipboardText));
  }

  private void runShell(ByteBuffer byteBuffer) throws Exception {
    String cmd = new String(byteBuffer.array());
    clientStream.runShell(cmd);
  }

  @Override
  public void onSurfaceTextureAvailable(@NonNull SurfaceTexture surfaceTexture, int i, int i1) {
    // 初始化
    if (this.surfaceTexture == null) {
      this.surfaceTexture = surfaceTexture;
      handle.run();
    } else textureView.setSurfaceTexture(this.surfaceTexture);
  }

  @Override
  public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture surfaceTexture, int i, int i1) {
  }

  @Override
  public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture surfaceTexture) {
    return false;
  }

  @Override
  public void onSurfaceTextureUpdated(@NonNull SurfaceTexture surfaceTexture) {
    // 每渲染一帧统计一次 FPS（用当前显示帧率反映流畅度）
    fpsFrameCount++;
    long now = System.currentTimeMillis();
    if (fpsLastTime == 0) fpsLastTime = now;
    long elapsed = now - fpsLastTime;
    if (elapsed >= 1000) {
      lastFps = (int) (fpsFrameCount * 1000 / elapsed);
      fpsFrameCount = 0;
      fpsLastTime = now;
      updatePerfText();
    }
  }

  // 组装性能信息文本（帧率 + 速率 + 分辨率 + 解码信息），更新到已注册的 TextView
  private void updatePerfText() {
    android.widget.TextView tv = perfTextViewRef == null ? null : perfTextViewRef.get();
    if (tv == null) return;
    StringBuilder sb = new StringBuilder();
    sb.append("FPS: ").append(lastFps).append("  ");
    sb.append(String.format(java.util.Locale.US, "%.2f", lastMbps)).append("Mbps");
    if (videoSize != null) sb.append('\n').append(videoSize.first).append('x').append(videoSize.second);
    // 视频格式 + 硬解/软解
    sb.append(" · ").append(VideoStats.getCodec()).append(' ')
      .append(VideoStats.isHardware() ? "硬解" : "软解");
    // 解码耗时 + 丢帧 + 解码错误
    sb.append('\n').append("解码 ").append(VideoStats.getDecodeLatencyMs()).append("ms")
      .append("  丢帧 ").append(VideoStats.getDroppedFrames())
      .append("  错误 ").append(VideoStats.getDecodeErrors());
    // 解码器名称（过长时截断，避免撑宽菜单）
    String name = VideoStats.getCodecName();
    if (name != null && !name.isEmpty()) {
      if (name.length() > 32) name = name.substring(name.length() - 32);
      sb.append('\n').append(name);
    }
    AppData.uiHandler.post(() -> tv.setText(sb.toString()));
  }

}
