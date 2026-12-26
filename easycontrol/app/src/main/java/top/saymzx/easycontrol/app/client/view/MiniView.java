package top.saymzx.easycontrol.app.client.view;

import android.annotation.SuppressLint;
import android.graphics.PixelFormat;
import android.os.Build;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;

import java.nio.ByteBuffer;

import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.databinding.ModuleMiniViewBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;

public class MiniView {

  private static final long IDLE_DELAY_MS = 3000L;
  private static final float IDLE_ALPHA = 0.35f;
  private static final int EDGE_NONE = 0;
  private static final int EDGE_LEFT = 1;
  private static final int EDGE_RIGHT = 2;
  private static final int EDGE_TOP = 3;
  private static final int EDGE_BOTTOM = 4;

  private final Device device;
  private ClientController clientController;
  private Thread timeoutListenerThread;
  private long lastTouchTIme = 0;
  private final int touchSlop;
  private final int snapThreshold;

  // 拖拽状态
  private float downRawX, downRawY;
  private int startX, startY;
  private boolean dragging;
  // 闲置状态：靠边缩成极小按钮 / 居中变半透明
  private boolean collapsed = false;
  private int collapsedSide = EDGE_NONE;
  private final Runnable idleRunnable = this::onIdleTimeout;

  // 迷你悬浮窗
  private final ModuleMiniViewBinding miniView = ModuleMiniViewBinding.inflate(LayoutInflater.from(AppData.applicationContext));
  private final WindowManager.LayoutParams miniViewParams = new WindowManager.LayoutParams(
    WindowManager.LayoutParams.WRAP_CONTENT,
    WindowManager.LayoutParams.WRAP_CONTENT,
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE,
    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
    PixelFormat.TRANSLUCENT
  );

  public MiniView(String uuid) {
    device = Client.getDevice(uuid);
    clientController = Client.getClientController(uuid);
    if (device == null || clientController == null) {
      touchSlop = 0;
      snapThreshold = 0;
      return;
    }
    touchSlop = ViewConfiguration.get(AppData.applicationContext).getScaledTouchSlop();
    snapThreshold = PublicTools.dp2px(16f);
    miniViewParams.gravity = Gravity.START | Gravity.TOP;
    miniViewParams.x = device.miniX;
    miniViewParams.y = device.miniY;
    // 设置监听控制（整个悬浮按钮任意位置都可拖动）
    setBarListener();
  }

  public void show(ByteBuffer byteBuffer) {
    show(byteBuffer, null);
  }

  public void show(ByteBuffer byteBuffer, int[] sourceRect) {
    if (device == null || clientController == null) return;
    // 重置为展开两按钮样式、全不透明
    collapsed = false;
    collapsedSide = EDGE_NONE;
    miniView.getRoot().animate().cancel();
    miniView.getRoot().setAlpha(1f);
    miniView.miniExpanded.setVisibility(View.VISIBLE);
    miniView.miniCollapsed.setVisibility(View.GONE);
    applyInitialPosition(sourceRect);
    // 显示
    ViewTools.viewAnim(miniView.getRoot(), true, PublicTools.dp2px(-40f), 0, (isStart -> {
      if (isStart) {
        AppData.windowManager.addView(miniView.getRoot(), miniViewParams);
        SmallView.registerOverlay(miniView.getRoot());
        SmallView.setTopOverlay(miniView.getRoot());
      }
    }));
    // 本机屏幕常亮策略（悬浮按钮模式）
    top.saymzx.easycontrol.app.helper.ScreenOnManager.start(
      top.saymzx.easycontrol.app.helper.ScreenOnManager.MODE_MINI);
    // 超时检测
    if (device.miniTimeoutOnRunning && byteBuffer != null) {
      lastTouchTIme = System.currentTimeMillis();
      timeoutListenerThread = new Thread(() -> timeoutListener(new String(byteBuffer.array())));
      timeoutListenerThread.start();
    }
    scheduleIdle();
  }

  public void hide() {
    if (device == null || clientController == null) return;
    cancelIdle();
    try {
      AppData.windowManager.removeView(miniView.getRoot());
      if (timeoutListenerThread != null) timeoutListenerThread.interrupt();
    } catch (Exception ignored) {
    }
    SmallView.unregisterOverlay(miniView.getRoot());
    SmallView.clearTopOverlay(miniView.getRoot());
    top.saymzx.easycontrol.app.helper.ScreenOnManager.release();
  }

  // 计算悬浮按钮初始位置：
  // 来源窗口在屏幕边缘 -> 吸附到最近边缘；在屏幕中间 -> 小按钮停留在来源窗口中间位置。
  private void applyInitialPosition(int[] sourceRect) {
    int screenW = PublicTools.getScreenSize().widthPixels;
    int screenH = PublicTools.getScreenSize().heightPixels;
    int[] size = measureRoot();
    int miniW = size[0];
    int miniH = size[1];
    int maxX = Math.max(0, screenW - miniW);
    int maxY = Math.max(0, screenH - miniH);
    int x;
    int y;
    if (sourceRect != null && sourceRect.length >= 4 && sourceRect[2] > 0 && sourceRect[3] > 0) {
      int sx = sourceRect[0];
      int sy = sourceRect[1];
      int sw = sourceRect[2];
      int sh = sourceRect[3];
      int leftDist = sx;
      int rightDist = screenW - (sx + sw);
      int topDist = sy;
      int bottomDist = screenH - (sy + sh);
      int minDist = Math.min(Math.min(leftDist, rightDist), Math.min(topDist, bottomDist));
      int centerX = sx + sw / 2;
      int centerY = sy + sh / 2;
      if (minDist <= snapThreshold) {
        if (minDist == leftDist) {
          x = 0;
          y = centerY - miniH / 2;
        } else if (minDist == rightDist) {
          x = maxX;
          y = centerY - miniH / 2;
        } else if (minDist == topDist) {
          x = centerX - miniW / 2;
          y = 0;
        } else {
          x = centerX - miniW / 2;
          y = maxY;
        }
      } else {
        x = centerX - miniW / 2;
        y = centerY - miniH / 2;
      }
    } else {
      x = device.miniX;
      y = device.miniY;
    }
    miniViewParams.x = clamp(x, 0, maxX);
    miniViewParams.y = clamp(y, 0, maxY);
    device.miniX = miniViewParams.x;
    device.miniY = miniViewParams.y;
  }

  // 测量当前根布局尺寸（随展开/收起状态变化）
  private int[] measureRoot() {
    int spec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
    miniView.getRoot().measure(spec, spec);
    int w = miniView.getRoot().getMeasuredWidth();
    int h = miniView.getRoot().getMeasuredHeight();
    if (w <= 0) w = PublicTools.dp2px(collapsed ? 16f : 71f);
    if (h <= 0) h = PublicTools.dp2px(collapsed ? 44f : 116f);
    return new int[]{w, h};
  }

  private static int clamp(int value, int min, int max) {
    if (max < min) return min;
    return Math.max(min, Math.min(value, max));
  }

  // 拖拽结束：靠近屏幕边缘则吸附到边缘，否则停留在当前位置（包括屏幕中间）
  private void snapIfNearEdge() {
    int screenW = PublicTools.getScreenSize().widthPixels;
    int screenH = PublicTools.getScreenSize().heightPixels;
    int[] size = measureRoot();
    int miniW = size[0];
    int miniH = size[1];
    int maxX = Math.max(0, screenW - miniW);
    int maxY = Math.max(0, screenH - miniH);
    int x = clamp(miniViewParams.x, 0, maxX);
    int y = clamp(miniViewParams.y, 0, maxY);
    int leftDist = x;
    int rightDist = maxX - x;
    int topDist = y;
    int bottomDist = maxY - y;
    int minDist = Math.min(Math.min(leftDist, rightDist), Math.min(topDist, bottomDist));
    if (minDist <= snapThreshold) {
      if (minDist == leftDist) x = 0;
      else if (minDist == rightDist) x = maxX;
      else if (minDist == topDist) y = 0;
      else y = maxY;
    }
    miniViewParams.x = x;
    miniViewParams.y = y;
    device.miniX = x;
    device.miniY = y;
    AppData.windowManager.updateViewLayout(miniView.getRoot(), miniViewParams);
  }

  // 当前是否贴靠屏幕边缘
  private int currentEdgeSide() {
    int screenW = PublicTools.getScreenSize().widthPixels;
    int screenH = PublicTools.getScreenSize().heightPixels;
    int[] size = measureRoot();
    int maxX = Math.max(0, screenW - size[0]);
    int maxY = Math.max(0, screenH - size[1]);
    int x = miniViewParams.x;
    int y = miniViewParams.y;
    if (x <= 1) return EDGE_LEFT;
    if (x >= maxX - 1) return EDGE_RIGHT;
    if (y <= 1) return EDGE_TOP;
    if (y >= maxY - 1) return EDGE_BOTTOM;
    return EDGE_NONE;
  }

  // 3 秒无操作：边缘 -> 缩成极小按钮吸附边框；中间或贴边按钮 -> 半透明
  private void onIdleTimeout() {
    if (device == null || clientController == null || dragging) return;
    if (collapsed) {
      // 贴边吸附按钮 3 秒无操作同样淡出为半透明
      miniView.getRoot().animate().alpha(IDLE_ALPHA).setDuration(250).start();
      return;
    }
    int side = currentEdgeSide();
    if (side != EDGE_NONE) collapseToEdge(side);
    else miniView.getRoot().animate().alpha(IDLE_ALPHA).setDuration(250).start();
  }

  private void collapseToEdge(int side) {
    int screenW = PublicTools.getScreenSize().widthPixels;
    int screenH = PublicTools.getScreenSize().heightPixels;
    int[] exp = measureRoot();
    int centerX = miniViewParams.x + exp[0] / 2;
    int centerY = miniViewParams.y + exp[1] / 2;
    collapsed = true;
    collapsedSide = side;
    miniView.getRoot().animate().cancel();
    miniView.getRoot().setAlpha(1f);
    miniView.miniExpanded.setVisibility(View.GONE);
    // 贴边方向决定横竖：左右边为竖条+中间竖杠，上下边为横条+中间横杠
    boolean vertical = side == EDGE_LEFT || side == EDGE_RIGHT;
    int thick = PublicTools.dp2px(16f);
    int len = PublicTools.dp2px(44f);
    ViewGroup.LayoutParams tabLp = miniView.miniCollapsed.getLayoutParams();
    tabLp.width = vertical ? thick : len;
    tabLp.height = vertical ? len : thick;
    miniView.miniCollapsed.setLayoutParams(tabLp);
    ViewGroup.LayoutParams barLp = miniView.miniCollapsedHandle.getLayoutParams();
    barLp.width = vertical ? PublicTools.dp2px(3f) : PublicTools.dp2px(18f);
    barLp.height = vertical ? PublicTools.dp2px(18f) : PublicTools.dp2px(3f);
    miniView.miniCollapsedHandle.setLayoutParams(barLp);
    miniView.miniCollapsed.setVisibility(View.VISIBLE);
    int[] cs = measureRoot();
    int cw = cs[0];
    int ch = cs[1];
    int maxX = Math.max(0, screenW - cw);
    int maxY = Math.max(0, screenH - ch);
    int x;
    int y;
    switch (side) {
      case EDGE_LEFT:
        x = 0;
        y = clamp(centerY - ch / 2, 0, maxY);
        break;
      case EDGE_RIGHT:
        x = maxX;
        y = clamp(centerY - ch / 2, 0, maxY);
        break;
      case EDGE_TOP:
        x = clamp(centerX - cw / 2, 0, maxX);
        y = 0;
        break;
      case EDGE_BOTTOM:
        x = clamp(centerX - cw / 2, 0, maxX);
        y = maxY;
        break;
      default:
        x = clamp(centerX - cw / 2, 0, maxX);
        y = clamp(centerY - ch / 2, 0, maxY);
        break;
    }
    miniViewParams.x = x;
    miniViewParams.y = y;
    device.miniX = x;
    device.miniY = y;
    miniView.getRoot().requestLayout();
    AppData.windowManager.updateViewLayout(miniView.getRoot(), miniViewParams);
    // 贴边小按钮出现后同样 3 秒无操作变半透明
    scheduleIdle();
  }

  // 点击极小按钮/半透明按钮后还原为两按钮组合、全不透明
  private void expandFromCollapsed() {
    if (!collapsed) return;
    int screenW = PublicTools.getScreenSize().widthPixels;
    int screenH = PublicTools.getScreenSize().heightPixels;
    int[] cs = measureRoot();
    int centerX = miniViewParams.x + cs[0] / 2;
    int centerY = miniViewParams.y + cs[1] / 2;
    int side = collapsedSide;
    collapsed = false;
    collapsedSide = EDGE_NONE;
    miniView.miniCollapsed.setVisibility(View.GONE);
    miniView.miniExpanded.setVisibility(View.VISIBLE);
    int[] es = measureRoot();
    int ew = es[0];
    int eh = es[1];
    int maxX = Math.max(0, screenW - ew);
    int maxY = Math.max(0, screenH - eh);
    int x;
    int y;
    switch (side) {
      case EDGE_LEFT:
        x = 0;
        y = clamp(centerY - eh / 2, 0, maxY);
        break;
      case EDGE_RIGHT:
        x = maxX;
        y = clamp(centerY - eh / 2, 0, maxY);
        break;
      case EDGE_TOP:
        x = clamp(centerX - ew / 2, 0, maxX);
        y = 0;
        break;
      case EDGE_BOTTOM:
        x = clamp(centerX - ew / 2, 0, maxX);
        y = maxY;
        break;
      default:
        x = clamp(centerX - ew / 2, 0, maxX);
        y = clamp(centerY - eh / 2, 0, maxY);
        break;
    }
    miniViewParams.x = x;
    miniViewParams.y = y;
    device.miniX = x;
    device.miniY = y;
    miniView.getRoot().requestLayout();
    AppData.windowManager.updateViewLayout(miniView.getRoot(), miniViewParams);
  }

  private void restoreOpacity() {
    miniView.getRoot().animate().cancel();
    miniView.getRoot().setAlpha(1f);
  }

  private void scheduleIdle() {
    cancelIdle();
    AppData.uiHandler.postDelayed(idleRunnable, IDLE_DELAY_MS);
  }

  private void cancelIdle() {
    AppData.uiHandler.removeCallbacks(idleRunnable);
  }

  // 超时监听（挂起后自动恢复）
  private void timeoutListener(String timeoutAction) {
    try {
      long now;
      while (!Thread.interrupted()) {
        Thread.sleep(2);
        now = System.currentTimeMillis();
        if (now - lastTouchTIme > 5000) {
          clientController.handleAction(timeoutAction, null, 0);
          return;
        }
      }
    } catch (Exception ignored) {
    }
  }

  // 设置监听控制：按住整个悬浮按钮任意位置都可拖动，松手区分点击与拖动
  @SuppressLint("ClickableViewAccessibility")
  private void setBarListener() {
    View.OnTouchListener listener = (v, event) -> {
      int action = event.getActionMasked();
      if (action == MotionEvent.ACTION_DOWN) {
        cancelIdle();
        restoreOpacity();
        top.saymzx.easycontrol.app.helper.ScreenOnManager.touch();
        lastTouchTIme = System.currentTimeMillis();
        // 处于贴边极小按钮状态时，按下即还原为两按钮组合
        if (collapsed) expandFromCollapsed();
        downRawX = event.getRawX();
        downRawY = event.getRawY();
        startX = miniViewParams.x;
        startY = miniViewParams.y;
        dragging = false;
      } else if (action == MotionEvent.ACTION_OUTSIDE) {
        lastTouchTIme = System.currentTimeMillis();
      }
      switch (action) {
        case MotionEvent.ACTION_DOWN:
          return true;
        case MotionEvent.ACTION_MOVE: {
          float dx = event.getRawX() - downRawX;
          float dy = event.getRawY() - downRawY;
          if (!dragging && dx * dx + dy * dy > touchSlop * touchSlop) dragging = true;
          if (dragging) {
            int screenW = PublicTools.getScreenSize().widthPixels;
            int screenH = PublicTools.getScreenSize().heightPixels;
            int[] size = measureRoot();
            int maxX = Math.max(0, screenW - size[0]);
            int maxY = Math.max(0, screenH - size[1]);
            miniViewParams.x = clamp(startX + Math.round(dx), 0, maxX);
            miniViewParams.y = clamp(startY + Math.round(dy), 0, maxY);
            device.miniX = miniViewParams.x;
            device.miniY = miniViewParams.y;
            AppData.windowManager.updateViewLayout(miniView.getRoot(), miniViewParams);
          }
          return true;
        }
        case MotionEvent.ACTION_UP:
          if (dragging) {
            snapIfNearEdge();
          } else if (v == miniView.buttonSmall) {
            clientController.handleAction("changeToSmall", null, 0);
          } else if (v == miniView.buttonFull) {
            clientController.handleAction("changeToFull", null, 0);
          }
          dragging = false;
          // 置顶延迟到手势结束后：ACTION_DOWN 时重建窗口会破坏 InputDispatcher 的 touch target，
          // 导致本次触摸透传到下层投屏窗口。
          miniView.getRoot().post(() -> SmallView.bringOverlayToFront(miniView.getRoot(), miniViewParams));
          scheduleIdle();
          return true;
        case MotionEvent.ACTION_CANCEL:
          if (dragging) snapIfNearEdge();
          dragging = false;
          miniView.getRoot().post(() -> SmallView.bringOverlayToFront(miniView.getRoot(), miniViewParams));
          scheduleIdle();
          return true;
      }
      return true;
    };
    // 根布局（边缘/空白区域）、两个图标按钮、贴边小按钮都绑定同一套拖动/点击逻辑
    miniView.getRoot().setOnTouchListener(listener);
    miniView.buttonSmall.setOnTouchListener(listener);
    miniView.buttonFull.setOnTouchListener(listener);
    miniView.miniCollapsed.setOnTouchListener(listener);
  }

}
