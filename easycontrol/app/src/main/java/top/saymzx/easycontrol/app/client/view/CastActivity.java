package top.saymzx.easycontrol.app.client.view;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.TextWatcher;
import android.text.Editable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.databinding.ActivityCastBinding;
import top.saymzx.easycontrol.app.databinding.ItemCastAppBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.CastMode;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.AppStore;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;

/** 点击设备后的投屏方式选择：镜像 / 空扩展屏 / 单应用（收藏·最近·全部）。 */
public class CastActivity extends Activity {
  private ActivityCastBinding binding;
  private Device device;
  private String deviceName;
  // 全部 APP：包名 -> 应用名
  private final List<String> allPackages = new ArrayList<>();
  private final Map<String, String> nameOfPkg = new HashMap<>();
  private boolean appsLoaded = false;

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setStatusAndNavBar(this);
    ViewTools.setLocale(this);
    binding = ActivityCastBinding.inflate(getLayoutInflater());
    setContentView(binding.getRoot());
    // 进入页面不让搜索框自动聚焦、不弹输入法
    binding.getRoot().requestFocus();
    String uuid = getIntent().getStringExtra("uuid");
    device = AppData.dbHelper.getByUUID(uuid);
    if (device == null) { finish(); return; }
    deviceName = device.name;
    binding.castDeviceName.setText(deviceName);

    binding.backButton.setOnClickListener(v -> finish());
    binding.btnMirror.setOnClickListener(v -> startCast(CastMode.MIRROR, null, null));
    binding.btnExtend.setOnClickListener(v -> startCast(CastMode.EXTEND, null, null));
    // 单应用列表默认展开：收藏/最近运行是本地数据，立即显示；远端列表异步加载
    refreshLists("");
    if (!appsLoaded) loadApps();
    binding.appSearch.addTextChangedListener(new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
      public void afterTextChanged(Editable s) {}
      public void onTextChanged(CharSequence s, int a, int b, int c) { refreshLists(s.toString().trim().toLowerCase()); }
    });
  }

  private void loadApps() {
    binding.loadingHint.setVisibility(View.VISIBLE);
    AdbTools.getAppList(device, output -> {
      binding.loadingHint.setVisibility(View.GONE);
      if (output == null) {
        Toast.makeText(this, R.string.toast_get_apps_fail, Toast.LENGTH_SHORT).show();
        return;
      }
      allPackages.clear();
      nameOfPkg.clear();
      for (String line : output.split("\\r?\\n")) {
        String t = line.trim();
        if (!t.startsWith("APP|")) continue;
        String[] parts = t.split("\\|", 3);
        if (parts.length < 2) continue;
        String pkg = parts[1].trim();
        if (pkg.isEmpty() || allPackages.contains(pkg)) continue;
        allPackages.add(pkg);
        nameOfPkg.put(pkg, parts.length >= 3 ? parts[2].trim() : "");
      }
      java.util.Collections.sort(allPackages);
      appsLoaded = true;
      if (allPackages.isEmpty()) {
        Toast.makeText(this, R.string.toast_get_apps_empty, Toast.LENGTH_SHORT).show();
        return;
      }
      refreshLists("");
    });
  }

  private CharSequence labelOf(String pkg) {
    String name = nameOfPkg.get(pkg);
    if (name == null) name = "";
    if (name.isEmpty()) {
      // 最近运行的 APP 可能不在当前安装列表里，用记录里的名字兜底
      for (AppStore.RecentApp r : AppStore.getRecents(device.uuid)) if (r.pkg.equals(pkg) && !r.name.isEmpty()) { name = r.name; break; }
    }
    // 名字已含包名（历史记录里可能存了带包名的完整标签）时不重复拼接
    String base;
    if (name.isEmpty()) base = pkg;
    else if (name.contains(pkg)) {
      // 去掉可能残留的旧配置标记后直接用
      int idx = name.indexOf("  [");
      base = idx >= 0 ? name.substring(0, idx) : name;
    } else base = name + "  (" + pkg + ")";
    // 末尾标记：APP 有独立配置显示醒目橙色，否则显示灰色的"设备配置"
    boolean hasCfg = AppStore.hasConfig(device.uuid, pkg);
    String mark = hasCfg ? "  [" + getString(R.string.cast_cfg_mark) + "]" : "  [" + getString(R.string.cast_dev_cfg_mark) + "]";
    android.text.SpannableString sp = new android.text.SpannableString(base + mark);
    int start = base.length();
    int color = hasCfg ? getResources().getColor(R.color.onColor2) : getResources().getColor(R.color.onCardBackgroundSecond);
    sp.setSpan(new android.text.style.ForegroundColorSpan(color), start, sp.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    return sp;
  }

  private void refreshLists(String keyword) {
    // 收藏
    binding.favList.removeAllViews();
    java.util.Set<String> favs = AppStore.getFavorites(device.uuid);
    for (String pkg : favs) if (keyword.isEmpty() || match(pkg, keyword)) binding.favList.addView(appRow(pkg));
    binding.favHeader.setVisibility(binding.favList.getChildCount() == 0 ? View.GONE : View.VISIBLE);

    // 最近运行
    binding.recentList.removeAllViews();
    for (AppStore.RecentApp r : AppStore.getRecents(device.uuid)) {
      if (keyword.isEmpty() || match(r.pkg, keyword)) binding.recentList.addView(appRow(r.pkg));
    }
    binding.recentHeader.setVisibility(binding.recentList.getChildCount() == 0 ? View.GONE : View.VISIBLE);

    // 全部
    binding.allList.removeAllViews();
    int shown = 0;
    for (String pkg : allPackages) if (keyword.isEmpty() || match(pkg, keyword)) { binding.allList.addView(appRow(pkg)); shown++; }
    binding.allHeader.setVisibility(shown == 0 ? View.GONE : View.VISIBLE);
    binding.appEmpty.setVisibility((shown == 0 && binding.favList.getChildCount() == 0 && binding.recentList.getChildCount() == 0) ? View.VISIBLE : View.GONE);
  }

  private boolean match(String pkg, String kw) {
    if (kw.isEmpty()) return true;
    String name = nameOfPkg.get(pkg);
    return pkg.toLowerCase().contains(kw) || (name != null && name.toLowerCase().contains(kw));
  }

  private View appRow(String pkg) {
    ItemCastAppBinding row = ItemCastAppBinding.inflate(getLayoutInflater());
    // 应用名（纯名字，去掉可能内嵌的包名），包名单独一行显示
    String name = nameOfPkg.get(pkg);
    if (name == null || name.isEmpty()) {
      for (AppStore.RecentApp r : AppStore.getRecents(device.uuid))
        if (r.pkg.equals(pkg) && !r.name.isEmpty()) { name = r.name; break; }
    }
    if (name == null) name = pkg;
    int paren = name.indexOf("  (");
    if (paren > 0) name = name.substring(0, paren);
    row.appName.setText(name);
    row.appPackage.setText(pkg);
    // 配置标记：独立配置橙色 / 设备配置灰色
    boolean hasCfg = AppStore.hasConfig(device.uuid, pkg);
    row.appCfgMark.setText(hasCfg ? R.string.cast_cfg_mark : R.string.cast_dev_cfg_mark);
    row.appCfgMark.setTextColor(getResources().getColor(hasCfg ? R.color.onColor2 : R.color.onCardBackgroundSecond));
    // 收藏标记
    row.appFavStar.setVisibility(AppStore.getFavorites(device.uuid).contains(pkg) ? View.VISIBLE : View.GONE);
    // 图标框随机色（与主界面设备卡片一致）
    int idx = pkg.hashCode() & 0x7fffffff;
    int[] colors = {R.color.color1, R.color.color2, R.color.color3, R.color.color4, R.color.color5, R.color.color6, R.color.color7, R.color.color8, R.color.color9};
    int[] onColors = {R.color.onColor1, R.color.onColor2, R.color.onColor3, R.color.onColor4, R.color.onColor5, R.color.onColor6, R.color.onColor7, R.color.onColor8, R.color.onColor9};
    int ci = idx % colors.length;
    row.appIconBg.setBackgroundTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(colors[ci])));
    row.appIcon.setImageTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(onColors[ci])));
    View root = row.getRoot();
    root.setOnClickListener(v -> startCast(CastMode.APP, pkg, nameOfPkg.get(pkg)));
    root.setOnLongClickListener(v -> { showAppMenu(pkg); return true; });
    return root;
  }

  private void showAppMenu(String pkg) {
    boolean fav = AppStore.getFavorites(device.uuid).contains(pkg);
    boolean hasCfg = AppStore.hasConfig(device.uuid, pkg);
    List<String> items = new ArrayList<>();
    items.add(fav ? getString(R.string.cast_unfavorite) : getString(R.string.cast_favorite));
    items.add(getString(R.string.cast_config));
    if (hasCfg) items.add(getString(R.string.cast_reset_config));
    new AlertDialog.Builder(this)
      .setTitle(labelOf(pkg))
      .setItems(items.toArray(new String[0]), (d, which) -> {
        if (which == 0) {
          AppStore.toggleFavorite(device.uuid, pkg);
          refreshLists(binding.appSearch.getText().toString().trim().toLowerCase());
          Toast.makeText(this, fav ? R.string.toast_success : R.string.toast_success, Toast.LENGTH_SHORT).show();
        } else if (which == 1) {
          // APP 独立配置：复用设备配置界面（app 模式）
          android.content.Intent intent = new android.content.Intent(this, top.saymzx.easycontrol.app.DeviceDetailActivity.class);
          intent.putExtra("uuid", device.uuid);
          intent.putExtra("configPkg", pkg);
          intent.putExtra("configName", String.valueOf(labelOf(pkg)));
          startActivity(intent);
        } else if (which == 2) {
          // 还原配置：清空 APP 自己的配置，下次启动用设备默认配置
          AppStore.removeConfig(device.uuid, pkg);
          refreshLists(binding.appSearch.getText().toString().trim().toLowerCase());
          Toast.makeText(this, R.string.toast_success, Toast.LENGTH_SHORT).show();
        }
      })
      .setNegativeButton(android.R.string.cancel, null)
      .show();
  }

  /** 组装本次投屏的临时设备配置并投屏 */
  private void startCast(int mode, String pkg, String appName) {
    Device d = device.clone(device.uuid);
    d.ephemeral = true;
    d.castMode = mode;
    if (mode == CastMode.APP && pkg != null) {
      d.startApp = pkg;
      // 套用 APP 独立配置（完整覆盖设备默认配置）
      Device cfg = AppStore.getConfig(device.uuid, pkg);
      if (cfg != null) {
        d.maxFps = cfg.maxFps;
        d.maxVideoBit = cfg.maxVideoBit;
        d.maxSize = cfg.maxSize;
        d.useH265 = cfg.useH265;
        d.ppi = cfg.ppi;
        d.customResolutionOnConnect = cfg.customResolutionOnConnect;
        d.customResolutionWidth = cfg.customResolutionWidth;
        d.customResolutionHeight = cfg.customResolutionHeight;
        d.isAudio = cfg.isAudio;
        d.listenClip = cfg.listenClip;
        d.wakeOnConnect = cfg.wakeOnConnect;
        d.lightOffOnConnect = cfg.lightOffOnConnect;
        d.showNavBarOnConnect = cfg.showNavBarOnConnect;
        d.changeToFullOnConnect = cfg.changeToFullOnConnect;
        d.keepWakeOnRunning = cfg.keepWakeOnRunning;
        d.changeResolutionOnRunning = cfg.changeResolutionOnRunning;
        d.smallToMiniOnRunning = cfg.smallToMiniOnRunning;
        d.fullToMiniOnRunning = cfg.fullToMiniOnRunning;
        d.miniTimeoutOnRunning = cfg.miniTimeoutOnRunning;
        d.lockOnClose = cfg.lockOnClose;
        d.screenOffOnClose = cfg.screenOffOnClose;
        d.lightOnClose = cfg.lightOnClose;
        d.reconnectOnClose = cfg.reconnectOnClose;
      }
      AppStore.addRecent(device.uuid, pkg, appName == null ? pkg : appName);
    } else {
      d.startApp = "";
    }
    // 扩展屏→扩展屏：比较当前生效配置与目标 APP 配置
    if (Client.isCasting(d.uuid) && mode != CastMode.MIRROR
        && Client.getCastMode(d.uuid) != CastMode.MIRROR) {
      if (Client.isSameStreamConfig(d.uuid, d)) {
        // 配置相同：无感切换（不区分 A→B / B→A，只看即将用的配置与当前生效配置是否一致）
        Client.startDevice(d, null, this);
      } else {
        // 配置不同：弹三选一
        showConfigConflictDialog(d);
      }
      return;
    }
    // 投屏成功或失败都保留选择界面，不自动返回列表；方便继续切换投屏方式/APP（无缝切换）
    Client.startDevice(d, null, this);
  }

  // 配置不同时的三选一：沿用上一个配置（无缝）/ 使用当前 APP 配置（重建）/ 取消
  private void showConfigConflictDialog(Device d) {
    AlertDialog dialog = new AlertDialog.Builder(this)
        .setTitle(R.string.config_conflict_title)
        .setMessage(R.string.config_conflict_message)
        .setCancelable(false)
        .setPositiveButton(R.string.config_conflict_keep_old, (dd, which) ->
            Client.startDevice(d, null, this)) // 沿用旧配置：走现有无缝切换分支
        .setNeutralButton(R.string.config_conflict_use_new, (dd, which) ->
            Client.startDevice(d, null, this, true)) // 使用新配置：强制重建连接
        .setNegativeButton(R.string.config_conflict_cancel, null)
        .create();
    // 投屏悬浮窗是 TYPE_APPLICATION_OVERLAY，普通 Dialog 会被它盖住；
    // 这里把弹框也设为同类型（后显示的层级更高），确保选择框浮在投屏画面之上。
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
      dialog.getWindow().setType(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
    } else {
      dialog.getWindow().setType(android.view.WindowManager.LayoutParams.TYPE_PHONE);
    }
    dialog.show();
  }
}
