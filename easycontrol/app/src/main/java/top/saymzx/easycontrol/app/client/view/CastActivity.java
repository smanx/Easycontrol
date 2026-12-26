package top.saymzx.easycontrol.app.client.view;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextWatcher;
import android.text.Editable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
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
import top.saymzx.easycontrol.app.databinding.ItemAppListBinding;
import top.saymzx.easycontrol.app.databinding.ItemCastAppBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.CastMode;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.AppStore;
import top.saymzx.easycontrol.app.helper.LocalApkInstaller;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;

/** 点击设备后的投屏方式选择：镜像 / 空扩展屏 / 单应用（收藏·最近·全部）。 */
public class CastActivity extends Activity {
  private static final int REQUEST_EXPORT_APK = 1002;
  private String pendingExportPkg = null;
  private ActivityCastBinding binding;
  private Device device;
  private String deviceName;
  // 全部 APP：包名 -> 应用名
  private final List<String> allPackages = new ArrayList<>();
  private final Map<String, String> nameOfPkg = new HashMap<>();
  private boolean appsLoaded = false;
  private static final int REQUEST_INSTALL_APK = 1003;
  // 本机安装暂存 APK：安装成功才删除，取消/失败保留
  private java.io.File pendingInstallLocalFile = null;
  // 列表数据版本与缓存：onResume 仅在数据变化时刷新，避免返回本页整表重建导致 2~3 秒卡顿/黑屏
  private long renderedFavVersion = -1;
  private long renderedConfigVersion = -1;
  private long renderedRecentVersion = -1;
  private final List<AppStore.RecentApp> cachedRecents = new ArrayList<>();
  private final Map<String, String> cachedRecentNames = new HashMap<>();
  private java.util.Set<String> cachedFavorites = new java.util.HashSet<>();

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setStatusAndNavBar(this);
    ViewTools.setLocale(this);
    binding = ActivityCastBinding.inflate(getLayoutInflater());
    setContentView(binding.getRoot());
    if (savedInstanceState != null) {
      String pendingPath = savedInstanceState.getString("pending_install_local_file");
      if (pendingPath != null) pendingInstallLocalFile = new java.io.File(pendingPath);
    }
    // 进入页面不让搜索框自动聚焦、不弹输入法
    binding.getRoot().requestFocus();
    String uuid = getIntent().getStringExtra("uuid");
    device = AppData.dbHelper.getByUUID(uuid);
    if (device == null) { finish(); return; }
    deviceName = device.name;
    binding.castDeviceName.setText(deviceName);

    binding.backButton.setOnClickListener(v -> finish());
    // 右上角“修改设置”：与设备列表长按“修改”一致，打开设备详情配置页
    binding.buttonEditSettings.setOnClickListener(v -> {
      android.content.Intent intent = new android.content.Intent(this, top.saymzx.easycontrol.app.DeviceDetailActivity.class);
      intent.putExtra("uuid", device.uuid);
      startActivity(intent);
    });
    binding.buttonInstallApk.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
      .setTitle(R.string.device_install_apk)
      .setItems(new String[]{getString(R.string.install_from_file), getString(R.string.install_from_local_app)}, (d, which) -> {
        if (which == 0) pickApkFile();
        else showLocalAppPicker();
      })
      .setNegativeButton(android.R.string.cancel, null)
      .show());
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

  @Override
  protected void onResume() {
    super.onResume();
    // 返回本页时重新从数据库读取设备配置，避免使用旧快照（如刚修改分辨率后立即投屏）
    if (device != null) {
      Device latest = AppData.dbHelper.getByUUID(device.uuid);
      if (latest != null) {
        device = latest;
        deviceName = latest.name;
        if (binding != null) binding.castDeviceName.setText(deviceName);
      }
    }
    // 返回本页时刷新：设备配置/名称同步更新；列表仅在收藏/配置/最近运行变化时才重建，
    // 避免从全屏投屏返回时（关闭/最小化/窗口化）在 onResume 同步重建全部应用行造成卡顿和黑屏。
    if (binding != null) {
      String keyword = String.valueOf(binding.appSearch.getText()).trim().toLowerCase();
      boolean needFull = AppStore.getFavVersion() != renderedFavVersion
        || AppStore.getConfigVersion() != renderedConfigVersion;
      boolean needRecent = AppStore.getRecentVersion() != renderedRecentVersion;
      if (needFull) refreshLists(keyword);
      else if (needRecent) refreshRecentListOnly(keyword);
    }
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
      // APP 列表加载完成时用户可能已经在筛选框输入了关键字：必须用当前输入内容刷新，
      // 否则会把刚输入的关键字筛掉，列表被重置为全部应用。
      String keyword = String.valueOf(binding.appSearch.getText()).trim().toLowerCase();
      refreshLists(keyword);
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

  // 刷新列表缓存（只读一次 SharedPreferences，避免 appRow 每个应用重复解析 JSON）
  private void updateListCaches() {
    cachedFavorites = AppStore.getFavorites(device.uuid);
    cachedRecents.clear();
    cachedRecents.addAll(AppStore.getRecents(device.uuid));
    cachedRecentNames.clear();
    for (AppStore.RecentApp r : cachedRecents) {
      if (r.name != null && !r.name.isEmpty()) cachedRecentNames.put(r.pkg, r.name);
    }
  }

  private void updateAppEmpty() {
    boolean empty = binding.allList.getChildCount() == 0
      && binding.favList.getChildCount() == 0
      && binding.recentList.getChildCount() == 0;
    binding.appEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
  }

  private void renderRecentList(String keyword) {
    binding.recentList.removeAllViews();
    for (AppStore.RecentApp r : cachedRecents) {
      if (keyword.isEmpty() || match(r.pkg, keyword)) binding.recentList.addView(appRow(r.pkg));
    }
    // 最近运行区域始终显示：没有记录时显示占位提示，避免用户以为该区域不存在
    binding.recentHeader.setVisibility(View.VISIBLE);
    binding.recentEmpty.setVisibility(binding.recentList.getChildCount() == 0 ? View.VISIBLE : View.GONE);
  }

  // 仅“最近运行”变化时（如单应用投屏后返回）局部刷新最近运行区，不重建全部应用/收藏
  private void refreshRecentListOnly(String keyword) {
    long rv = AppStore.getRecentVersion();
    cachedRecents.clear();
    cachedRecents.addAll(AppStore.getRecents(device.uuid));
    cachedRecentNames.clear();
    for (AppStore.RecentApp r : cachedRecents) {
      if (r.name != null && !r.name.isEmpty()) cachedRecentNames.put(r.pkg, r.name);
    }
    renderRecentList(keyword);
    updateAppEmpty();
    renderedRecentVersion = rv;
  }

  private void refreshLists(String keyword) {
    long favV = AppStore.getFavVersion();
    long cfgV = AppStore.getConfigVersion();
    long recV = AppStore.getRecentVersion();
    updateListCaches();
    // 收藏
    binding.favList.removeAllViews();
    for (String pkg : cachedFavorites) if (keyword.isEmpty() || match(pkg, keyword)) binding.favList.addView(appRow(pkg));
    binding.favHeader.setVisibility(binding.favList.getChildCount() == 0 ? View.GONE : View.VISIBLE);

    // 最近运行
    renderRecentList(keyword);

    // 全部
    binding.allList.removeAllViews();
    int shown = 0;
    for (String pkg : allPackages) if (keyword.isEmpty() || match(pkg, keyword)) { binding.allList.addView(appRow(pkg)); shown++; }
    binding.allHeader.setVisibility(shown == 0 ? View.GONE : View.VISIBLE);
    updateAppEmpty();
    renderedFavVersion = favV;
    renderedConfigVersion = cfgV;
    renderedRecentVersion = recV;
  }

  private boolean match(String pkg, String kw) {
    if (kw.isEmpty()) return true;
    String name = nameOfPkg.get(pkg);
    return pkg.toLowerCase().contains(kw) || (name != null && name.toLowerCase().contains(kw));
  }

  private View appRow(String pkg) {
    ItemCastAppBinding row = ItemCastAppBinding.inflate(getLayoutInflater());
    // 应用名（纯名字，去掉内嵌包名），包名单独一行显示
    String name = nameOfPkg.get(pkg);
    if (name == null || name.isEmpty()) name = cachedRecentNames.get(pkg);
    if (name == null) name = pkg;
    int paren = name.indexOf("  (");
    if (paren > 0) name = name.substring(0, paren);
    row.appName.setText(name);
    row.appPackage.setText(pkg);
    // 配置标记：独立配置橙色 / 设备配置灰色
    boolean hasCfg = AppStore.hasConfig(device.uuid, pkg);
    row.appCfgMark.setText(hasCfg ? R.string.cast_cfg_mark : R.string.cast_dev_cfg_mark);
    row.appCfgMark.setTextColor(getResources().getColor(hasCfg ? R.color.onColor2 : R.color.onCardBackgroundSecond));
    // 收藏标记（使用本次刷新缓存的收藏集合，避免每行重复读取/解析 SharedPreferences）
    row.appFavStar.setVisibility(cachedFavorites.contains(pkg) ? View.VISIBLE : View.GONE);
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
    // 用与 items 顺序一致的 action 列表，避免用数字索引判断（hasCfg 会改变位置）
    List<String> items = new ArrayList<>();
    List<Runnable> actions = new ArrayList<>();
    items.add(fav ? getString(R.string.cast_unfavorite) : getString(R.string.cast_favorite));
    actions.add(() -> {
      AppStore.toggleFavorite(device.uuid, pkg);
      refreshLists(binding.appSearch.getText().toString().trim().toLowerCase());
      Toast.makeText(this, R.string.toast_success, Toast.LENGTH_SHORT).show();
    });
    items.add(getString(R.string.cast_config));
    actions.add(() -> {
      // APP 独立配置：复用设备配置界面（app 模式）
      android.content.Intent intent = new android.content.Intent(this, top.saymzx.easycontrol.app.DeviceDetailActivity.class);
      intent.putExtra("uuid", device.uuid);
      intent.putExtra("configPkg", pkg);
      intent.putExtra("configName", String.valueOf(labelOf(pkg)));
      startActivity(intent);
    });
    if (hasCfg) {
      items.add(getString(R.string.cast_reset_config));
      actions.add(() -> {
        // 还原配置：清空 APP 自己的配置，下次启动用设备默认配置
        AppStore.removeConfig(device.uuid, pkg);
        refreshLists(binding.appSearch.getText().toString().trim().toLowerCase());
        Toast.makeText(this, R.string.toast_success, Toast.LENGTH_SHORT).show();
      });
    }
    items.add(getString(R.string.cast_copy_app_id));
    actions.add(() -> {
      AppData.clipBoard.setPrimaryClip(ClipData.newPlainText(ClipDescription.MIMETYPE_TEXT_PLAIN, pkg));
      Toast.makeText(this, R.string.toast_copy, Toast.LENGTH_SHORT).show();
    });
    items.add(getString(R.string.cast_export_apk));
    actions.add(() -> exportApk(pkg));
    items.add(getString(R.string.cast_install_local));
    actions.add(() -> installApkToLocal(pkg));
    new AlertDialog.Builder(this)
      .setTitle(labelOf(pkg))
      .setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
      .setNegativeButton(android.R.string.cancel, null)
      .show();
  }

  // 导出 APK 到本地：用系统"另存为"(ACTION_CREATE_DOCUMENT)，直接得到可写 Uri，
  // 避免"选目录 + createDocument"在部分 DocumentsProvider 上失败。
  private void exportApk(String pkg) {
    Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType("application/vnd.android.package-archive");
    intent.putExtra(Intent.EXTRA_TITLE, pkg + ".apk"); // 纯包名，避免特殊字符导致创建失败
    try {
      pendingExportPkg = pkg;
      startActivityForResult(intent, REQUEST_EXPORT_APK);
    } catch (Exception e) {
      Toast.makeText(this, R.string.toast_no_file_picker, Toast.LENGTH_SHORT).show();
    }
  }

  // 安装到本机：拉取被控端 APK 到本机缓存，再触发系统安装
  private void installApkToLocal(String pkg) {
    final Dialog loading = ViewTools.createLoading(this).second;
    loading.show();
    java.io.File dir = new java.io.File(getExternalFilesDir(null), "exported");
    if (!dir.exists()) dir.mkdirs();
    final java.io.File apkFile = new java.io.File(dir, pkg + ".apk");
    try {
      AdbTools.pullApk(device, pkg, new java.io.FileOutputStream(apkFile), ok -> {
        loading.cancel();
        if (!ok) {
          Toast.makeText(this, R.string.toast_export_apk_fail, Toast.LENGTH_SHORT).show();
          return;
        }
        installLocalApk(apkFile);
      });
    } catch (Exception e) {
      loading.cancel();
      Toast.makeText(this, R.string.toast_export_apk_fail, Toast.LENGTH_SHORT).show();
    }
  }

  // 触发本机系统安装（通过 FileProvider 分享 APK）；安装结果返回后由 onActivityResult 处理
  private void installLocalApk(java.io.File apkFile) {
    pendingInstallLocalFile = apkFile;
    if (LocalApkInstaller.install(this, apkFile)) {
      Toast.makeText(this, R.string.toast_install_local_started, Toast.LENGTH_SHORT).show();
    } else {
      pendingInstallLocalFile = null;
      Toast.makeText(this, R.string.toast_install_local_fail, Toast.LENGTH_SHORT).show();
    }
  }

  @Override
  protected void onSaveInstanceState(Bundle outState) {
    super.onSaveInstanceState(outState);
    if (pendingInstallLocalFile != null) {
      outState.putString("pending_install_local_file", pendingInstallLocalFile.getAbsolutePath());
    }
  }

  /** 组装本次投屏的临时设备配置并投屏 */
  private void startCast(int mode, String pkg, String appName) {
    // 每次投屏前重新读取设备配置，确保刚修改的分辨率、预检写入结果立即生效
    Device latest = AppData.dbHelper.getByUUID(device.uuid);
    if (latest != null) device = latest;
    // 每次投屏都创建一个独立实例（随机 uuid），同一设备可同时存在多个投屏，互不覆盖
    Device d = device.clone(String.valueOf(java.util.UUID.randomUUID()));
    d.ephemeral = true;
    d.castMode = mode;
    if (mode == CastMode.APP && pkg != null) {
      d.startApp = pkg;
      // 套用 APP 独立配置（完整覆盖设备默认配置）
      AppStore.applyConfig(d, AppStore.getConfig(device.uuid, pkg));
      AppStore.addRecent(device.uuid, pkg, appName == null ? pkg : appName);
    } else {
      d.startApp = "";
    }
    // 每次都新建独立投屏实例，不复用/覆盖已有实例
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

  // 接收导出目录选择：把 APK 拉取到用户选中的目录
  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    // 本机安装结果：只有明确成功才删除暂存的 APK，取消/失败/未回调一律保留
    if (requestCode == LocalApkInstaller.REQUEST_INSTALL_LOCAL) {
      java.io.File file = pendingInstallLocalFile;
      pendingInstallLocalFile = null;
      if (file != null && LocalApkInstaller.isSuccess(resultCode, data)) {
        top.saymzx.easycontrol.app.helper.CacheManager.delete(file);
        Toast.makeText(this, R.string.toast_install_local_cleaned, Toast.LENGTH_SHORT).show();
      } else {
        Toast.makeText(this, R.string.toast_install_local_kept, Toast.LENGTH_SHORT).show();
      }
      return;
    }
    // 从文件选择 APK 安装到目标设备
    if (requestCode == REQUEST_INSTALL_APK) {
      if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
      try {
        java.io.InputStream is = getContentResolver().openInputStream(data.getData());
        installApkStream(is);
      } catch (Exception e) {
        Toast.makeText(this, R.string.toast_install_apk_fail, Toast.LENGTH_SHORT).show();
      }
      return;
    }
    if (requestCode != REQUEST_EXPORT_APK || resultCode != RESULT_OK || data == null || data.getData() == null) return;
    String pkg = pendingExportPkg;
    pendingExportPkg = null;
    if (pkg == null) return;
    // ACTION_CREATE_DOCUMENT 直接返回用户选定位置的可写 Uri，无需 createDocument
    android.net.Uri docUri = data.getData();
    try {
      final Dialog loading = ViewTools.createLoading(this).second;
      loading.show();
      AdbTools.pullApk(device, pkg, getContentResolver().openOutputStream(docUri), ok -> {
        loading.cancel();
        Toast.makeText(this, ok ? R.string.toast_export_apk_success : R.string.toast_export_apk_fail, Toast.LENGTH_SHORT).show();
      });
    } catch (Exception e) {
      Toast.makeText(this, R.string.toast_export_apk_fail, Toast.LENGTH_SHORT).show();
    }
  }

  // 从文件选择 APK
  private void pickApkFile() {
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType("application/vnd.android.package-archive");
    try {
      startActivityForResult(intent, REQUEST_INSTALL_APK);
    } catch (Exception e) {
      Toast.makeText(this, R.string.toast_no_file_picker, Toast.LENGTH_SHORT).show();
    }
  }

  // 从本机已安装应用列表选择，安装到目标设备
  private void showLocalAppPicker() {
    android.content.pm.PackageManager pm = getPackageManager();
    java.util.List<android.content.pm.ApplicationInfo> infos =
      pm.getInstalledApplications(android.content.pm.PackageManager.GET_META_DATA);
    final java.util.List<String> packages = new ArrayList<>();
    final java.util.Map<String, String> labelOfPkg = new java.util.HashMap<>();
    final java.util.Map<String, String> pathOfPkg = new java.util.HashMap<>();
    for (android.content.pm.ApplicationInfo info : infos) {
      if (info.sourceDir == null) continue;
      // 只列用户安装的第三方应用
      if ((info.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0) continue;
      packages.add(info.packageName);
      labelOfPkg.put(info.packageName, String.valueOf(pm.getApplicationLabel(info)));
      pathOfPkg.put(info.packageName, info.sourceDir);
    }
    if (packages.isEmpty()) {
      Toast.makeText(this, R.string.toast_local_apps_empty, Toast.LENGTH_SHORT).show();
      return;
    }
    java.util.Collections.sort(packages, (a, b) -> labelOfPkg.get(a).compareToIgnoreCase(labelOfPkg.get(b)));
    ItemAppListBinding view = ItemAppListBinding.inflate(LayoutInflater.from(this));
    Dialog dialog = ViewTools.createDialog(this, true, view.getRoot());
    final java.util.Map<String, String> labelToPkg = new java.util.HashMap<>();
    ArrayList<String> labels = new ArrayList<>();
    for (String pkg : packages) {
      String text = labelOfPkg.get(pkg) + "  (" + pkg + ")";
      labelToPkg.put(text, pkg);
      labels.add(text);
    }
    final ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels);
    view.appList.setAdapter(adapter);
    view.appSearch.addTextChangedListener(new TextWatcher() {
      public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
      public void afterTextChanged(Editable s) {}
      public void onTextChanged(CharSequence s, int a, int b, int c) {
        String kw = s.toString().trim().toLowerCase();
        labelToPkg.clear();
        ArrayList<String> filtered = new ArrayList<>();
        for (String pkg : packages) {
          String label = labelOfPkg.get(pkg);
          if (kw.isEmpty() || pkg.toLowerCase().contains(kw) || (label != null && label.toLowerCase().contains(kw))) {
            String text = label + "  (" + pkg + ")";
            labelToPkg.put(text, pkg);
            filtered.add(text);
          }
        }
        adapter.clear();
        adapter.addAll(filtered);
        adapter.notifyDataSetChanged();
        view.appEmpty.setVisibility(filtered.isEmpty() ? View.VISIBLE : View.GONE);
      }
    });
    view.appList.setOnItemClickListener((parent, itemView, position, id) -> {
      String pkg = labelToPkg.get((String) parent.getItemAtPosition(position));
      String apkPath = pkg == null ? null : pathOfPkg.get(pkg);
      if (apkPath == null) return;
      dialog.cancel();
      try {
        installApkStream(new java.io.FileInputStream(apkPath));
      } catch (Exception e) {
        Toast.makeText(this, R.string.toast_install_apk_fail, Toast.LENGTH_SHORT).show();
      }
    });
    dialog.show();
  }

  // 用 APK 输入流安装到目标设备
  private void installApkStream(java.io.InputStream is) {
    final Dialog loading = ViewTools.createLoading(this).second;
    loading.show();
    AdbTools.installApk(device, is, ok -> {
      loading.cancel();
      Toast.makeText(this, ok ? R.string.toast_install_apk_success : R.string.toast_install_apk_fail, Toast.LENGTH_SHORT).show();
    });
  }
}
