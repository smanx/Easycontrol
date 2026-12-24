package top.saymzx.easycontrol.app.client.view;

import android.annotation.SuppressLint;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.os.Build;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.Pair;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.Toast;

import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.client.tools.ControlPacket;
import top.saymzx.easycontrol.app.databinding.ModuleSmallViewBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;

public class SmallView extends ViewOutlineProvider {
  private final Device device;
  private ClientController clientController;
  private boolean isShow = false;
  private boolean light = true;
  private PerfHud perfHud;
  // 四角拖动缩放中：期间禁用 checkSizeAndSite 的自动位置钳制，
  // 否则每 2 秒的自动修正会在拖动中途把窗口跳走，松手后又跳回，表现为拖动过程错乱。
  private volatile boolean isResizing = false;
  // 拖拽自适应：节流发 resize，记住最后一次拖动尺寸以便松手时补发最终值
  private long lastResizeTime = 0;
  private int lastDragWidth = 0;
  private int lastDragHeight = 0;

  // 当前显示中的投屏悬浮窗(root)集合：用于判断是否只有单个窗口。
  // 单窗口时无需置顶（本就在最上层），且 removeView+addView 置顶会重建 InputChannel 导致
  // input frame 与渲染位置错位、窗口「假死」；只有多窗口并存时才需要置顶被操控的那个。
  private static final java.util.Set<View> activeOverlays =
    java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

  // 悬浮窗
  private final ModuleSmallViewBinding smallView = ModuleSmallViewBinding.inflate(LayoutInflater.from(AppData.applicationContext));
  private final WindowManager.LayoutParams smallViewParams =
    new WindowManager.LayoutParams(
      WindowManager.LayoutParams.WRAP_CONTENT,
      WindowManager.LayoutParams.WRAP_CONTENT,
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
      LayoutParamsFlagFocus,
      PixelFormat.TRANSLUCENT
    );

  private static final int LayoutParamsFlagFocus = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
  private static final int LayoutParamsFlagNoFocus = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;

  // 当前置顶的投屏悬浮窗（SmallView/MiniView 共用）。同 type 的 overlay 窗口 Z 序由 addView 顺序决定，
  // updateViewLayout 不重排层级，唯一可靠的置顶方式是 removeView + addView 重新追加到窗口链表末尾。
  private static java.lang.ref.WeakReference<View> topOverlay = new java.lang.ref.WeakReference<>(null);

  // 把某个投屏悬浮窗置顶：仅当它不是当前顶层窗口时，先移除再重新添加（复用同一 root 与 params）。
  public static void bringOverlayToFront(View root, WindowManager.LayoutParams params) {
    if (root == null || params == null) return;
    if (topOverlay.get() == root) return; // 已在顶层，避免无谓的 detach/attach
    // 只有一个投屏窗口时无需置顶：它本就在最上层；且 removeView+addView 会重建 InputChannel，
    // 使 input frame 与渲染位置错位，导致窗口无法拖动/菜单无响应。多窗口时才需要置顶被操控者。
    if (activeOverlays.size() < 2) return;
    try {
      AppData.windowManager.removeView(root);
    } catch (Exception ignored) {
    }
    try {
      AppData.windowManager.addView(root, params);
      topOverlay = new java.lang.ref.WeakReference<>(root);
    } catch (Exception ignored) {
    }
  }

  // 注册/注销显示中的投屏悬浮窗（SmallView 与 MiniView 共用）
  static void registerOverlay(View root) {
    if (root != null) activeOverlays.add(root);
  }

  static void unregisterOverlay(View root) {
    if (root != null) activeOverlays.remove(root);
  }

  // 窗口被移除时，若它是当前顶层窗口则清空记录
  static void clearTopOverlay(View root) {
    if (topOverlay.get() == root) topOverlay = new java.lang.ref.WeakReference<>(null);
  }

  // MiniView 显示时登记为顶层窗口（小窗/悬浮按钮共用同一层级记录）
  public static void setTopOverlay(View root) {
    topOverlay = new java.lang.ref.WeakReference<>(root);
  }

  public SmallView(String uuid) {
    device = Client.getDevice(uuid);
    clientController = Client.getClientController(uuid);
    if (device == null || clientController == null) return;
    smallViewParams.gravity = Gravity.START | Gravity.TOP;
    // 导航条状态由 ClientController 统一持有，继承当前运行时状态而非连接配置
    setNavBarHide(clientController.isNavBarShown());
    // 设置监听控制
    setFloatVideoListener();
    setReSizeListener();
    setBarListener();
    setButtonListener();
    setKeyEvent();
    // 设置圆角
    smallView.body.setOutlineProvider(this);
    smallView.body.setClipToOutline(true);
  }

  public void show() {
    if (device == null || clientController == null) return;
    setNavBarHide(clientController.isNavBarShown());
    // 初始化
    smallView.barView.setVisibility(View.GONE);
    smallViewParams.x = device.smallX;
    smallViewParams.y = device.smallY;
    updateMaxSize();
    if (!Objects.equals(device.startApp, "")) {
      smallView.buttonHome.setVisibility(View.GONE);
      smallView.buttonSwitch.setVisibility(View.GONE);
      smallView.textureViewLayout.setPadding(0, PublicTools.dp2px(25f), 0, 0);
    }
    // "切换应用到单应用投屏"按钮：镜像/空扩展屏显示，单应用投屏隐藏
    smallView.buttonApp.setVisibility(
      device.castMode != top.saymzx.easycontrol.app.entity.CastMode.APP ? View.VISIBLE : View.GONE);
    // 自定义分辨率(2:1)；自定义分辨率/PPI 只对扩展屏/单应用生效，镜像投屏忽略该配置
    boolean customResolutionApplies = device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR
      && device.customResolutionOnConnect;
    if (!customResolutionApplies && device.changeResolutionOnRunning) clientController.handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent(0.5f), 0);
    // 显示
    AppData.windowManager.addView(smallView.getRoot(), smallViewParams);
    registerOverlay(smallView.getRoot());
    topOverlay = new java.lang.ref.WeakReference<>(smallView.getRoot()); // 新显示的窗口即顶层
    smallView.textureViewLayout.addView(clientController.getTextureView(), 0);
    // 性能信息 HUD：覆盖在投屏画面顶部，可拖动；SmallView 对象复用，仅重新挂载并注册
    if (perfHud == null) perfHud = new PerfHud(AppData.applicationContext);
    perfHud.attach(smallView.getRoot(), true, smallView.body);
    clientController.registerPerfHud(perfHud);
    ViewTools.viewAnim(smallView.getRoot(), true, 0, PublicTools.dp2px(40f), null);
    isShow = true;
    // 本机屏幕常亮策略（悬浮小窗模式）
    top.saymzx.easycontrol.app.helper.ScreenOnManager.start(
      top.saymzx.easycontrol.app.helper.ScreenOnManager.MODE_SMALL);
  }

  public void hide() {
    if (device == null || clientController == null) return;
    try {
      if (perfHud != null) {
        clientController.unregisterPerfHud(perfHud);
        perfHud.detach();
      }
    } catch (Exception ignored) {
    }
    try {
      smallView.textureViewLayout.removeView(clientController.getTextureView());
    } catch (Exception ignored) {
    }
    try {
      AppData.windowManager.removeView(smallView.getRoot());
    } catch (Exception ignored) {
    }
    unregisterOverlay(smallView.getRoot());
    clearTopOverlay(smallView.getRoot());
    isShow = false;
    top.saymzx.easycontrol.app.helper.ScreenOnManager.release();
  }

  // 设置焦点监听
  @SuppressLint("ClickableViewAccessibility")
  private void setFloatVideoListener() {
    smallView.getRoot().setOnTouchHandle(event -> {
      if (event.getAction() == MotionEvent.ACTION_DOWN)
        top.saymzx.easycontrol.app.helper.ScreenOnManager.touch();
      // 手势结束后置顶当前操控的窗口：bringOverlayToFront 内部仅当多窗口并存时才真正置顶
      // （单窗口跳过，避免 removeView+addView 重建 InputChannel 造成窗口假死）。
      // 必须在 ACTION_UP 且 post 到下一消息循环，避免 ACTION_DOWN 重建窗口破坏正在进行的 touch target。
      if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
        smallView.getRoot().post(() -> bringOverlayToFront(smallView.getRoot(), smallViewParams));
      }
      if (event.getAction() == MotionEvent.ACTION_OUTSIDE) {
        if (device.smallToMiniOnRunning) clientController.handleAction("changeToMini", ByteBuffer.wrap("changeToSmall".getBytes()), 0);
        else if (smallViewParams.flags != LayoutParamsFlagNoFocus) {
          smallView.editText.clearFocus();
          smallViewParams.flags = LayoutParamsFlagNoFocus;
          AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
        }
      } else if (smallViewParams.flags != LayoutParamsFlagFocus) {
        smallViewParams.flags = LayoutParamsFlagFocus;
        AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
        smallView.editText.requestFocus();
      }
    });
  }

  // 设置上横条监听控制
  @SuppressLint("ClickableViewAccessibility")
  private void setBarListener() {
    AtomicBoolean isFilp = new AtomicBoolean(false);
    AtomicInteger xx = new AtomicInteger();
    AtomicInteger yy = new AtomicInteger();
    AtomicInteger paramsX = new AtomicInteger();
    AtomicInteger paramsY = new AtomicInteger();
    smallView.bar.setOnTouchListener((v, event) -> {
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN: {
          xx.set((int) event.getRawX());
          yy.set((int) event.getRawY());
          paramsX.set(smallViewParams.x);
          paramsY.set(smallViewParams.y);
          isFilp.set(false);
          break;
        }
        case MotionEvent.ACTION_MOVE: {
          int x = (int) event.getRawX();
          int y = (int) event.getRawY();
          int flipX = x - xx.get();
          int flipY = y - yy.get();
          // 适配一些机器将点击视作小范围移动(小于4的圆内不做处理)
          if (!isFilp.get()) {
            if (flipX * flipX + flipY * flipY < 16) return true;
            isFilp.set(true);
          }
          // 拖动限制，避免拖到状态栏
          if (y < statusBarHeight + 10) return true;
          // 更新
          updateSite(paramsX.get() + flipX, paramsY.get() + flipY);
          break;
        }
        case MotionEvent.ACTION_UP:
          if (!isFilp.get()) changeBarView();
          break;
      }
      return true;
    });
  }

  // 设置按钮监听
  private void setButtonListener() {
    smallView.buttonBack.setOnClickListener(v -> clientController.handleAction("buttonBack", null, 0));
    smallView.buttonHome.setOnClickListener(v -> clientController.handleAction("buttonHome", null, 0));
    smallView.buttonSwitch.setOnClickListener(v -> clientController.handleAction("buttonSwitch", null, 0));
    smallView.buttonApp.setOnClickListener(v -> {
      clientController.handleAction("changeToApp", null, 0);
      changeBarView();
    });
    smallView.buttonMini.setOnClickListener(v -> clientController.handleAction("changeToMini", null, 0));
    smallView.buttonFull.setOnClickListener(v -> clientController.handleAction("changeToFull", null, 0));
    smallView.buttonClose.setOnClickListener(v -> Client.sendAction(device.uuid, "close", null, 0));
    smallView.buttonRotate.setOnClickListener(v -> {
      clientController.handleAction("buttonRotate", null, 0);
      changeBarView();
    });
    smallView.buttonNavBar.setOnClickListener(v -> {
      setNavBarHide(smallView.navBar.getVisibility() == View.GONE);
      changeBarView();
    });
    smallView.buttonPower.setOnClickListener(v -> {
      clientController.handleAction("buttonPower", null, 0);
      changeBarView();
    });
    smallView.buttonLight.setOnClickListener(v -> {
      light = !light;
      smallView.buttonLight.setImageResource(light ? R.drawable.lightbulb_off : R.drawable.lightbulb);
      clientController.handleAction(light ? "buttonLight" : "buttonLightOff", null, 0);
      changeBarView();
    });
    // 第三行：返回 / 主页 / 最近任务 / 快速切换应用
    smallView.buttonMenuBack.setOnClickListener(v -> {
      clientController.handleAction("buttonBack", null, 0);
      changeBarView();
    });
    smallView.buttonMenuHome.setOnClickListener(v -> {
      clientController.handleAction("buttonHome", null, 0);
      changeBarView();
    });
    smallView.buttonMenuSwitch.setOnClickListener(v -> {
      clientController.handleAction("buttonSwitch", null, 0);
      changeBarView();
    });
    smallView.buttonMenuApp.setOnClickListener(v -> {
      showSwitchAppDialog();
      changeBarView();
    });
    // 切应用入口仅单应用投屏时显示
    smallView.buttonMenuApp.setVisibility(
      Client.getCastMode(device.uuid) == top.saymzx.easycontrol.app.entity.CastMode.APP ? View.VISIBLE : View.GONE);
  }

  // 快速切换应用：收藏 + 最近运行，选中后无缝切换（数据流不断）
  private void showSwitchAppDialog() {
    java.util.LinkedHashMap<String, String> apps = new java.util.LinkedHashMap<>();
    // 收藏/最近数据按真实设备 uuid 存储；device.uuid 是多实例随机 uuid，须用 originUuid
    String originUuid = device.getOriginUuid();
    for (String pkg : top.saymzx.easycontrol.app.helper.AppStore.getFavorites(originUuid)) apps.put(pkg, pkg);
    for (top.saymzx.easycontrol.app.helper.AppStore.RecentApp r : top.saymzx.easycontrol.app.helper.AppStore.getRecents(originUuid))
      apps.put(r.pkg, r.name == null || r.name.isEmpty() ? r.pkg : r.name);
    if (apps.isEmpty()) {
      Toast.makeText(AppData.applicationContext, R.string.no_quick_app, Toast.LENGTH_SHORT).show();
      return;
    }
    String[] names = apps.values().toArray(new String[0]);
    String[] pkgs = apps.keySet().toArray(new String[0]);
    android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(AppData.mainActivity)
      .setTitle(R.string.switch_app_title)
      .setItems(names, (d, which) -> {
        Client.switchApp(device.uuid, pkgs[which]); // 切换当前实例，用实例 uuid
        top.saymzx.easycontrol.app.helper.AppStore.addRecent(originUuid, pkgs[which], names[which]);
      })
      .setNegativeButton(android.R.string.cancel, null)
      .create();
    // 投屏悬浮窗是 TYPE_APPLICATION_OVERLAY，普通 Dialog 会被它盖住；
    // 这里把弹框也设为同类型（后显示的层级更高），确保浮在投屏画面之上。
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
      dialog.getWindow().setType(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
    else
      dialog.getWindow().setType(android.view.WindowManager.LayoutParams.TYPE_PHONE);
    dialog.show();
  }

  // 导航栏隐藏
  private void setNavBarHide(boolean isShow) {
    clientController.setNavBarShown(isShow);
    smallView.navBar.setVisibility(isShow ? View.VISIBLE : View.GONE);
    smallView.buttonNavBar.setImageResource(isShow ? R.drawable.not_equal : R.drawable.equals);
  }

  private void changeBarView() {
    boolean toShowView = smallView.barView.getVisibility() == View.GONE;
    ViewTools.viewAnim(smallView.barView, toShowView, 0, PublicTools.dp2px(-40f), (isStart -> {
      if (isStart && toShowView) smallView.barView.setVisibility(View.VISIBLE);
      else if (!isStart && !toShowView) smallView.barView.setVisibility(View.GONE);
    }));
  }

  // 设置四角拖动缩放监听
  @SuppressLint("ClickableViewAccessibility")
  private void setReSizeListener() {
    // 等比缩放：按下时记录画面宽高与视频比例，拖动时把 dy 换算成等效宽度增量，
    // 取水平/竖直方向中位移较大的作为缩放依据，再按视频比例算出高度，保证比例不变。
    // left/top 表示拖动的是左/上角：此时窗口被拖动的角要跟着手指走，因此窗口位置(x,y)要随之调整，
    // 使对角的角保持固定（右下角拖动时窗口位置不变，与原逻辑一致）。
    bindResize(smallView.reSizeBr, false, false);
    bindResize(smallView.reSizeBl, true, false);
    bindResize(smallView.reSizeTr, false, true);
    bindResize(smallView.reSizeTl, true, true);
  }

  private void bindResize(android.view.View handle, final boolean left, final boolean top) {
    final int[] downX = new int[1];
    final int[] downY = new int[1];
    final int[] startWidth = new int[1];
    final int[] startHeight = new int[1];
    final float[] ratio = new float[1];
    handle.setOnTouchListener((v, event) -> {
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          downX[0] = (int) event.getRawX();
          downY[0] = (int) event.getRawY();
          ViewGroup.LayoutParams lp = clientController.getTextureView().getLayoutParams();
          startWidth[0] = lp.width;
          startHeight[0] = lp.height;
          Pair<Integer, Integer> vs = clientController.getVideoSize();
          ratio[0] = (vs != null && vs.second != 0) ? (float) vs.first / vs.second : (float) startWidth[0] / startHeight[0];
          isResizing = true;
          break;
        case MotionEvent.ACTION_MOVE:
          int dx = (int) event.getRawX() - downX[0];
          int dy = (int) event.getRawY() - downY[0];
          // 左/上角：向外拖（dx<0 或 dy<0）应放大，故取反
          int effDx = left ? -dx : dx;
          int effDy = top ? -dy : dy;
          int minLength = PublicTools.dp2px(200f);
          int width, height;
          if (dragResizeEnabled()) {
            // 拖拽自适应：宽高各自跟随手指独立变化，不必保持比例（虚拟屏分辨率会同步跟着变）
            width = Math.max(startWidth[0] + effDx, minLength);
            height = Math.max(startHeight[0] + effDy, minLength);
          } else {
            // 普通模式：强制等比，取较大位移为基准
            float deltaByHeight = effDy * ratio[0];
            float delta = Math.abs(effDx) >= Math.abs(deltaByHeight) ? effDx : deltaByHeight;
            width = startWidth[0] + (int) delta;
            int minWidth = ratio[0] >= 1f ? (int) (minLength * ratio[0]) : minLength;
            width = Math.max(width, minWidth);
            height = 0; // 控制器按 ratio 从 width 算高度
          }

          // 拖动中只改画面尺寸，窗口 WRAP_CONTENT 自动缩放，实时流畅。
          // 不调 updateViewLayout 改位置——那会触发窗口重测吞掉尺寸，导致"只平移不放大"。
          setSmallWindowSize(width, height);
          break;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
          isResizing = false;
          flushDragResize();
          break;
      }
      return true;
    });
  }

  // 直接把宽高交给控制器设置，绕开按比例 contain 缩放
  private void setSmallWindowSize(int width, int height) {
    ByteBuffer byteBuffer = ByteBuffer.allocate(8);
    byteBuffer.putInt(width);
    byteBuffer.putInt(height);
    byteBuffer.flip();
    clientController.handleAction("setSmallWindowSize", byteBuffer, 0);
    // 拖拽自适应：宽高独立（不等比），窗口像素尺寸即虚拟屏目标分辨率，节流发送
    if (dragResizeEnabled()) {
      int w = width;
      int h = height > 0 ? height : width;
      lastDragWidth = w;
      lastDragHeight = h;
      long now = System.currentTimeMillis();
      if (now - lastResizeTime >= 300) {
        lastResizeTime = now;
        sendResize(w, h);
      }
    }
  }

  // 拖拽自适应是否生效：仅扩展屏/单应用且配置开启
  private boolean dragResizeEnabled() {
    return device.dragResize && device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR;
  }

  // 松手时补发最终分辨率（避开节流丢失最后一次）
  private void flushDragResize() {
    if (dragResizeEnabled() && lastDragWidth > 0)
      sendResize(lastDragWidth, lastDragHeight);
  }

  private void sendResize(int width, int height) {
    clientController.handleAction("writeByteBuffer",
      top.saymzx.easycontrol.app.client.tools.ControlPacket.createChangeResolutionEvent(width, height), 0);
  }

  private void updateSite(int x, int y) {
    ByteBuffer byteBuffer = ByteBuffer.allocate(8);
    byteBuffer.putInt(x);
    byteBuffer.putInt(y);
    byteBuffer.flip();
    clientController.handleAction("updateSite", byteBuffer, 0);
  }

  public void updateView(int x, int y) {
    smallViewParams.x = x;
    smallViewParams.y = y;
    AppData.windowManager.updateViewLayout(smallView.getRoot(), smallViewParams);
  }

  private void updateMaxSize() {
    ByteBuffer byteBuffer = ByteBuffer.allocate(8);
    byteBuffer.putInt(device.smallLength);
    byteBuffer.putInt(device.smallLengthLan);
    byteBuffer.flip();
    clientController.handleAction("updateMaxSize", byteBuffer, 0);
  }

  public boolean isShow() {
    return isShow;
  }

  // 当前小窗在屏幕上的位置与尺寸（用于最小化到悬浮按钮时决定吸附/停留位置）
  public int[] getWindowRect() {
    int w = smallView.getRoot().getWidth();
    int h = smallView.getRoot().getHeight();
    if (w <= 0) w = clientController.getTextureView().getWidth();
    if (h <= 0) h = clientController.getTextureView().getHeight();
    return new int[]{smallViewParams.x, smallViewParams.y, w, h};
  }

  // 设置键盘监听
  private void setKeyEvent() {
    smallView.editText.setInputType(InputType.TYPE_NULL);
    smallView.editText.setOnKeyListener((v, keyCode, event) -> {
      if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
        clientController.handleAction("writeByteBuffer", ControlPacket.createKeyEvent(event.getKeyCode(), event.getMetaState()), 0);
        return true;
      }
      return false;
    });
  }

  // 检查画面是否超出
  public void checkSizeAndSite() {
    if (!isShow || isResizing) return;
    DisplayMetrics screenSize = PublicTools.getScreenSize();
    int screenMaxWidth = screenSize.widthPixels - 50;
    int screenMaxHeight = screenSize.heightPixels - statusBarHeight - 50;
    ViewGroup.LayoutParams textureViewLayoutParams = clientController.getTextureView().getLayoutParams();
    int width = textureViewLayoutParams.width;
    int height = textureViewLayoutParams.height;
    int startX = smallViewParams.x;
    int startY = smallViewParams.y;
    // 检测到大小超出：按视频比例等比钳制回屏幕范围
    if (width > screenMaxWidth + 200 || height > screenMaxHeight + 200) {
      float ratio = (float) width / height;
      int fitWidth = Math.min(width, screenMaxWidth);
      int fitHeight = (int) (fitWidth / ratio);
      if (fitHeight > screenMaxHeight) {
        fitHeight = screenMaxHeight;
        fitWidth = (int) (fitHeight * ratio);
      }
      setSmallWindowSize(fitWidth, fitHeight);
      updateSite(0, statusBarHeight);
      return;
    }
    // 检测到位置超出过多
    int halfWidth = (int) (width * 0.5);
    if (startX < -1 * halfWidth) updateSite(-1 * halfWidth + 50, startY);
    if (startX > screenSize.widthPixels - halfWidth) updateSite(screenSize.widthPixels - halfWidth - 50, startY);
    if (startY < statusBarHeight / 2) updateSite(startX, statusBarHeight);
    if (startY > screenSize.heightPixels - 100) updateSite(startX, screenSize.heightPixels - 200);
  }

  @Override
  public void getOutline(View view, Outline outline) {
    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), AppData.applicationContext.getResources().getDimension(R.dimen.cron));
  }

  private static int statusBarHeight = 0;

  static {
    @SuppressLint("InternalInsetResource") int resourceId = AppData.applicationContext.getResources().getIdentifier("status_bar_height", "dimen", "android");
    if (resourceId > 0) {
      statusBarHeight = AppData.applicationContext.getResources().getDimensionPixelSize(resourceId);
    }
  }

}
