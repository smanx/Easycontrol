package top.saymzx.easycontrol.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Intent;
import android.os.Bundle;
import android.util.Pair;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import android.text.TextWatcher;
import android.text.Editable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.databinding.ActivityDeviceDetailBinding;
import top.saymzx.easycontrol.app.databinding.ItemAppListBinding;
import top.saymzx.easycontrol.app.databinding.ItemLoadingBinding;
import top.saymzx.easycontrol.app.databinding.ItemScanAddressListBinding;
import top.saymzx.easycontrol.app.databinding.ItemTextBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.MyBroadcastReceiver;
import top.saymzx.easycontrol.app.helper.AppStore;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;

public class DeviceDetailActivity extends Activity {
  private ActivityDeviceDetailBinding activityDeviceDetailBinding;
  private boolean isNew;
  private Device device;
  // APP 独立配置模式：非空表示为该包名的 APP 配置（复用本界面，保存写 AppStore）
  private String configPkg = null;
  private String configName = null;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setStatusAndNavBar(this);
    ViewTools.setLocale(this);
    activityDeviceDetailBinding = ActivityDeviceDetailBinding.inflate(this.getLayoutInflater());
    setContentView(activityDeviceDetailBinding.getRoot());
    // 获取Device
    String uuid = getIntent().getStringExtra("uuid");
    isNew = uuid == null;
    if (isNew) device = new Device(UUID.randomUUID().toString(), Device.TYPE_NETWORK);
    else device = AppData.dbHelper.getByUUID(uuid);
    configPkg = getIntent().getStringExtra("configPkg");
    configName = getIntent().getStringExtra("configName");
    if (configPkg != null && !configPkg.isEmpty() && device != null) {
      // APP 配置：有独立配置则覆盖字段，没有则用设备默认配置
      Device cfg = AppStore.getConfig(device.uuid, configPkg);
      if (cfg != null) applyConfig(device, cfg);
      device.startApp = configPkg;
    }
    // 绘制UI
    drawUI();
    // 设置监听
    setListener();
  }

  // 绘制UI
  private static final String[] maxFpsList = new String[]{"90", "60", "40", "30", "20", "10"};
  private static final String[] maxVideoBitList = new String[]{"50", "40", "30", "24", "20", "16", "12", "10", "8", "6", "4", "2", "1"};

  private void drawUI() {
    if (configPkg != null) {
      // APP 配置模式：隐藏设备身份区，只保留折叠配置区
      activityDeviceDetailBinding.deviceIdentity.setVisibility(android.view.View.GONE);
      activityDeviceDetailBinding.uuid.setVisibility(android.view.View.GONE);
      activityDeviceDetailBinding.ok.setText(R.string.cast_save_config);
    }
    // UUID
    activityDeviceDetailBinding.uuid.setOnClickListener(v -> {
      AppData.clipBoard.setPrimaryClip(ClipData.newPlainText(ClipDescription.MIMETYPE_TEXT_PLAIN, device.uuid));
      Toast.makeText(this, getString(R.string.toast_copy), Toast.LENGTH_SHORT).show();
    });
    // 预填写参数
    activityDeviceDetailBinding.name.setText(device.name);
    activityDeviceDetailBinding.address.setText(device.address);
    activityDeviceDetailBinding.ppi.setText(device.ppi > 0 ? String.valueOf(device.ppi) : "");
    // PPI 留空时默认用本机（控制端）PPI，提示语动态显示当前本机 PPI
    activityDeviceDetailBinding.ppi.setHint(getString(R.string.device_ppi_hint, PublicTools.getScreenSize().densityDpi));
    activityDeviceDetailBinding.connectOpDelay.setText(String.valueOf(device.connectOpDelay));
    activityDeviceDetailBinding.closeDelay.setText(String.valueOf(device.closeDelay));
    activityDeviceDetailBinding.adbPort.setText(String.valueOf(device.adbPort));
    // 宽高都填写时自动生效，留空显示为空
    activityDeviceDetailBinding.customResolutionWidth.setText(device.customResolutionWidth > 0 ? String.valueOf(device.customResolutionWidth) : "");
    activityDeviceDetailBinding.customResolutionHeight.setText(device.customResolutionHeight > 0 ? String.valueOf(device.customResolutionHeight) : "");
    // 连接后/断开后 ADB 电源操作互斥数组：亮屏↔熄屏、锁屏↔解锁，各区两组
    final top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[] cWakeCard = new top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[1];
    final top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[] cSleepCard = new top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[1];
    final top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[] cLockCard = new top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[1];
    final top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[] cUnlockCard = new top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[1];
    final top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[] dWakeCard = new top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[1];
    final top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[] dSleepCard = new top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[1];
    final top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[] dLockCard = new top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[1];
    final top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[] dUnlockCard = new top.saymzx.easycontrol.app.databinding.ItemSwitchBinding[1];
    // ===== 连接时操作：只放 scrcpy 工具启动参数（连接发起那一刻下发给工具） =====
    activityDeviceDetailBinding.layoutOnConnect.setOnClickListener(v -> activityDeviceDetailBinding.layoutOnConnectSub.setVisibility(activityDeviceDetailBinding.layoutOnConnectSub.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
    activityDeviceDetailBinding.layoutOnConnectSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_wake_on_connect), getString(R.string.device_wake_on_connect_detail), device.wakeOnConnect, isChecked -> device.wakeOnConnect = isChecked).getRoot());
    // 连接时关闭背光：scrcpy 原生 SET_DISPLAY_POWER(false)，连接就绪后下发给工具，属启动参数
    activityDeviceDetailBinding.layoutOnConnectSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_light_off_on_connect), getString(R.string.device_light_off_on_connect_detail), device.lightOffOnConnect, isChecked -> device.lightOffOnConnect = isChecked).getRoot());
    activityDeviceDetailBinding.layoutOnConnectSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_drag_resize), getString(R.string.device_drag_resize_detail), device.dragResize, isChecked -> device.dragResize = isChecked).getRoot());
    String followResolutionText = getString(R.string.device_max_size_follow);
    // 选项里补上预检持久化的任意最大边长（如本机解码上限），避免 spinner 无匹配项显示空白
    ArrayList<String> maxSizeList = new ArrayList<>();
    maxSizeList.add(followResolutionText);
    Collections.addAll(maxSizeList, "2560", "1920", "1600", "1280", "1024", "800");
    if (device.maxSize > 0 && !maxSizeList.contains(String.valueOf(device.maxSize))) {
      maxSizeList.add(String.valueOf(device.maxSize));
      Collections.sort(maxSizeList.subList(1, maxSizeList.size()), (a, b) -> Integer.compare(Integer.parseInt(b), Integer.parseInt(a)));
    }
    ArrayAdapter<String> maxSizeAdapter = new ArrayAdapter<>(AppData.applicationContext, R.layout.item_spinner_item, maxSizeList);
    ArrayAdapter<String> maxFpsAdapter = new ArrayAdapter<>(AppData.applicationContext, R.layout.item_spinner_item, maxFpsList);
    ArrayAdapter<String> maxVideoBitAdapter = new ArrayAdapter<>(AppData.applicationContext, R.layout.item_spinner_item, maxVideoBitList);
    activityDeviceDetailBinding.layoutOnConnectSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_is_audio), getString(R.string.device_is_audio_detail), device.isAudio, isChecked -> device.isAudio = isChecked).getRoot());
    String maxSizeConfig = device.maxSize == 0 ? followResolutionText : String.valueOf(device.maxSize);
    activityDeviceDetailBinding.layoutOnConnectSub.addView(ViewTools.createSpinnerCard(this, getString(R.string.device_max_size), getString(R.string.device_max_size_detail), maxSizeConfig, maxSizeAdapter, str -> {
      int val = followResolutionText.equals(str) ? 0 : Integer.parseInt(str);
      device.maxSize = val;
    }).getRoot());
    // 码流最大宽度：独立于目标渲染分辨率，限制编码码流分辨率（scrcpy max_size 长边上限）
    String streamMaxNoneText = getString(R.string.device_stream_max_width_none);
    ArrayList<String> streamMaxList = new ArrayList<>();
    streamMaxList.add(streamMaxNoneText);
    Collections.addAll(streamMaxList, "2560", "1920", "1600", "1280", "1024", "800");
    if (device.streamMaxWidth > 0 && !streamMaxList.contains(String.valueOf(device.streamMaxWidth))) {
      streamMaxList.add(String.valueOf(device.streamMaxWidth));
      Collections.sort(streamMaxList.subList(1, streamMaxList.size()), (a, b) -> Integer.compare(Integer.parseInt(b), Integer.parseInt(a)));
    }
    ArrayAdapter<String> streamMaxAdapter = new ArrayAdapter<>(AppData.applicationContext, R.layout.item_spinner_item, streamMaxList);
    String streamMaxConfig = device.streamMaxWidth > 0 ? String.valueOf(device.streamMaxWidth) : streamMaxNoneText;
    activityDeviceDetailBinding.layoutOnConnectSub.addView(ViewTools.createSpinnerCard(this, getString(R.string.device_stream_max_width), getString(R.string.device_stream_max_width_detail), streamMaxConfig, streamMaxAdapter, str -> {
      device.streamMaxWidth = streamMaxNoneText.equals(str) ? 0 : Integer.parseInt(str);
    }).getRoot());
    activityDeviceDetailBinding.layoutOnConnectSub.addView(ViewTools.createSpinnerCard(this, getString(R.string.device_max_fps), getString(R.string.device_max_fps_detail), String.valueOf(device.maxFps), maxFpsAdapter, str -> device.maxFps = Integer.parseInt(str)).getRoot());
    activityDeviceDetailBinding.layoutOnConnectSub.addView(ViewTools.createSpinnerCard(this, getString(R.string.device_max_video_bit), getString(R.string.device_max_video_bit_detail), String.valueOf(device.maxVideoBit), maxVideoBitAdapter, str -> device.maxVideoBit = Integer.parseInt(str)).getRoot());
    activityDeviceDetailBinding.layoutOnConnectSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_use_h265), getString(R.string.device_use_h265_detail), device.useH265, isChecked -> device.useH265 = isChecked).getRoot());
    // ===== 连接后操作（ADB）：连接成功后由项目用独立 ADB 连接执行的电源操作，非工具参数 =====
    activityDeviceDetailBinding.layoutOnConnectAdb.setOnClickListener(v -> activityDeviceDetailBinding.layoutOnConnectAdbSub.setVisibility(activityDeviceDetailBinding.layoutOnConnectAdbSub.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
    // 亮屏 / 熄屏 互斥
    cWakeCard[0] = ViewTools.createSwitchCard(this, getString(R.string.device_adb_wake), getString(R.string.device_adb_wake_detail), device.wakeOnConnectAdb, isChecked -> {
      device.wakeOnConnectAdb = isChecked;
      if (isChecked) cSleepCard[0].itemSwitch.setChecked(false);
    });
    cSleepCard[0] = ViewTools.createSwitchCard(this, getString(R.string.device_adb_sleep), getString(R.string.device_adb_sleep_detail), device.sleepOnConnectAdb, isChecked -> {
      device.sleepOnConnectAdb = isChecked;
      if (isChecked) cWakeCard[0].itemSwitch.setChecked(false);
    });
    // 锁屏 / 解锁 互斥
    cLockCard[0] = ViewTools.createSwitchCard(this, getString(R.string.device_adb_lock), getString(R.string.device_adb_lock_detail), device.lockOnConnectAdb, isChecked -> {
      device.lockOnConnectAdb = isChecked;
      if (isChecked) cUnlockCard[0].itemSwitch.setChecked(false);
    });
    cUnlockCard[0] = ViewTools.createSwitchCard(this, getString(R.string.device_adb_unlock), getString(R.string.device_adb_unlock_detail), device.unlockOnConnectAdb, isChecked -> {
      device.unlockOnConnectAdb = isChecked;
      if (isChecked) cLockCard[0].itemSwitch.setChecked(false);
    });
    activityDeviceDetailBinding.layoutOnConnectAdbSub.addView(cWakeCard[0].getRoot());
    activityDeviceDetailBinding.layoutOnConnectAdbSub.addView(cSleepCard[0].getRoot());
    activityDeviceDetailBinding.layoutOnConnectAdbSub.addView(cLockCard[0].getRoot());
    activityDeviceDetailBinding.layoutOnConnectAdbSub.addView(cUnlockCard[0].getRoot());
    // ===== 通用/运行时行为配置（非投屏工具参数）：不折叠，显示在最前面 =====
    activityDeviceDetailBinding.layoutOnRunningSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_show_nav_bar_on_connect), getString(R.string.device_show_nav_bar_on_connect_detail), device.showNavBarOnConnect, isChecked -> device.showNavBarOnConnect = isChecked).getRoot());
    activityDeviceDetailBinding.layoutOnRunningSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_change_to_full_on_connect), getString(R.string.device_change_to_full_on_connect_detail), device.changeToFullOnConnect, isChecked -> device.changeToFullOnConnect = isChecked).getRoot());
    activityDeviceDetailBinding.layoutOnRunningSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_keep_wake_on_running), getString(R.string.device_keep_wake_on_running_detail), device.keepWakeOnRunning, isChecked -> device.keepWakeOnRunning = isChecked).getRoot());
    activityDeviceDetailBinding.layoutOnRunningSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_connect_on_start), getString(R.string.device_connect_on_start_detail), device.connectOnStart, isChecked -> device.connectOnStart = isChecked).getRoot());
    activityDeviceDetailBinding.layoutOnRunningSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_listen_clip_on_running), getString(R.string.device_listen_clip_on_running_detail), device.listenClip, isChecked -> device.listenClip = isChecked).getRoot());
    activityDeviceDetailBinding.layoutOnRunningSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_small_to_mini_on_running), getString(R.string.device_small_to_mini_on_running_detail), device.smallToMiniOnRunning, isChecked -> device.smallToMiniOnRunning = isChecked).getRoot());
    activityDeviceDetailBinding.layoutOnRunningSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_full_to_mini_on_running), getString(R.string.device_full_to_mini_on_running_detail), device.fullToMiniOnRunning, isChecked -> device.fullToMiniOnRunning = isChecked).getRoot());
    activityDeviceDetailBinding.layoutOnRunningSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_mini_timeout_on_running), getString(R.string.device_mini_timeout_on_running_detail), device.miniTimeoutOnRunning, isChecked -> device.miniTimeoutOnRunning = isChecked).getRoot());
    // ===== 断开后操作（ADB）：断开后由项目用独立 ADB 连接执行的电源操作，非工具参数 =====
    activityDeviceDetailBinding.layoutOnClose.setOnClickListener(v -> activityDeviceDetailBinding.layoutOnCloseSub.setVisibility(activityDeviceDetailBinding.layoutOnCloseSub.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
    // 亮屏 / 熄屏 互斥
    dWakeCard[0] = ViewTools.createSwitchCard(this, getString(R.string.device_adb_wake), getString(R.string.device_adb_wake_detail), device.wakeOnCloseAdb, isChecked -> {
      device.wakeOnCloseAdb = isChecked;
      if (isChecked) dSleepCard[0].itemSwitch.setChecked(false);
    });
    dSleepCard[0] = ViewTools.createSwitchCard(this, getString(R.string.device_adb_sleep), getString(R.string.device_adb_sleep_detail), device.sleepOnCloseAdb, isChecked -> {
      device.sleepOnCloseAdb = isChecked;
      if (isChecked) dWakeCard[0].itemSwitch.setChecked(false);
    });
    // 锁屏 / 解锁 互斥
    dLockCard[0] = ViewTools.createSwitchCard(this, getString(R.string.device_adb_lock), getString(R.string.device_adb_lock_detail), device.lockOnCloseAdb, isChecked -> {
      device.lockOnCloseAdb = isChecked;
      if (isChecked) dUnlockCard[0].itemSwitch.setChecked(false);
    });
    dUnlockCard[0] = ViewTools.createSwitchCard(this, getString(R.string.device_adb_unlock), getString(R.string.device_adb_unlock_detail), device.unlockOnCloseAdb, isChecked -> {
      device.unlockOnCloseAdb = isChecked;
      if (isChecked) dLockCard[0].itemSwitch.setChecked(false);
    });
    activityDeviceDetailBinding.layoutOnCloseSub.addView(dWakeCard[0].getRoot());
    activityDeviceDetailBinding.layoutOnCloseSub.addView(dSleepCard[0].getRoot());
    activityDeviceDetailBinding.layoutOnCloseSub.addView(dLockCard[0].getRoot());
    activityDeviceDetailBinding.layoutOnCloseSub.addView(dUnlockCard[0].getRoot());
    activityDeviceDetailBinding.layoutOnCloseSub.addView(ViewTools.createSwitchCard(this, getString(R.string.device_reconnect_on_close), getString(R.string.device_reconnect_on_close_detail), device.reconnectOnClose, isChecked -> device.reconnectOnClose = isChecked).getRoot());
  }

  // 把 APP 独立配置的字段覆盖到设备对象
  private static void applyConfig(Device d, Device cfg) {
    d.maxFps = cfg.maxFps; d.maxVideoBit = cfg.maxVideoBit; d.maxSize = cfg.maxSize;
    d.streamMaxWidth = cfg.streamMaxWidth;
    d.useH265 = cfg.useH265; d.ppi = cfg.ppi;
    d.customResolutionOnConnect = cfg.customResolutionOnConnect;
    d.customResolutionWidth = cfg.customResolutionWidth; d.customResolutionHeight = cfg.customResolutionHeight;
    d.isAudio = cfg.isAudio; d.listenClip = cfg.listenClip;
    d.wakeOnConnect = cfg.wakeOnConnect; d.lightOffOnConnect = cfg.lightOffOnConnect;
    d.showNavBarOnConnect = cfg.showNavBarOnConnect; d.changeToFullOnConnect = cfg.changeToFullOnConnect;
    d.keepWakeOnRunning = cfg.keepWakeOnRunning; d.changeResolutionOnRunning = cfg.changeResolutionOnRunning;
    d.dragResize = cfg.dragResize;
    d.smallToMiniOnRunning = cfg.smallToMiniOnRunning; d.fullToMiniOnRunning = cfg.fullToMiniOnRunning;
    d.miniTimeoutOnRunning = cfg.miniTimeoutOnRunning;
    d.wakeOnConnectAdb = cfg.wakeOnConnectAdb; d.sleepOnConnectAdb = cfg.sleepOnConnectAdb;
    d.lockOnConnectAdb = cfg.lockOnConnectAdb; d.unlockOnConnectAdb = cfg.unlockOnConnectAdb;
    d.connectOpDelay = cfg.connectOpDelay;
    d.wakeOnCloseAdb = cfg.wakeOnCloseAdb; d.sleepOnCloseAdb = cfg.sleepOnCloseAdb;
    d.lockOnCloseAdb = cfg.lockOnCloseAdb; d.unlockOnCloseAdb = cfg.unlockOnCloseAdb;
    d.reconnectOnClose = cfg.reconnectOnClose;
    d.closeDelay = cfg.closeDelay;
  }

  // 设置监听
  private void setListener() {
    activityDeviceDetailBinding.backButton.setOnClickListener(v -> finish());
    activityDeviceDetailBinding.buttonScan.setOnClickListener(v -> scanAddress());
    // 一键填入当前本机（控制端）真实分辨率和 PPI（宽高都填写后自动生效）
    activityDeviceDetailBinding.buttonUseLocalResolution.setOnClickListener(v -> {
      android.util.DisplayMetrics dm = PublicTools.getScreenSize();
      activityDeviceDetailBinding.customResolutionWidth.setText(String.valueOf(dm.widthPixels));
      activityDeviceDetailBinding.customResolutionHeight.setText(String.valueOf(dm.heightPixels));
      activityDeviceDetailBinding.ppi.setText(String.valueOf(dm.densityDpi));
    });
    // 一键清空分辨率配置：清空宽高与 PPI，宽高为空即自动不生效
    activityDeviceDetailBinding.buttonClearResolution.setOnClickListener(v -> {
      activityDeviceDetailBinding.customResolutionWidth.setText("");
      activityDeviceDetailBinding.customResolutionHeight.setText("");
      activityDeviceDetailBinding.ppi.setText("");
      device.customResolutionOnConnect = false;
      device.customResolutionWidth = 0;
      device.customResolutionHeight = 0;
      device.ppi = 0;
    });
    // 设置确认按钮监听
    activityDeviceDetailBinding.ok.setOnClickListener(v -> {
      if (configPkg == null) {
        // 普通设备配置：身份字段需校验
        String name = String.valueOf(activityDeviceDetailBinding.name.getText());
        String address = String.valueOf(activityDeviceDetailBinding.address.getText());
        if (name.equals("----") || name.equals("") || address.equals("")) {
          Toast.makeText(this, getString(R.string.toast_config), Toast.LENGTH_SHORT).show();
          return;
        }
        device.name = name;
        device.address = device.isLinkDevice() ? device.uuid : address;
        device.adbPort = Integer.parseInt(String.valueOf(activityDeviceDetailBinding.adbPort.getText()));
      }
      // PPI：普通设备与 APP 独立配置都保存
      String ppiStr = String.valueOf(activityDeviceDetailBinding.ppi.getText()).trim();
      try { device.ppi = ppiStr.isEmpty() ? 0 : Integer.parseInt(ppiStr); } catch (NumberFormatException e) { device.ppi = 0; }
      if (device.ppi < 0) device.ppi = 0;
      // 自定义分辨率（两种模式都要）：宽高都填写且合法时自动生效；任一为空则不生效
      String width = String.valueOf(activityDeviceDetailBinding.customResolutionWidth.getText()).trim();
      String height = String.valueOf(activityDeviceDetailBinding.customResolutionHeight.getText()).trim();
      int w = 0, h = 0;
      try { if (!width.isEmpty()) w = Integer.parseInt(width); } catch (NumberFormatException ignored) {}
      try { if (!height.isEmpty()) h = Integer.parseInt(height); } catch (NumberFormatException ignored) {}
      device.customResolutionWidth = w;
      device.customResolutionHeight = h;
      device.customResolutionOnConnect = w > 0 && h > 0;
      // 连接操作延迟：0-60 秒，非法或空回退默认 2 秒
      String connDelayStr = String.valueOf(activityDeviceDetailBinding.connectOpDelay.getText()).trim();
      try {
        int d = connDelayStr.isEmpty() ? 2 : Integer.parseInt(connDelayStr);
        device.connectOpDelay = (d >= 0 && d <= 60) ? d : 2;
      } catch (NumberFormatException e) {
        device.connectOpDelay = 2;
      }
      // 断开操作延迟：0-60 秒，非法或空回退默认 2 秒
      String delayStr = String.valueOf(activityDeviceDetailBinding.closeDelay.getText()).trim();
      try {
        int d = delayStr.isEmpty() ? 2 : Integer.parseInt(delayStr);
        device.closeDelay = (d >= 0 && d <= 60) ? d : 2;
      } catch (NumberFormatException e) {
        device.closeDelay = 2;
      }
      if (configPkg != null) {
        // APP 独立配置：写 AppStore，不写设备数据库
        AppStore.saveConfig(device.uuid, configPkg, device);
        Toast.makeText(this, R.string.toast_success, Toast.LENGTH_SHORT).show();
        finish();
        return;
      }
      // 更新数据库
      if (isNew) AppData.dbHelper.insert(device);
      else AppData.dbHelper.update(device);
      // 同步内存设备列表，确保修改的分辨率等配置立即生效
      for (int i = 0; i < AdbTools.devicesList.size(); i++) {
        if (AdbTools.devicesList.get(i).uuid.equals(device.uuid)) {
          AdbTools.devicesList.set(i, device);
          break;
        }
      }
      Intent intent = new Intent();
      intent.setAction(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST);
      sendBroadcast(intent);
      finish();
    });
  }

  // 扫描局域网地址
  private void scanAddress() {
    Pair<ItemLoadingBinding, Dialog> loading = ViewTools.createLoading(this);
    loading.second.show();
    new Thread(() -> {
      ArrayList<String> scannedAddresses = PublicTools.scanAddress();
      loading.second.cancel();
      AppData.uiHandler.post(() -> {
        ItemScanAddressListBinding scanAddressListView = ItemScanAddressListBinding.inflate(LayoutInflater.from(this));
        Dialog dialog = ViewTools.createDialog(this, true, scanAddressListView.getRoot());
        for (String i : scannedAddresses) {
          ItemTextBinding text = ViewTools.createTextCard(this, i, () -> {
            activityDeviceDetailBinding.address.setText(i);
            dialog.cancel();
          });
          scanAddressListView.list.addView(text.getRoot());
        }
        dialog.show();
      });
    }).start();
  }

  // 获取并筛选被控端应用（包名 + 名称），选中后填入单应用输入框
  private void showAppPicker() {
    // 先把当前输入框的地址/端口同步到 device，避免新建设备时 device.address 仍为空导致连接失败
    String currentAddress = String.valueOf(activityDeviceDetailBinding.address.getText()).trim();
    if (!currentAddress.isEmpty()) {
      device.address = device.isLinkDevice() ? device.uuid : currentAddress;
      try {
        device.adbPort = Integer.parseInt(String.valueOf(activityDeviceDetailBinding.adbPort.getText()).trim());
      } catch (NumberFormatException ignored) {
      }
    }
    Pair<ItemLoadingBinding, Dialog> loading = ViewTools.createLoading(this);
    loading.second.show();
    AdbTools.getAppList(device, output -> {
      loading.second.cancel();
      if (output == null) {
        Toast.makeText(this, getString(R.string.toast_get_apps_fail), Toast.LENGTH_SHORT).show();
        return;
      }
      // 解析 AppListHelper 输出：每行 "APP|包名|应用名称"
      ArrayList<String> packages = new ArrayList<>();
      HashMap<String, String> nameOfPkg = new HashMap<>();
      String errLine = null;
      for (String line : output.split("\\r?\\n")) {
        String trimmed = line.trim();
        if (trimmed.startsWith("ERR|")) { errLine = trimmed.substring(4); continue; }
        if (!trimmed.startsWith("APP|")) continue;
        String[] parts = trimmed.split("\\|", 3);
        if (parts.length < 2) continue;
        String pkg = parts[1].trim();
        if (pkg.isEmpty()) continue;
        String name = parts.length >= 3 ? parts[2].trim() : "";
        if (!packages.contains(pkg)) packages.add(pkg);
        nameOfPkg.put(pkg, name);
      }
      Collections.sort(packages);
      if (packages.isEmpty()) {
        if (errLine != null && !errLine.isEmpty())
          Toast.makeText(this, "获取失败: " + errLine, Toast.LENGTH_LONG).show();
        else
          Toast.makeText(this, getString(R.string.toast_get_apps_empty), Toast.LENGTH_SHORT).show();
        return;
      }
      showAppPickerDialog(packages, nameOfPkg);
    });
  }

  private void showAppPickerDialog(ArrayList<String> packages, Map<String, String> nameOfPkg) {
    ItemAppListBinding view = ItemAppListBinding.inflate(LayoutInflater.from(this));
    Dialog dialog = ViewTools.createDialog(this, true, view.getRoot());

    // 列表项显示文本 -> 包名，用于选中时回填
    final Map<String, String> pkgOfLabel = new HashMap<>();
    ArrayList<String> labels = new ArrayList<>();
    for (String pkg : packages) {
      String name = nameOfPkg.get(pkg);
      String label = (name == null || name.isEmpty()) ? pkg : name + "  (" + pkg + ")";
      pkgOfLabel.put(label, pkg);
      labels.add(label);
    }
    ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels);
    view.appList.setAdapter(adapter);

    // 模糊匹配：名称或包名任一包含关键字即可
    view.appSearch.addTextChangedListener(new TextWatcher() {
      @Override
      public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

      @Override
      public void onTextChanged(CharSequence s, int start, int before, int count) {
        String keyword = s.toString().trim().toLowerCase();
        pkgOfLabel.clear();
        ArrayList<String> filtered = new ArrayList<>();
        for (String pkg : packages) {
          String name = nameOfPkg.get(pkg);
          boolean match = keyword.isEmpty()
            || pkg.toLowerCase().contains(keyword)
            || (name != null && name.toLowerCase().contains(keyword));
          if (match) {
            String label = (name == null || name.isEmpty()) ? pkg : name + "  (" + pkg + ")";
            pkgOfLabel.put(label, pkg);
            filtered.add(label);
          }
        }
        adapter.clear();
        adapter.addAll(filtered);
        adapter.notifyDataSetChanged();
        view.appEmpty.setVisibility(filtered.isEmpty() ? View.VISIBLE : View.GONE);
      }

      @Override
      public void afterTextChanged(Editable s) { }
    });

    // 选中应用：回填包名到单应用输入框并关闭
    view.appList.setOnItemClickListener((parent, itemView, position, id) -> {
      // 单应用投屏已移到投屏方式选择界面，这里仅关闭弹窗
      dialog.cancel();
    });

    dialog.show();
  }
}