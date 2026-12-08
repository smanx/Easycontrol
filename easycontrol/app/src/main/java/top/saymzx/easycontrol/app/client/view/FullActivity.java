package top.saymzx.easycontrol.app.client.view;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
  // 旋转屏幕会重建 Activity，用 savedInstanceState 保存运行时导航条显示状态，
  // 避免被 device.showNavBarOnConnect 的持久配置重置
  private static final String KEY_NAV_BAR_SHOWN = "nav_bar_shown";

  private boolean isClose = false;
  private Device device;
  private ClientController clientController;
  private ActivityFullBinding activityFullBinding;
  private boolean autoRotate;
  private boolean light = true;
  private android.widget.TextView perfTextView;

  // 左上角三点按钮：导航条隐藏时才启用——短按透传点击给被控端、长按展开控制条。
  // 导航条显示时保持原行为（点击展开控制条），因为此时 navBar 自带返回键。
  private final Handler moreHandler = new Handler(Looper.getMainLooper());
  private boolean navBarShown = true;
  private boolean morePressed = false;
  private boolean moreLongPressed = false;
  private boolean moreMoved = false;
  private float moreDownX, moreDownY;
  private int touchSlop;
  private final Runnable moreLongPress = () -> {
    if (morePressed) {
      moreLongPressed = true;
      changeBarView();
    }
  };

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
    // 初始化：旋转重建时优先恢复运行时导航条状态，否则用连接配置的默认值
    activityFullBinding.barView.setVisibility(View.GONE);
    boolean initNavBarShown = device.showNavBarOnConnect;
    if (savedInstanceState != null && savedInstanceState.containsKey(KEY_NAV_BAR_SHOWN))
      initNavBarShown = savedInstanceState.getBoolean(KEY_NAV_BAR_SHOWN);
    setNavBarHide(initNavBarShown);
    autoRotate = AppData.setting.getAutoRotate();
    activityFullBinding.buttonAutoRotate.setImageResource(autoRotate ? R.drawable.un_auto : R.drawable.auto);
    if (!Objects.equals(device.startApp, "")) {
      activityFullBinding.buttonHome.setVisibility(View.GONE);
      activityFullBinding.buttonSwitch.setVisibility(View.GONE);
      activityFullBinding.buttonApp.setVisibility(View.GONE);
    }
    // 按键监听
    setButtonListener();
    setKeyEvent();
    // 更新textureView
    activityFullBinding.textureViewLayout.addView(clientController.getTextureView(), 0);
    activityFullBinding.textureViewLayout.post(this::updateMaxSize);
    // 在按钮弹框里显示 FPS/分辨率
    perfTextView = new android.widget.TextView(this);
    perfTextView.setTextColor(getResources().getColor(top.saymzx.easycontrol.app.R.color.onBackground));
    perfTextView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f);
    perfTextView.setGravity(android.view.Gravity.CENTER);
    int pad = PublicTools.dp2px(4f);
    perfTextView.setPadding(pad, pad, pad, pad);
    activityFullBinding.barView.addView(perfTextView, 0, new android.widget.LinearLayout.LayoutParams(
      android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
      android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));
    clientController.registerPerfTextView(perfTextView);
    // 页面自动旋转
    AppData.sensorManager.registerListener(this, AppData.sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER), SensorManager.SENSOR_DELAY_NORMAL);
  }

  @Override
  protected void onPause() {
    moreHandler.removeCallbacks(moreLongPress);
    morePressed = false;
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
    if (!device.customResolutionOnConnect && device.changeResolutionOnRunning) clientController.handleAction("writeByteBuffer", ControlPacket.createChangeResolutionEvent((float) width / height), 0);
  }

  public void hide() {
    if (device == null || clientController == null) return;
    try {
      isClose = true;
      if (perfTextView != null) clientController.unregisterPerfTextView(perfTextView);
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
      changeBarView();
    });
    activityFullBinding.buttonMini.setOnClickListener(v -> clientController.handleAction("changeToMini", null, 0));
    activityFullBinding.buttonSmall.setOnClickListener(v -> clientController.handleAction("changeToSmall", null, 0));
    activityFullBinding.buttonClose.setOnClickListener(v -> Client.sendAction(device.uuid, "close", null, 0));
    activityFullBinding.buttonRotate.setOnClickListener(v -> {
      clientController.handleAction("buttonRotate", null, 0);
      changeBarView();
    });
    activityFullBinding.buttonNavBar.setOnClickListener(v -> {
      setNavBarHide(activityFullBinding.navBar.getVisibility() == View.GONE);
      changeBarView();
    });
    activityFullBinding.buttonPower.setOnClickListener(v -> {
      clientController.handleAction("buttonPower", null, 0);
      changeBarView();
    });
    activityFullBinding.buttonLight.setOnClickListener(v -> {
      light = !light;
      activityFullBinding.buttonLight.setImageResource(light ? R.drawable.lightbulb_off : R.drawable.lightbulb);
      clientController.handleAction(light ? "buttonLight" : "buttonLightOff", null, 0);
      changeBarView();
    });
    // 左上角三点按钮：
    // - 导航条显示时：navBar 自带返回键，保持原行为——点击展开控制条
    // - 导航条隐藏时：短按透传点击给被控端（可点被控端左上角返回），长按展开控制条
    activityFullBinding.buttonMore.setOnTouchListener((v, event) -> {
      if (navBarShown) {
        // 导航条显示：只在抬起时展开控制条，不拦截、不透传
        if (event.getActionMasked() == MotionEvent.ACTION_UP) changeBarView();
        return true;
      }
      // 导航条隐藏：短按透传 / 长按展开
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          morePressed = true;
          moreLongPressed = false;
          moreMoved = false;
          moreDownX = event.getX();
          moreDownY = event.getY();
          moreHandler.removeCallbacks(moreLongPress);
          moreHandler.postDelayed(moreLongPress, ViewConfiguration.getLongPressTimeout());
          return true;
        case MotionEvent.ACTION_MOVE:
          // 手指明显移动则取消长按，标记为已移动（避免抬起时的短按透传误触发）
          if (morePressed && !moreLongPressed
              && (Math.abs(event.getX() - moreDownX) > touchSlop
              || Math.abs(event.getY() - moreDownY) > touchSlop)) {
            moreMoved = true;
            moreHandler.removeCallbacks(moreLongPress);
          }
          return true;
        case MotionEvent.ACTION_UP:
          moreHandler.removeCallbacks(moreLongPress);
          if (morePressed && !moreLongPressed && !moreMoved)
            clientController.forwardClick(event.getRawX(), event.getRawY());
          morePressed = false;
          return true;
        case MotionEvent.ACTION_CANCEL:
          moreHandler.removeCallbacks(moreLongPress);
          morePressed = false;
          return true;
      }
      return true;
    });
    activityFullBinding.buttonAutoRotate.setOnClickListener(v -> {
      autoRotate = !autoRotate;
      AppData.setting.setAutoRotate(autoRotate);
      activityFullBinding.buttonAutoRotate.setImageResource(autoRotate ? R.drawable.un_auto : R.drawable.auto);
    });
  }

  // 导航栏隐藏
  private void setNavBarHide(boolean isShow) {
    navBarShown = isShow;
    activityFullBinding.navBar.setVisibility(isShow ? View.VISIBLE : View.GONE);
    activityFullBinding.buttonNavBar.setImageResource(isShow ? R.drawable.not_equal : R.drawable.equals);
    activityFullBinding.textureViewLayout.post(this::updateMaxSize);
    activityFullBinding.buttonMore.setImageTintList(ColorStateList.valueOf(getResources().getColor(isShow ? R.color.onCardBackground : R.color.onBlackBacnground)));
    // 导航条被隐藏时，三点按钮改为短按透传/长按展开，首次这样操作时提示一次
    if (!isShow) {
      android.content.SharedPreferences tips = getSharedPreferences("easycontrol_tips", MODE_PRIVATE);
      if (!tips.getBoolean("more_longpress", false)) {
        Toast.makeText(this, "短按左上角可点击被控端，长按展开控制条", Toast.LENGTH_LONG).show();
        tips.edit().putBoolean("more_longpress", true).apply();
      }
    }
  }

  @Override
  protected void onSaveInstanceState(Bundle outState) {
    super.onSaveInstanceState(outState);
    // 保存运行时导航条状态，旋转重建后恢复（用户手动隐藏的不应被持久配置重置）
    outState.putBoolean(KEY_NAV_BAR_SHOWN, navBarShown);
  }

  private void changeBarView() {
    boolean toShowView = activityFullBinding.barView.getVisibility() == View.GONE;
    boolean isLandscape = lastOrientation == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE || lastOrientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
    ViewTools.viewAnim(activityFullBinding.barView, toShowView, 0, PublicTools.dp2px(40f) * (isLandscape ? -1 : 1), (isStart -> {
      if (isStart && toShowView) activityFullBinding.barView.setVisibility(View.VISIBLE);
      else if (!isStart && !toShowView) activityFullBinding.barView.setVisibility(View.GONE);
    }));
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