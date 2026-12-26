package top.saymzx.easycontrol.app.client.view;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Toast;

import java.nio.ByteBuffer;
import java.util.Objects;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.ClientController;
import top.saymzx.easycontrol.app.client.tools.ControlPacket;
import top.saymzx.easycontrol.app.databinding.ActivityFullBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;

public class FullActivity extends Activity implements SensorEventListener {
  private boolean isClose = false;
  private Device device;
  private ClientController clientController;
  private ActivityFullBinding activityFullBinding;
  private boolean autoRotate;
  // 拖拽自适应：全屏分辨率=本机真实分辨率，记录上次已发送的尺寸避免重复 resize
  private int lastFullResizeW = 0;
  private int lastFullResizeH = 0;
  private boolean light = true;
  private PerfHud perfHud;

  // 悬浮控制按钮：中间时半透明可拖动、单击展开控制条；靠近屏幕边缘时吸附边缘并缩成小按钮
  private boolean navBarShown = true;
  private boolean moreMoved = false;
  private float moreDownX, moreDownY;         // 按下时的屏幕坐标（rawX/rawY）
  private int moreBaseLeft, moreBaseTop;       // 按下时按钮的 margin
  private int touchSlop;
  private static final int EDGE_NONE = 0;
  private static final int EDGE_LEFT = 1;
  private static final int EDGE_RIGHT = 2;
  private static final int EDGE_TOP = 3;
  private static final int EDGE_BOTTOM = 4;
  private static final float MORE_BTN_SIZE_DP = 44f;
  private static final float MORE_EDGE_THICK_DP = 16f;
  private static final float MORE_EDGE_LENGTH_DP = 44f;
  private static final float MORE_EDGE_SNAP_DP = 16f;
  private static final float MORE_EDGE_GAP_DP = 8f;
  private boolean moreCollapsed = false;
  private int moreCollapsedSide = EDGE_NONE;

  // 悬浮按钮空闲处理：在中间时淡化，靠近边缘时缩小吸附到边缘
  private static final long MORE_FADE_DELAY = 3000L;
  private static final float MORE_FADE_ALPHA = 0.3f;
  private final Runnable fadeMoreRunnable = this::onMoreIdle;

  private static int clampInt(int value, int min, int max) {
    if (max < min) return min;
    return Math.max(min, Math.min(value, max));
  }

  private int[] getFullScreenSize() {
    android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
    getWindowManager().getDefaultDisplay().getMetrics(dm);
    return new int[]{dm.widthPixels, dm.heightPixels};
  }

  // 当前普通悬浮按钮距屏幕边缘是否在吸附阈值内，返回最近边缘
  private int nearestEdgeSide() {
    android.view.ViewGroup.MarginLayoutParams lp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMore.getLayoutParams();
    int[] screen = getFullScreenSize();
    int size = PublicTools.dp2px(MORE_BTN_SIZE_DP);
    int left = lp.leftMargin;
    int top = lp.topMargin;
    int right = screen[0] - (left + size);
    int bottom = screen[1] - (top + size);
    int min = Math.min(Math.min(left, right), Math.min(top, bottom));
    if (min > PublicTools.dp2px(MORE_EDGE_SNAP_DP)) return EDGE_NONE;
    if (min == left) return EDGE_LEFT;
    if (min == right) return EDGE_RIGHT;
    if (min == top) return EDGE_TOP;
    return EDGE_BOTTOM;
  }

  // 悬浮按钮空闲：中间圆形按钮 → 淡化；靠近边缘 → 吸附缩成小按钮；贴边小按钮空闲 → 同样淡化
  private void onMoreIdle() {
    if (activityFullBinding.barView.getVisibility() == View.VISIBLE) return;
    if (moreCollapsed) {
      activityFullBinding.buttonMoreEdge.animate().alpha(MORE_FADE_ALPHA).setDuration(400).start();
      return;
    }
    int side = nearestEdgeSide();
    if (side != EDGE_NONE) {
      collapseMoreToEdge(side);
    } else {
      activityFullBinding.buttonMore.animate().alpha(MORE_FADE_ALPHA).setDuration(400).start();
    }
  }

  // 恢复当前形态悬浮按钮不透明并重新计时；菜单展开时不淡化
  private void wakeMore() {
    AppData.uiHandler.removeCallbacks(fadeMoreRunnable);
    View target = moreCollapsed ? activityFullBinding.buttonMoreEdge : activityFullBinding.buttonMore;
    target.animate().alpha(1f).setDuration(120).start();
    if (activityFullBinding.barView.getVisibility() != View.VISIBLE)
      AppData.uiHandler.postDelayed(fadeMoreRunnable, MORE_FADE_DELAY);
  }

  // 根据导航条显隐与贴边缩小状态刷新悬浮按钮形态
  private void refreshFloatingMoreVisibility() {
    if (navBarShown) {
      activityFullBinding.buttonMoreFixed.setVisibility(View.VISIBLE);
      activityFullBinding.buttonMore.setVisibility(View.GONE);
      activityFullBinding.buttonMoreEdge.setVisibility(View.GONE);
    } else {
      activityFullBinding.buttonMoreFixed.setVisibility(View.GONE);
      activityFullBinding.buttonMore.setVisibility(moreCollapsed ? View.GONE : View.VISIBLE);
      activityFullBinding.buttonMoreEdge.setVisibility(moreCollapsed ? View.VISIBLE : View.GONE);
    }
  }

  // 吸附到边缘并缩小为贴边小按钮
  private void collapseMoreToEdge(int side) {
    if (activityFullBinding.barView.getVisibility() == View.VISIBLE)
      activityFullBinding.barView.setVisibility(View.GONE);
    android.view.ViewGroup.MarginLayoutParams lp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMore.getLayoutParams();
    int[] screen = getFullScreenSize();
    int btn = PublicTools.dp2px(MORE_BTN_SIZE_DP);
    int gap = PublicTools.dp2px(MORE_EDGE_GAP_DP);
    int thick = PublicTools.dp2px(MORE_EDGE_THICK_DP);
    int len = PublicTools.dp2px(MORE_EDGE_LENGTH_DP);
    int centerX = lp.leftMargin + btn / 2;
    int centerY = lp.topMargin + btn / 2;
    int maxLeft = Math.max(gap, screen[0] - btn - gap);
    int maxTop = Math.max(gap, screen[1] - btn - gap);
    int snappedLeft = lp.leftMargin;
    int snappedTop = lp.topMargin;
    switch (side) {
      case EDGE_LEFT:
        snappedLeft = gap;
        snappedTop = clampInt(centerY - btn / 2, gap, maxTop);
        break;
      case EDGE_RIGHT:
        snappedLeft = maxLeft;
        snappedTop = clampInt(centerY - btn / 2, gap, maxTop);
        break;
      case EDGE_TOP:
        snappedTop = gap;
        snappedLeft = clampInt(centerX - btn / 2, gap, maxLeft);
        break;
      case EDGE_BOTTOM:
        snappedTop = maxTop;
        snappedLeft = clampInt(centerX - btn / 2, gap, maxLeft);
        break;
    }
    // 记录贴边后的普通按钮位置，展开时回到这里
    lp.leftMargin = snappedLeft;
    lp.topMargin = snappedTop;
    activityFullBinding.buttonMore.setLayoutParams(lp);
    saveMorePos();
    // 小按钮位置：吸附在屏幕边缘，沿边中心与普通按钮中心一致
    boolean horizontal = side == EDGE_TOP || side == EDGE_BOTTOM;
    android.view.ViewGroup.MarginLayoutParams edgeLp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMoreEdge.getLayoutParams();
    edgeLp.width = horizontal ? len : thick;
    edgeLp.height = horizontal ? thick : len;
    if (side == EDGE_LEFT) {
      edgeLp.leftMargin = 0;
      edgeLp.topMargin = clampInt(snappedTop + btn / 2 - len / 2, 0, Math.max(0, screen[1] - len));
    } else if (side == EDGE_RIGHT) {
      edgeLp.leftMargin = Math.max(0, screen[0] - thick);
      edgeLp.topMargin = clampInt(snappedTop + btn / 2 - len / 2, 0, Math.max(0, screen[1] - len));
    } else if (side == EDGE_TOP) {
      edgeLp.leftMargin = clampInt(snappedLeft + btn / 2 - len / 2, 0, Math.max(0, screen[0] - len));
      edgeLp.topMargin = 0;
    } else {
      edgeLp.leftMargin = clampInt(snappedLeft + btn / 2 - len / 2, 0, Math.max(0, screen[0] - len));
      edgeLp.topMargin = Math.max(0, screen[1] - thick);
    }
    activityFullBinding.buttonMoreEdge.setLayoutParams(edgeLp);
    // 小按钮内的指示条方向随贴边方向切换
    android.view.ViewGroup.LayoutParams handleLp = activityFullBinding.buttonMoreEdgeHandle.getLayoutParams();
    handleLp.width = horizontal ? PublicTools.dp2px(18f) : PublicTools.dp2px(3f);
    handleLp.height = horizontal ? PublicTools.dp2px(3f) : PublicTools.dp2px(18f);
    activityFullBinding.buttonMoreEdgeHandle.setLayoutParams(handleLp);
    moreCollapsed = true;
    moreCollapsedSide = side;
    AppData.uiHandler.removeCallbacks(fadeMoreRunnable);
    activityFullBinding.buttonMoreEdge.animate().cancel();
    activityFullBinding.buttonMoreEdge.setAlpha(1f);
    refreshFloatingMoreVisibility();
    // 贴边小按钮出现后同样 3 秒无操作变半透明
    wakeMore();
  }

  // 点击贴边小按钮：恢复普通悬浮按钮，并按需直接展开控制条
  private void expandMoreFromEdge(boolean openMenu) {
    if (!moreCollapsed) return;
    android.view.ViewGroup.MarginLayoutParams lp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMore.getLayoutParams();
    int[] screen = getFullScreenSize();
    int btn = PublicTools.dp2px(MORE_BTN_SIZE_DP);
    int gap = PublicTools.dp2px(MORE_EDGE_GAP_DP);
    lp.leftMargin = clampInt(lp.leftMargin, gap, Math.max(gap, screen[0] - btn - gap));
    lp.topMargin = clampInt(lp.topMargin, gap, Math.max(gap, screen[1] - btn - gap));
    activityFullBinding.buttonMore.setLayoutParams(lp);
    moreCollapsed = false;
    moreCollapsedSide = EDGE_NONE;
    activityFullBinding.buttonMore.setAlpha(1f);
    refreshFloatingMoreVisibility();
    AppData.uiHandler.removeCallbacks(fadeMoreRunnable);
    if (openMenu) {
      activityFullBinding.buttonMore.post(() -> {
        if (!moreCollapsed && activityFullBinding.barView.getVisibility() != View.VISIBLE)
          showMenuBeside(activityFullBinding.buttonMore);
      });
    } else {
      wakeMore();
    }
  }

  // 菜单 toggle：同一个按钮再次点击即隐藏；菜单出现在触发按钮旁边
  private void toggleMenu(View anchor) {
    if (activityFullBinding.barView.getVisibility() == View.VISIBLE) {
      hideMenu();
    } else {
      showMenuBeside(anchor);
    }
  }

  // 把菜单定位到 anchor 旁边（水平居中对齐、优先放下方，放不下放上方），并展开
  private void showMenuBeside(View anchor) {
    android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
    getWindowManager().getDefaultDisplay().getMetrics(dm);
    // 先设为可见才能测量尺寸；初始透明避免定位前闪现
    activityFullBinding.barView.setAlpha(0f);
    activityFullBinding.barView.setVisibility(View.VISIBLE);
    activityFullBinding.barView.post(() -> {
      int mw = activityFullBinding.barView.getWidth();
      int mh = activityFullBinding.barView.getHeight();
      int ax = (int) anchor.getX() + anchor.getWidth() / 2; // anchor 中心 x
      int ay = (int) anchor.getY();                          // anchor 顶部 y
      int ab = ay + anchor.getHeight();                      // anchor 底部 y
      int gap = PublicTools.dp2px(8f);
      android.view.ViewGroup.MarginLayoutParams lp =
        (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.barView.getLayoutParams();
      // 水平：与按钮居中对齐，clamp 到屏幕内
      lp.leftMargin = Math.max(gap, Math.min(ax - mw / 2, dm.widthPixels - mw - gap));
      // 垂直：下方放得下放下方，否则放上方
      if (ab + gap + mh <= dm.heightPixels) lp.topMargin = ab + gap;
      else lp.topMargin = Math.max(gap, ay - gap - mh);
      activityFullBinding.barView.setLayoutParams(lp);
      activityFullBinding.barView.animate().alpha(1f).setDuration(120).start();
      // 菜单展开：保持悬浮按钮不透明、停掉淡化计时
      AppData.uiHandler.removeCallbacks(fadeMoreRunnable);
      activityFullBinding.buttonMore.animate().alpha(1f).setDuration(120).start();
    });
  }

  // 收起菜单：恢复淡化计时
  private void hideMenu() {
    if (activityFullBinding.barView.getVisibility() != View.VISIBLE) return;
    activityFullBinding.barView.setVisibility(View.GONE);
    wakeMore();
  }

  // 悬浮按钮位置记忆：横竖屏分别保存/恢复，下次进入全屏回到上次位置
  private String morePosKey() {
    boolean land = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    return land ? "l" : "p";
  }

  private void restoreMorePos() {
    android.content.SharedPreferences sp = getSharedPreferences("easycontrol_float_btn", MODE_PRIVATE);
    String k = morePosKey();
    int defX = PublicTools.dp2px(8f), defY = PublicTools.dp2px(8f);
    int x = sp.getInt("x_" + k, defX);
    int y = sp.getInt("y_" + k, defY);
    int[] screen = getFullScreenSize();
    int btn = PublicTools.dp2px(MORE_BTN_SIZE_DP);
    x = clampInt(x, 0, Math.max(0, screen[0] - btn));
    y = clampInt(y, 0, Math.max(0, screen[1] - btn));
    android.view.ViewGroup.MarginLayoutParams lp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMore.getLayoutParams();
    lp.leftMargin = x;
    lp.topMargin = y;
    activityFullBinding.buttonMore.setLayoutParams(lp);
    // 上次位置靠近边缘时直接显示为贴边小按钮，在中间保持普通悬浮按钮
    int side = nearestEdgeSide();
    if (side != EDGE_NONE) collapseMoreToEdge(side);
    else refreshFloatingMoreVisibility();
  }

  private void saveMorePos() {
    android.view.ViewGroup.MarginLayoutParams lp =
      (android.view.ViewGroup.MarginLayoutParams) activityFullBinding.buttonMore.getLayoutParams();
    getSharedPreferences("easycontrol_float_btn", MODE_PRIVATE).edit()
      .putInt("x_" + morePosKey(), lp.leftMargin)
      .putInt("y_" + morePosKey(), lp.topMargin)
      .apply();
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setStatusAndNavBar(this);
    ViewTools.setFullScreen(this);
    activityFullBinding = ActivityFullBinding.inflate(this.getLayoutInflater());
    setContentView(activityFullBinding.getRoot());
    String uuid = getIntent().getStringExtra("uuid");
    device = Client.getDevice(uuid);
    clientController = Client.getClientController(uuid);
    if (device == null || clientController == null) return;
    clientController.setFullView(this);
    touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
    activityFullBinding.barView.setVisibility(View.GONE);
    setNavBarHide(clientController.isNavBarShown());
    autoRotate = AppData.setting.getAutoRotate();
    activityFullBinding.buttonAutoRotate.setImageResource(autoRotate ? R.drawable.un_auto : R.drawable.auto);
    if (!Objects.equals(device.startApp, "")) {
      activityFullBinding.buttonHome.setVisibility(View.GONE);
      activityFullBinding.buttonSwitch.setVisibility(View.GONE);
    }
    // "切换应用到单应用投屏"按钮：镜像/空扩展屏显示，单应用投屏隐藏
    activityFullBinding.buttonApp.setVisibility(
      device.castMode != top.saymzx.easycontrol.app.entity.CastMode.APP ? View.VISIBLE : View.GONE);
    // 按键监听
    setButtonListener();
    restoreMorePos(); // 恢复悬浮按钮上次位置
    setKeyEvent();
    // 更新textureView
    activityFullBinding.textureViewLayout.addView(clientController.getTextureView(), 0);
    activityFullBinding.textureViewLayout.post(this::updateMaxSize);
    // 性能信息 HUD：覆盖在投屏画面顶部，可拖动，样式/开关由全局设置控制
    perfHud = new PerfHud(this);
    perfHud.attach((android.view.ViewGroup) activityFullBinding.getRoot(), false, null);
    clientController.registerPerfHud(perfHud);
    // 页面自动旋转
    AppData.sensorManager.registerListener(this, AppData.sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER), SensorManager.SENSOR_DELAY_NORMAL);
    // 悬浮按钮空闲自动淡化计时
    wakeMore();
    // 本机屏幕常亮策略（全屏模式）
    top.saymzx.easycontrol.app.helper.ScreenOnManager.start(
      top.saymzx.easycontrol.app.helper.ScreenOnManager.MODE_FULL);
  }

  @Override
  public boolean dispatchTouchEvent(android.view.MotionEvent event) {
    if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN)
      top.saymzx.easycontrol.app.helper.ScreenOnManager.touch();
    return super.dispatchTouchEvent(event);
  }

  @Override
  protected void onPause() {
    top.saymzx.easycontrol.app.helper.ScreenOnManager.release();
    AppData.uiHandler.removeCallbacks(fadeMoreRunnable);
    AppData.sensorManager.unregisterListener(this);
    if (isChangingConfigurations()) activityFullBinding.textureViewLayout.removeView(clientController.getTextureView());
    else if (!isClose) clientController.handleAction(device.fullToMiniOnRunning ? "changeToMini" : "changeToSmall", ByteBuffer.wrap("changeToFull".getBytes()), 0);
    super.onPause();
  }

  @Override
  public void onMultiWindowModeChanged(boolean isInMultiWindowMode, Configuration newConfig) {
    activityFullBinding.textureViewLayout.post(this::updateMaxSize);
    super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig);
  }

  @Override
  public void onBackPressed() {
  }

  private void updateMaxSize() {
    int width = activityFullBinding.textureViewLayout.getMeasuredWidth();
    int height = activityFullBinding.textureViewLayout.getMeasuredHeight();
    ByteBuffer byteBuffer = ByteBuffer.allocate(8);
    byteBuffer.putInt(width);
    byteBuffer.putInt(height);
    byteBuffer.flip();
    clientController.handleAction("updateMaxSize", byteBuffer, 0);
    // 自定义分辨率/PPI 只对扩展屏/单应用生效，镜像投屏忽略该配置，因此镜像仍可自适应分辨率
    boolean customResolutionApplies = device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR
      && device.customResolutionOnConnect;
    if (!customResolutionApplies && device.changeResolutionOnRunning) clientController.handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent((float) width / height), 0);
    // 拖拽自适应：全屏时虚拟屏分辨率保持与控制端全屏（本机真实分辨率）一致
    if (device.dragResize && device.castMode != top.saymzx.easycontrol.app.entity.CastMode.MIRROR) {
      android.util.DisplayMetrics metrics = top.saymzx.easycontrol.app.helper.PublicTools.getScreenSize();
      int rw = metrics.widthPixels, rh = metrics.heightPixels;
      if (rw != lastFullResizeW || rh != lastFullResizeH) {
        lastFullResizeW = rw;
        lastFullResizeH = rh;
        clientController.handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent(rw, rh), 0);
      }
    }
  }

  public void hide() {
    if (device == null || clientController == null) return;
    try {
      isClose = true;
      if (perfHud != null) {
        clientController.unregisterPerfHud(perfHud);
        perfHud.detach();
        perfHud = null;
      }
      activityFullBinding.textureViewLayout.removeView(clientController.getTextureView());
      finish();
    } catch (Exception ignored) {
    }
  }

  // 设置按钮监听
  private void setButtonListener() {
    activityFullBinding.buttonBack.setOnClickListener(v -> clientController.handleAction("buttonBack", null, 0));
    activityFullBinding.buttonHome.setOnClickListener(v -> clientController.handleAction("buttonHome", null, 0));
    activityFullBinding.buttonSwitch.setOnClickListener(v -> clientController.handleAction("buttonSwitch", null, 0));
    activityFullBinding.buttonApp.setOnClickListener(v -> {
      clientController.handleAction("changeToApp", null, 0);
      hideMenu();
    });
    activityFullBinding.buttonMini.setOnClickListener(v -> clientController.handleAction("changeToMini", null, 0));
    activityFullBinding.buttonSmall.setOnClickListener(v -> clientController.handleAction("changeToSmall", null, 0));
    activityFullBinding.buttonClose.setOnClickListener(v -> Client.sendAction(device.uuid, "close", null, 0));
    activityFullBinding.buttonRotate.setOnClickListener(v -> {
      clientController.handleAction("buttonRotate", null, 0);
      hideMenu();
    });
    activityFullBinding.buttonNavBar.setOnClickListener(v -> {
      setNavBarHide(activityFullBinding.navBar.getVisibility() == View.GONE);
      hideMenu();
    });
    activityFullBinding.buttonPower.setOnClickListener(v -> {
      clientController.handleAction("buttonPower", null, 0);
      hideMenu();
    });
    activityFullBinding.buttonLight.setOnClickListener(v -> {
      light = !light;
      activityFullBinding.buttonLight.setImageResource(light ? R.drawable.lightbulb_off : R.drawable.lightbulb);
      clientController.handleAction(light ? "buttonLight" : "buttonLightOff", null, 0);
      hideMenu();
    });
    // 悬浮控制按钮（替代原固定角落的三点按钮）：
    // 中间状态：单击 → 展开控制条；按住拖动 → 移动按钮位置；靠近边缘松手 → 吸附并缩成贴边小按钮
    activityFullBinding.buttonMore.setOnTouchListener((v, event) -> {
      android.view.ViewGroup.MarginLayoutParams lp =
        (android.view.ViewGroup.MarginLayoutParams) v.getLayoutParams();
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          wakeMore(); // 触摸即恢复不透明并重置计时
          moreMoved = false;
          moreDownX = event.getRawX();
          moreDownY = event.getRawY();
          moreBaseLeft = lp.leftMargin;
          moreBaseTop = lp.topMargin;
          return true;
        case MotionEvent.ACTION_MOVE:
          wakeMore(); // 拖动期间持续保持不透明
          if (Math.abs(event.getRawX() - moreDownX) > touchSlop
              || Math.abs(event.getRawY() - moreDownY) > touchSlop) moreMoved = true;
          if (moreMoved) {
            // 用 raw 坐标增量直接改 margin，实现跟随手指拖动
            int[] screen = getFullScreenSize();
            int btn = PublicTools.dp2px(MORE_BTN_SIZE_DP);
            lp.leftMargin = clampInt((int) (moreBaseLeft + event.getRawX() - moreDownX), 0, Math.max(0, screen[0] - btn));
            lp.topMargin = clampInt((int) (moreBaseTop + event.getRawY() - moreDownY), 0, Math.max(0, screen[1] - btn));
            v.setLayoutParams(lp);
          }
          return true;
        case MotionEvent.ACTION_UP:
          wakeMore();
          if (moreMoved) {
            int side = nearestEdgeSide();
            if (side != EDGE_NONE) collapseMoreToEdge(side); // 靠近边缘：吸附并缩成小按钮
            else {
              saveMorePos();                               // 中间：记忆位置并按原逻辑淡化
              wakeMore();
            }
            moreMoved = false;
          } else {
            toggleMenu(v);                                 // 单击（未拖动）→ toggle 菜单（出现在按钮旁）
          }
          return true;
        case MotionEvent.ACTION_CANCEL:
          if (moreMoved) {
            int side = nearestEdgeSide();
            if (side != EDGE_NONE) collapseMoreToEdge(side);
            else saveMorePos();
            moreMoved = false;
          }
          wakeMore();
          return true;
      }
      return true;
    });
    // 贴边小按钮：点击仅还原为圆形悬浮按钮（不直接弹菜单）；再次点击圆形按钮才展开控制条
    activityFullBinding.buttonMoreEdge.setOnClickListener(v -> expandMoreFromEdge(false));
    // 导航条显示时的固定三点按钮：toggle 菜单（出现在按钮旁）
    activityFullBinding.buttonMoreFixed.setOnClickListener(v -> toggleMenu(v));
    activityFullBinding.buttonAutoRotate.setOnClickListener(v -> {
      autoRotate = !autoRotate;
      AppData.setting.setAutoRotate(autoRotate);
      activityFullBinding.buttonAutoRotate.setImageResource(autoRotate ? R.drawable.un_auto : R.drawable.auto);
    });
    // 菜单第三行：返回 / 主页 / 最近任务 / 快速切换应用
    activityFullBinding.buttonMenuBack.setOnClickListener(v -> {
      clientController.handleAction("buttonBack", null, 0);
      hideMenu();
    });
    activityFullBinding.buttonMenuHome.setOnClickListener(v -> {
      clientController.handleAction("buttonHome", null, 0);
      hideMenu();
    });
    activityFullBinding.buttonMenuSwitch.setOnClickListener(v -> {
      clientController.handleAction("buttonSwitch", null, 0);
      hideMenu();
    });
    activityFullBinding.buttonMenuApp.setOnClickListener(v -> {
      showSwitchAppDialog();
      hideMenu();
    });
    // 切应用入口仅单应用投屏时显示
    activityFullBinding.buttonMenuApp.setVisibility(
      Client.getCastMode(device.uuid) == top.saymzx.easycontrol.app.entity.CastMode.APP ? View.VISIBLE : View.GONE);
  }

  // 快速切换应用：收藏 + 最近运行（本地即时数据），选中后无缝切换（数据流不断）
  private void showSwitchAppDialog() {
    java.util.LinkedHashMap<String, String> apps = new java.util.LinkedHashMap<>();
    // 收藏/最近数据按真实设备 uuid 存储；device.uuid 是多实例随机 uuid，须用 originUuid
    String originUuid = device.getOriginUuid();
    for (String pkg : top.saymzx.easycontrol.app.helper.AppStore.getFavorites(originUuid))
      apps.put(pkg, pkg);
    for (top.saymzx.easycontrol.app.helper.AppStore.RecentApp r :
      top.saymzx.easycontrol.app.helper.AppStore.getRecents(originUuid))
      apps.put(r.pkg, r.name == null || r.name.isEmpty() ? r.pkg : r.name);
    if (apps.isEmpty()) {
      Toast.makeText(this, R.string.no_quick_app, Toast.LENGTH_SHORT).show();
      return;
    }
    String[] names = apps.values().toArray(new String[0]);
    String[] pkgs = apps.keySet().toArray(new String[0]);
    new android.app.AlertDialog.Builder(this)
      .setTitle(R.string.switch_app_title)
      .setItems(names, (d, which) -> {
        Client.switchApp(device.uuid, pkgs[which]); // 切换当前实例，用实例 uuid
        top.saymzx.easycontrol.app.helper.AppStore.addRecent(originUuid, pkgs[which], names[which]);
      })
      .setNegativeButton(android.R.string.cancel, null)
      .show();
  }

  // 导航栏显隐：悬浮按钮与导航条互斥——导航条显示时隐藏悬浮按钮，隐藏导航条时才出现
  private void setNavBarHide(boolean isShow) {
    navBarShown = isShow;
    clientController.setNavBarShown(isShow);
    activityFullBinding.navBar.setVisibility(isShow ? View.VISIBLE : View.GONE);
    activityFullBinding.buttonNavBar.setImageResource(isShow ? R.drawable.not_equal : R.drawable.equals);
    activityFullBinding.textureViewLayout.post(this::updateMaxSize);
    // 悬浮按钮与导航条互斥：导航条显示时用固定三点按钮展开控制条，隐藏后才用悬浮按钮
    AppData.uiHandler.removeCallbacks(fadeMoreRunnable);
    refreshFloatingMoreVisibility();
    if (!isShow) {
      // 恢复当前悬浮按钮（圆形或贴边小按钮）不透明并重新开始 3 秒闲置计时
      wakeMore();
      // 首次隐藏导航条时提示一次用法
      android.content.SharedPreferences tips = getSharedPreferences("easycontrol_tips", MODE_PRIVATE);
      if (!tips.getBoolean("floating_more", false)) {
        Toast.makeText(this, "单击悬浮按钮展开控制条，按住可拖动位置", Toast.LENGTH_LONG).show();
        tips.edit().putBoolean("floating_more", true).apply();
      }
    }
  }

  private int lastOrientation = -1;

  @Override
  public void onSensorChanged(SensorEvent sensorEvent) {
    if (!autoRotate || Sensor.TYPE_ACCELEROMETER != sensorEvent.sensor.getType()) return;
    float[] values = sensorEvent.values;
    float x = values[0];
    float y = values[1];
    int newOrientation = lastOrientation;

    if (x > -3 && x < 3 && y >= 4.5) newOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
    else if (y > -3 && y < 3 && x >= 4.5) newOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
    else if (y > -3 && y < 3 && x <= -4.5) newOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
    else if (x > -3 && x < 3 && y <= -4.5) newOrientation = ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT;

    if (lastOrientation != newOrientation) {
      lastOrientation = newOrientation;
      setRequestedOrientation(newOrientation);
    }
  }

  @Override
  public void onAccuracyChanged(Sensor sensor, int i) {

  }

  // 设置键盘监听
  private void setKeyEvent() {
    activityFullBinding.editText.requestFocus();
    activityFullBinding.editText.setInputType(InputType.TYPE_NULL);
    activityFullBinding.editText.setOnKeyListener((v, keyCode, event) -> {
      if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
        clientController.handleAction("writeByteBuffer", ControlPacket.createKeyEvent(event.getKeyCode(), event.getMetaState()), 0);
        return true;
      }
      return false;
    });
  }
}