package top.saymzx.easycontrol.app.client.tools;

import static android.content.ClipDescription.MIMETYPE_TEXT_PLAIN;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.provider.Settings;
import android.util.Pair;
import android.view.Display;
import android.view.MotionEvent;
import android.view.Surface;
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
import top.saymzx.easycontrol.app.scrcpy.RemoteStats;
import top.saymzx.easycontrol.app.client.view.PerfHud;
import top.saymzx.easycontrol.app.helper.PerfHudItems;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.helper.PublicTools;

public class ClientController implements TextureView.SurfaceTextureListener {
  private final Device device;
  // 导航条显示状态：全屏/小窗切换时共享同一份运行时状态，避免被连接配置重置
  private boolean navBarShown = true;
  private final ClientStream clientStream;
  private final MyInterface.MyFunction handle;
  // 视频渲染使用 TextureView（与 1.5.7 一致）：Huawei EMUI/Android 9 上 SurfaceView 的
  // BufferQueue/HWC 呈现延迟比 TextureView 高约 50~60ms，改用 TextureView 可显著降低画面延迟。
  private final TextureView surfaceView = new TextureView(AppData.applicationContext);
  private SurfaceTexture surfaceTexture;
  private Surface currentSurface;
  private volatile ClientPlayer clientPlayer;
  private volatile boolean playerStarting = false;
  // 投屏性能信息（FPS/速率/分辨率），由全屏/小窗的 HUD 订阅显示
  // FPS 统计用独立锁，避免解码输出回调阻塞在 ClientController 监视器上（视图切换等同步方法持锁较重）
  private final Object fpsLock = new Object();
  private long fpsFrameCount = 0;
  private long fpsLastTime = 0;
  private volatile int lastFps = 0;
  private double lastMbps = 0;
  private java.lang.ref.WeakReference<PerfHud> perfHudRef;
  // 远端性能采集线程（低频 3s，按需执行，HUD 关闭或不勾选远端项时不产生开销）
  private volatile boolean remoteCollectStop = false;
  private Thread remoteCollectThread;

  // 网络传输速率（Mbps），由 ScrcpyPlayer 每秒更新
  public void setBitrate(double mbps) {
    lastMbps = mbps;
    updatePerfText();
  }

  // HUD 注册进来接收性能信息
  public void registerPerfHud(PerfHud hud) {
    perfHudRef = new java.lang.ref.WeakReference<>(hud);
    updatePerfText();
  }

  public void unregisterPerfHud(PerfHud hud) {
    if (perfHudRef != null && perfHudRef.get() == hud) perfHudRef = null;
  }

  private SmallView smallView;
  private MiniView miniView;
  private FullActivity fullView;
  // 当前视图状态：1=悬浮图标(Mini) 2=悬浮窗(Small) 3=全屏(Full)，供断线重连后恢复原状态
  public volatile int viewMode = 0;

  private Pair<Integer, Integer> videoSize;
  private Pair<Integer, Integer> maxSize;
  private Pair<Integer, Integer> surfaceSize;
  // 小窗拖拽时的自由宽高（直接指定 textureView 尺寸，绕开按比例 contain 缩放，保证跟手）
  private Pair<Integer, Integer> smallWindowSize;

  // 执行线程：触控/控制动作需要低延迟，提升到显示级优先级
  private final HandlerThread mainThread = new HandlerThread("easycontrol_client_main", Process.THREAD_PRIORITY_URGENT_DISPLAY);
  private Handler mainHandler;
  // 触控专用高优先级发送线程：与菜单/心跳等控制动作隔离，保证触控包按序且不排队
  private final HandlerThread touchThread = new HandlerThread("easycontrol_touch", Process.THREAD_PRIORITY_URGENT_DISPLAY);
  private Handler touchHandler;
  // 剪贴板轮询放独立后台线程，避免 binder 查询阻塞触控/控制队列
  private final HandlerThread clipboardThread = new HandlerThread("easycontrol_clipboard", Process.THREAD_PRIORITY_BACKGROUND);
  private Handler clipboardHandler;
  private volatile boolean closed = false;

  public ClientController(Device device, ClientStream clientStream, MyInterface.MyFunction handle) {
    this.device = device;
    this.navBarShown = device.showNavBarOnConnect;
    this.clientStream = clientStream;
    this.handle = handle;
    mainThread.start();
    mainHandler = new Handler(mainThread.getLooper());
    touchThread.start();
    touchHandler = new Handler(touchThread.getLooper());
    clipboardThread.start();
    clipboardHandler = new Handler(clipboardThread.getLooper());
    surfaceView.setSurfaceTextureListener(this);
    setTouchListener();
    // 启动子服务
    mainHandler.post(this::otherService);
    clipboardHandler.postDelayed(this::clipboardLoop, 2000);
    // 启动远端性能采集（低频、按需）
    RemoteStats.reset();
    remoteCollectThread = new Thread(this::remoteCollectLoop, "easycontrol-remote-stats");
    remoteCollectThread.setDaemon(true);
    remoteCollectThread.start();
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
          clientStream.writeToMain(ControlPacket.createPowerKeyEvent());
          break;
        case "buttonWake":
          clientStream.writeToMain(ControlPacket.createPowerEvent(1));
          break;
        case "buttonLock":
          clientStream.writeToMain(ControlPacket.createPowerEvent(0));
          break;
        case "buttonLight":
          clientStream.writeToMain(ControlPacket.createLightEvent(Display.STATE_ON));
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
        case "writeScrcpyControl":
          if (byteBuffer != null) clientStream.writeScrcpyControl(byteBuffer);
          break;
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
    handleAction("keepAlive", null, 0);
    handleAction("checkSizeAndSite", null, 0);
    mainHandler.postDelayed(this::otherService, 2000);
  }

  private void clipboardLoop() {
    if (closed) return;
    try {
      checkClipBoard();
    } catch (Exception ignored) {
    }
    if (!closed) clipboardHandler.postDelayed(this::clipboardLoop, 2000);
  }

  public boolean isNavBarShown() {
    return navBarShown;
  }

  public void setNavBarShown(boolean shown) {
    this.navBarShown = shown;
  }

  public void setFullView(FullActivity fullView) {
    this.fullView = fullView;
  }

  public TextureView getTextureView() {
    return surfaceView;
  }

  public Surface getCurrentSurface() {
    return currentSurface;
  }

  public void setClientPlayer(ClientPlayer player) {
    clientPlayer = player;
  }

  public void onVideoFrameRendered() {
    // 每渲染一帧统计一次 FPS（由解码输出回调驱动，替代 TextureView 回调）。
    // 不与方法级 synchronized 共用监视器：解码输出回调只做极轻量的计数，不能被 UI 视图切换卡住。
    boolean postUpdate = false;
    synchronized (fpsLock) {
      fpsFrameCount++;
      long now = System.currentTimeMillis();
      if (fpsLastTime == 0) fpsLastTime = now;
      long elapsed = now - fpsLastTime;
      if (elapsed >= 1000) {
        lastFps = (int) (fpsFrameCount * 1000 / elapsed);
        fpsFrameCount = 0;
        fpsLastTime = now;
        postUpdate = true;
      }
    }
    if (postUpdate) AppData.uiHandler.post(this::updatePerfText);
  }

  public Device getDevice() {
    return device;
  }

  // scrcpy 方案：连接成功后注入视频尺寸，驱动触摸坐标换算与画面缩放
  public void setScrcpyVideoSize(int width, int height) {
    if (width <= 0 || height <= 0) return;
    this.videoSize = new Pair<>(width, height);
    // 只在容器尚未提供可用尺寸时兜底；不能用视频原始尺寸覆盖 FullActivity/SmallView 传入的容器尺寸，
    // 否则全屏/小窗会按视频原生分辨率显示（画面缩在中间，无法铺满）。
    if (this.surfaceSize == null) this.surfaceSize = new Pair<>(width, height);
    if (this.maxSize == null) this.maxSize = new Pair<>(width, height);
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
    viewMode = 3;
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
    viewMode = 2;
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
    viewMode = 1;
    // 从小窗最小化时记录小窗当前位置，供悬浮按钮决定吸附边缘还是停留在中间
    int[] sourceRect = (smallView != null && smallView.isShow()) ? smallView.getWindowRect() : null;
    hide();
    if (noFloatPermission()) {
      PublicTools.logToast("controller", AppData.applicationContext.getString(R.string.toast_float_per), true);
      changeToFull();
    } else {
      if (miniView == null) miniView = new MiniView(device.uuid);
      AppData.uiHandler.post(() -> miniView.show(byteBuffer, sourceRect));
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
      String pkg = matcher.group(1);
      Device tempDevice = device.clone(String.valueOf(UUID.randomUUID()));
      tempDevice.name = "----";
      tempDevice.ephemeral = true;
      tempDevice.castMode = top.saymzx.easycontrol.app.entity.CastMode.APP;
      tempDevice.startApp = pkg;
      // 该 APP 有独立配置就用它，否则沿用当前设备配置（clone 已经是设备配置）
      top.saymzx.easycontrol.app.helper.AppStore.applyConfig(tempDevice,
        top.saymzx.easycontrol.app.helper.AppStore.getConfig(device.getOriginUuid(), pkg));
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
    closed = true;
    hide();
    remoteCollectStop = true;
    clipboardThread.quitSafely();
    touchThread.quitSafely();
    mainThread.quitSafely();
    if (perfHudRef != null) perfHudRef.clear();
    // Surface/SurfaceTexture 释放统一放到主线程并排在 hide() 移除视图之后执行，
    // 避免关闭时在 UI 线程同步释放导致卡顿（close 可能由后台线程调用）。
    final Surface releaseSurface = currentSurface;
    final android.graphics.SurfaceTexture releaseTexture = surfaceTexture;
    currentSurface = null;
    surfaceTexture = null;
    if (releaseSurface != null || releaseTexture != null) {
      AppData.uiHandler.post(() -> {
        if (releaseSurface != null) {
          try { releaseSurface.release(); } catch (Exception ignored) {}
        }
        if (releaseTexture != null) {
          try { releaseTexture.release(); } catch (Exception ignored) {}
        }
      });
    }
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
    int height = byteBuffer.getInt();
    final int finalWidth;
    final int finalHeight;
    // 拖拽自适应：宽高独立（不等比），直接用传入的宽高（虚拟屏分辨率会同步跟随）
    boolean dragResize = device.dragResize && device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
    if (dragResize) {
      finalWidth = Math.max(width, 1);
      finalHeight = Math.max(height > 0 ? height : width, 1);
    } else if (videoSize != null && videoSize.first > 0 && videoSize.second > 0) {
      float ratio = (float) videoSize.first / videoSize.second;
      int minWidth = ratio >= 1f ? (int) (minLength * ratio) : minLength;
      width = Math.max(width, minWidth);
      finalWidth = width;
      finalHeight = (int) (width / ratio);
    } else {
      finalWidth = Math.max(width, 1);
      finalHeight = Math.max(height > 0 ? height : finalWidth, 1);
    }
    AppData.uiHandler.post(() -> {
      smallWindowSize = new Pair<>(finalWidth, finalHeight);
      surfaceSize = smallWindowSize;
      ViewGroup.LayoutParams layoutParams = surfaceView.getLayoutParams();
      layoutParams.width = finalWidth;
      layoutParams.height = finalHeight;
      surfaceView.setLayoutParams(layoutParams);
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
    ViewGroup.LayoutParams layoutParams = surfaceView.getLayoutParams();
    layoutParams.width = surfaceSize.first;
    layoutParams.height = surfaceSize.second;
    surfaceView.setLayoutParams(layoutParams);
  }

  // 检查画面是否超出
  private void checkSizeAndSite() {
    // 碎碎念，感谢 波瑠卡 的关爱，今天一家四口一起去医院进年货去了，每人提了一袋子(´；ω；`)
    if (smallView != null) AppData.uiHandler.post(smallView::checkSizeAndSite);
  }

  // 设置视频区域触摸监听
  @SuppressLint("ClickableViewAccessibility")
  private void setTouchListener() {
    surfaceView.setOnTouchListener((view, event) -> {
      if (surfaceSize == null) return true;
      int action = event.getActionMasked();
      if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
        createTouchPacket(event, MotionEvent.ACTION_DOWN, event.getActionIndex());
      } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) createTouchPacket(event, MotionEvent.ACTION_UP, event.getActionIndex());
      else for (int i = 0; i < event.getPointerCount(); i++) createTouchPacket(event, MotionEvent.ACTION_MOVE, i);
      return true;
    });
  }

  // 从覆盖层（全屏左上角的三点按钮）透传一次点击到被控端。
  // 用屏幕绝对坐标并夹到 [0,1]，避开覆盖层 view 的 padding/rotation 造成的坐标偏差；
  // 这样点击三点所在区域就等价于点击被控端画面的同一位置（如左上角的返回）。
  public void forwardClick(float rawX, float rawY) {
    if (surfaceSize == null || surfaceView.getWidth() <= 0 || surfaceView.getHeight() <= 0) return;
    int[] loc = new int[2];
    surfaceView.getLocationOnScreen(loc);
    float x = (rawX - loc[0]) / surfaceView.getWidth();
    float y = (rawY - loc[1]) / surfaceView.getHeight();
    x = Math.max(0f, Math.min(1f, x));
    y = Math.max(0f, Math.min(1f, y));
    sendTouch(MotionEvent.ACTION_DOWN, 0, x, y);
    sendTouch(MotionEvent.ACTION_UP, 0, x, y);
  }

  private final int[] pointerList = new int[20];

  private void sendTouch(int action, long pointerId, float nx, float ny) {
    if (clientStream == null || closed) return;
    final ByteBuffer packet = clientStream.encodeTouch(action, pointerId, nx, ny);
    if (packet == null) return;
    touchHandler.post(() -> {
      if (closed) return;
      try {
        clientStream.writeScrcpyControl(packet);
      } catch (Exception e) {
        byte[] err = ("controller" + AppData.applicationContext.getString(R.string.toast_stream_closed) + "touch").getBytes(StandardCharsets.UTF_8);
        Client.sendAction(device.uuid, "close", ByteBuffer.wrap(err), 0);
      }
    });
  }

  private void createTouchPacket(MotionEvent event, int action, int i) {
    int x = (int) event.getX(i);
    int y = (int) event.getY(i);
    int p = event.getPointerId(i);
    if (action == MotionEvent.ACTION_MOVE) {
      // 减少发送极小抖动（阈值从 4px 降到 2px，降低慢速拖动迟滞）
      int flipX = pointerList[p] - x;
      int flipY = pointerList[10 + p] - y;
      if (flipX > -2 && flipX < 2 && flipY > -2 && flipY < 2) return;
    }
    pointerList[p] = x;
    pointerList[10 + p] = y;
    sendTouch(action, p, (float) x / surfaceSize.first, (float) y / surfaceSize.second);
  }

  // 剪切板
  private volatile String nowClipboardText = "";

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

  private void ensurePlayerInit() {
    if (closed) return;
    Surface s = currentSurface;
    if (s == null || !s.isValid()) return;
    if (clientPlayer != null) {
      clientPlayer.updateSurface(s);
      return;
    }
    if (playerStarting) return;
    playerStarting = true;
    // handle.run() 会创建 ClientPlayer/ScrcpyPlayer，可能阻塞读第一帧，不能放主线程
    new Thread(() -> {
      try {
        handle.run();
      } finally {
        playerStarting = false;
      }
    }, "easycontrol-player-init").start();
  }

  @Override
  public void onSurfaceTextureAvailable(@NonNull SurfaceTexture st, int width, int height) {
    if (closed) return;
    if (surfaceTexture == null) {
      surfaceTexture = st;
      currentSurface = new Surface(st);
      ensurePlayerInit();
    } else if (st != surfaceTexture) {
      // 小窗/全屏切换时 TextureView 会重建 SurfaceTexture：复用旧 SurfaceTexture，
      // 避免重建解码器导致切换闪动/重新等关键帧。
      surfaceView.setSurfaceTexture(surfaceTexture);
    } else {
      if (currentSurface == null || !currentSurface.isValid()) currentSurface = new Surface(st);
      ensurePlayerInit();
    }
  }

  @Override
  public void onSurfaceTextureSizeChanged(@NonNull SurfaceTexture st, int width, int height) {
  }

  @Override
  public boolean onSurfaceTextureDestroyed(@NonNull SurfaceTexture st) {
    // 保留 SurfaceTexture，返回 false 由 ClientController 在 close 时统一释放
    return false;
  }

  @Override
  public void onSurfaceTextureUpdated(@NonNull SurfaceTexture st) {
  }

  // 远端性能采集循环：每 3 秒检查一次，仅当 HUD 开启且勾选了对应项时才执行 shell
  private void remoteCollectLoop() {
    while (!remoteCollectStop) {
      try {
        Thread.sleep(3000);
      } catch (InterruptedException e) {
        break;
      }
      if (remoteCollectStop) break;
      try {
        collectRemoteIfNeeded();
      } catch (Exception ignored) {
        // 断开或命令失败时静默，下一轮重试；连接断开由 otherService 负责重连
      }
    }
  }

  private void collectRemoteIfNeeded() throws Exception {
    if (!AppData.setting.getPerfHudEnabled()) return;
    if (clientStream == null || clientStream.isConnectionLost()) return;
    String sel = AppData.setting.getPerfHudItems();
    if (sel == null || sel.isEmpty()) return;
    boolean any = false;

    if (PerfHudItems.has(sel, "cpu")) {
      String out = safeShell("dumpsys cpuinfo");
      if (out != null) {
        for (String line : out.split("\n")) {
          if (line.trim().startsWith("Load:")) {
            RemoteStats.setCpuLoad(line.trim().substring(5).trim());
            break;
          }
        }
      }
      any = true;
    }
    if (PerfHudItems.has(sel, "mem")) {
      String out = safeShell("cat /proc/meminfo | grep -E 'MemTotal|MemAvailable'");
      if (out != null) {
        long total = -1, avail = -1;
        for (String line : out.split("\n")) {
          String[] parts = line.trim().split("\\s+");
          if (parts.length < 2) continue;
          try {
            if (parts[0].startsWith("MemTotal:")) total = Long.parseLong(parts[1]);
            else if (parts[0].startsWith("MemAvailable:")) avail = Long.parseLong(parts[1]);
          } catch (Exception ignored) {}
        }
        if (total > 0) {
          String mem = (avail >= 0 ? (avail / 1024) + "M/" : "") + (total / 1024) + "M";
          RemoteStats.setMemory(mem);
        }
      }
      any = true;
    }
    if (PerfHudItems.has(sel, "battery") || PerfHudItems.has(sel, "temp") || PerfHudItems.has(sel, "charging")) {
      String out = safeShell("dumpsys battery | grep -E 'level:|temperature:|status:|AC powered:|USB powered:'");
      if (out != null) {
        int level = -1;
        float temp = -1;
        StringBuilder charge = new StringBuilder();
        for (String line : out.split("\n")) {
          String s = line.trim();
          if (s.startsWith("level:")) {
            try { level = Integer.parseInt(s.substring(6).trim()); } catch (Exception ignored) {}
          } else if (s.startsWith("temperature:")) {
            try { temp = Integer.parseInt(s.substring(12).trim()) / 10f; } catch (Exception ignored) {}
          } else if (s.equals("AC powered: true")) charge.append("AC ");
          else if (s.equals("USB powered: true")) charge.append("USB ");
          else if (s.startsWith("status:")) {
            try {
              int st = Integer.parseInt(s.substring(7).trim());
              if (st == 2) charge.append("放电");
              else if (st == 5) charge.append("满电");
            } catch (Exception ignored) {}
          }
        }
        RemoteStats.setBattery(level, temp, charge.toString().trim());
      }
      any = true;
    }
    if (PerfHudItems.has(sel, "wifi")) {
      String out = safeShell("dumpsys wifi | grep -m1 'RSSI:'");
      if (out != null) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("RSSI: (-?\\d+)").matcher(out);
        if (m.find()) {
          try { RemoteStats.setWifiRssi(Integer.parseInt(m.group(1))); } catch (Exception ignored) {}
        }
      }
      any = true;
    }
    if (PerfHudItems.has(sel, "ping")) {
      // 仅在勾选“网络延迟”且 HUD 启用时测；用主控 IP 在被控端 ping
      java.util.ArrayList<String> ips = PublicTools.getLocalIp().first;
      if (ips != null && !ips.isEmpty()) {
        String out = safeShell("ping -c 1 -W 1 " + ips.get(0));
        if (out != null) {
          java.util.regex.Matcher m = java.util.regex.Pattern.compile("time=([0-9.]+) ms").matcher(out);
          if (m.find()) {
            try { RemoteStats.setPingMs(Math.round(Double.parseDouble(m.group(1)))); } catch (Exception ignored) {}
          }
        }
      }
      any = true;
    }
    if (any) AppData.uiHandler.post(this::updatePerfText);
  }

  // shell 命令失败不抛出，返回 null
  private String safeShell(String cmd) {
    try {
      return clientStream.runShell(cmd);
    } catch (Exception e) {
      return null;
    }
  }

  // 按用户勾选组装性能信息文本，推送给已注册的 HUD（每项一行，横条样式由 HUD 合并为单行）
  private void updatePerfText() {
    PerfHud hud = perfHudRef == null ? null : perfHudRef.get();
    if (hud == null) return;
    String sel = AppData.setting.getPerfHudItems();
    boolean showTitle = AppData.setting.getPerfHudShowTitle();
    StringBuilder sb = new StringBuilder();
    boolean first = true;
    if (PerfHudItems.has(sel, "fps")) { if (showTitle) sb.append("FPS: "); sb.append(lastFps); first = false; }
    if (PerfHudItems.has(sel, "bitrate")) {
      if (!first) sb.append('\n');
      if (showTitle) sb.append("码率 ");
      sb.append(String.format(java.util.Locale.US, "%.2f", lastMbps)).append("Mbps"); first = false;
    }
    if (PerfHudItems.has(sel, "resolution") && videoSize != null) {
      if (!first) sb.append('\n');
      if (showTitle) sb.append("分辨率 ");
      sb.append(videoSize.first).append('x').append(videoSize.second); first = false;
    }
    if (PerfHudItems.has(sel, "codec")) {
      if (!first) sb.append('\n');
      if (showTitle) sb.append("格式 ");
      sb.append(VideoStats.getCodec()); first = false;
    }
    if (PerfHudItems.has(sel, "hwdec")) {
      if (!first) sb.append('\n');
      if (showTitle) sb.append("解码方式 ");
      sb.append(VideoStats.isHardware() ? "硬解" : "软解"); first = false;
    }
    if (PerfHudItems.has(sel, "decode")) {
      if (!first) sb.append('\n');
      if (showTitle) sb.append("解码 ");
      sb.append(VideoStats.getDecodeLatencyMs()).append("ms"); first = false;
    }
    if (PerfHudItems.has(sel, "dropped")) {
      if (!first) sb.append('\n');
      if (showTitle) sb.append("丢帧 ");
      sb.append(VideoStats.getDroppedFrames()); first = false;
    }
    if (PerfHudItems.has(sel, "errors")) {
      if (!first) sb.append('\n');
      if (showTitle) sb.append("错误 ");
      sb.append(VideoStats.getDecodeErrors()); first = false;
    }
    if (PerfHudItems.has(sel, "name")) {
      String name = VideoStats.getCodecName();
      if (name != null && !name.isEmpty()) {
        if (!first) sb.append('\n');
        if (name.length() > 32) name = name.substring(name.length() - 32);
        if (showTitle) sb.append("解码器 ");
        sb.append(name);
      }
    }
    // ===== 远端性能（按需采集，3 秒刷新）=====
    if (PerfHudItems.has(sel, "cpu")) {
      String v = RemoteStats.getCpuLoad();
      if (!v.isEmpty()) { if (!first) sb.append('\n'); if (showTitle) sb.append("CPU "); sb.append(v); first = false; }
    }
    if (PerfHudItems.has(sel, "mem")) {
      String v = RemoteStats.getMemory();
      if (!v.isEmpty()) { if (!first) sb.append('\n'); if (showTitle) sb.append("内存 "); sb.append(v); first = false; }
    }
    if (PerfHudItems.has(sel, "battery")) {
      int lv = RemoteStats.getBatteryLevel();
      if (lv >= 0) { if (!first) sb.append('\n'); if (showTitle) sb.append("电量 "); sb.append(lv).append('%'); first = false; }
    }
    if (PerfHudItems.has(sel, "temp")) {
      float t = RemoteStats.getTemperature();
      if (t >= 0) { if (!first) sb.append('\n'); if (showTitle) sb.append("温度 "); sb.append(String.format(java.util.Locale.US, "%.1f", t)).append("℃"); first = false; }
    }
    if (PerfHudItems.has(sel, "charging")) {
      String v = RemoteStats.getCharging();
      if (!v.isEmpty()) { if (!first) sb.append('\n'); if (showTitle) sb.append("充电 "); sb.append(v); first = false; }
    }
    if (PerfHudItems.has(sel, "wifi")) {
      int r = RemoteStats.getWifiRssi();
      if (r != Integer.MIN_VALUE) { if (!first) sb.append('\n'); if (showTitle) sb.append("WiFi "); sb.append(r).append("dBm"); first = false; }
    }
    if (PerfHudItems.has(sel, "ping")) {
      long p = RemoteStats.getPingMs();
      if (p >= 0) { if (!first) sb.append('\n'); if (showTitle) sb.append("延迟 "); sb.append(p).append("ms"); first = false; }
    }
    AppData.uiHandler.post(() -> hud.updateText(sb.toString()));
  }

}
