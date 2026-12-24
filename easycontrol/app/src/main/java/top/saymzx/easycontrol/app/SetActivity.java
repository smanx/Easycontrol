package top.saymzx.easycontrol.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.text.TextWatcher;
import android.text.Editable;

import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import top.saymzx.easycontrol.app.databinding.ActivitySetBinding;
import top.saymzx.easycontrol.app.databinding.DialogCacheManagerBinding;
import top.saymzx.easycontrol.app.databinding.ItemCacheApkBinding;
import top.saymzx.easycontrol.app.databinding.ItemSettingRowBinding;
import android.widget.Switch;
import android.widget.Spinner;
import android.widget.ImageView;
import android.view.View;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.MyInterface;
import top.saymzx.easycontrol.app.helper.MyBroadcastReceiver;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.helper.CacheManager;
import top.saymzx.easycontrol.app.helper.LocalApkInstaller;
import top.saymzx.easycontrol.app.helper.PerfHudItems;

public class SetActivity extends Activity {
  private static final int REQUEST_IMPORT_FILE = 1;
  private static final int REQUEST_EXPORT_FILE = 2;
  private ActivitySetBinding activitySetBinding;
  // 待导出的 JSON（用户选好保存位置后写入）
  private String pendingExportJson = null;
  // 缓存列表弹窗
  private AlertDialog cacheDialog = null;
  private DialogCacheManagerBinding cacheBinding = null;
  // 从缓存列表发起的本机安装：安装成功才删除该 APK，取消/失败保留
  private java.io.File pendingInstallLocalFile = null;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setStatusAndNavBar(this);
    ViewTools.setLocale(this);
    activitySetBinding = ActivitySetBinding.inflate(this.getLayoutInflater());
    setContentView(activitySetBinding.getRoot());
    if (savedInstanceState != null) {
      String pendingPath = savedInstanceState.getString("pending_install_local_file");
      if (pendingPath != null) pendingInstallLocalFile = new java.io.File(pendingPath);
    }
    // 设置页面
    drawUi();
    setButtonListener();
  }

  // 设置默认值
  private void drawUi() {
    // 设备列表导入导出
    addRow(activitySetBinding.setBackup, R.drawable.link,
      R.color.color1, R.color.onColor1, getString(R.string.set_backup_title), null, null,
      v -> showBackupMenu());
    // 其他
    addRow(activitySetBinding.setOther, R.drawable.wifi,
      R.color.color5, R.color.onColor5, getString(R.string.set_other_ip), null, null,
      v -> startActivity(new Intent(this, IpActivity.class)));
    addRow(activitySetBinding.setOther, R.drawable.refresh,
      R.color.color3, R.color.onColor3, getString(R.string.set_other_locale), null, null,
      v -> {
        AppData.setting.setLocale(AppData.setting.getLocale().equals("en") ? "zh" : "en");
        Toast.makeText(this, getString(R.string.toast_change_locale), Toast.LENGTH_SHORT).show();
        recreate(); // 立即重建当前界面应用新语言，无需重启 APP
      });
    // 检测并清理本机缓存（主要是“安装到本机”暂存的 APK）
    addRow(activitySetBinding.setOther, R.drawable.ashbin,
      R.color.color4, R.color.onColor4, getString(R.string.set_cache_title), getString(R.string.set_cache_detail), null,
      v -> showCacheDialog());
    // 性能信息 HUD
    addSwitchRow(activitySetBinding.setHud, R.drawable.bars,
      getString(R.string.set_perf_hud), getString(R.string.set_perf_hud_detail),
      AppData.setting.getPerfHudEnabled(), val -> AppData.setting.setPerfHudEnabled(val));
    addSwitchRow(activitySetBinding.setHud, R.drawable.bars,
      getString(R.string.set_perf_hud_show_title), getString(R.string.set_perf_hud_show_title_detail),
      AppData.setting.getPerfHudShowTitle(), val -> AppData.setting.setPerfHudShowTitle(val));
    String[] hudStyles = {getString(R.string.set_perf_hud_vertical), getString(R.string.set_perf_hud_horizontal)};
    ArrayAdapter<String> hudStyleAdapter = new ArrayAdapter<>(AppData.applicationContext, R.layout.item_spinner_item, hudStyles);
    String hudStyleNow = AppData.setting.getPerfHudVertical() ? hudStyles[0] : hudStyles[1];
    addSpinnerRow(activitySetBinding.setHud, R.drawable.bars,
      getString(R.string.set_perf_hud_style), getString(R.string.set_perf_hud_style_detail),
      hudStyleNow, hudStyleAdapter, str -> AppData.setting.setPerfHudVertical(hudStyles[0].equals(str)));
    addRow(activitySetBinding.setHud, R.drawable.bars,
      R.color.color7, R.color.onColor7, getString(R.string.set_perf_hud_items), null, null,
      v -> showHudItemsDialog());
    // 本机屏幕常亮：三种投屏视图各自配置
    drawScreenOnSettings();
    // 关于
    addRow(activitySetBinding.setAbout, R.drawable.dir_floder,
      R.color.color2, R.color.onColor2, getString(R.string.set_about_website), null, null,
      v -> PublicTools.startUrl(this, "https://github.com/smanx/Easycontrol"));
    addRow(activitySetBinding.setAbout, R.drawable.refresh,
      R.color.color6, R.color.onColor6, getString(R.string.set_about_version) + BuildConfig.VERSION_NAME, null, null,
      v -> checkForUpdate());
  }

  // 检查更新：后台请求 GitHub Releases Latest，发现新版本弹框让用户选择下载或取消
  private void checkForUpdate() {
    Toast.makeText(this, R.string.update_checking, Toast.LENGTH_SHORT).show();
    new Thread(() -> {
      String latest = null;
      try {
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) new java.net.URL(
          "https://api.github.com/repos/smanx/Easycontrol/releases/latest").openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setRequestProperty("User-Agent", "Easycontrol");
        int code = conn.getResponseCode();
        if (code == 200) {
          java.io.InputStream is = conn.getInputStream();
          java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
          byte[] buf = new byte[4096];
          int n;
          while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
          is.close();
          String json = new String(bos.toByteArray(), "UTF-8");
          // 轻量解析 tag_name（无需 Gson）：找 "tag_name": "..." 的值
          int idx = json.indexOf("\"tag_name\"");
          if (idx >= 0) {
            int colon = json.indexOf(':', idx + "\"tag_name\"".length());
            if (colon >= 0) {
              int q1 = json.indexOf('"', colon + 1);
              if (q1 >= 0) {
                int q2 = json.indexOf('"', q1 + 1);
                if (q2 > q1) latest = json.substring(q1 + 1, q2);
              }
            }
          }
        }
        conn.disconnect();
      } catch (Exception ignored) {
      }
      final String latestTag = latest;
      runOnUiThread(() -> {
        if (latestTag == null) {
          Toast.makeText(this, R.string.update_fail, Toast.LENGTH_SHORT).show();
          return;
        }
        String newest = latestTag.startsWith("v") ? latestTag.substring(1) : latestTag;
        String current = BuildConfig.VERSION_NAME;
        if (newest.equals(current)) {
          Toast.makeText(this, R.string.update_latest, Toast.LENGTH_SHORT).show();
          return;
        }
        new AlertDialog.Builder(this)
          .setTitle(R.string.update_found_title)
          .setMessage(getString(R.string.update_found_message, current, newest))
          .setPositiveButton(R.string.update_download, (d, w) ->
            PublicTools.startUrl(this, "https://github.com/smanx/Easycontrol/releases/latest"))
          .setNegativeButton(android.R.string.cancel, null)
          .show();
      });
    }, "check-update").start();
  }

  // 本机屏幕常亮：三种模式各自一个"保持常亮"开关 + 超时输入行
  private void drawScreenOnSettings() {
    int[] modes = {0, 1, 2};
    int[] titles = {R.string.set_screen_on_full, R.string.set_screen_on_small, R.string.set_screen_on_mini};
    int[] icons = {R.drawable.expand, R.drawable.window_restore, R.drawable.o};
    int[] bgs = {R.color.color1, R.color.color5, R.color.color7};
    int[] ons = {R.color.onColor1, R.color.onColor5, R.color.onColor7};
    for (int i = 0; i < modes.length; i++) {
      final int mode = modes[i];
      Switch sw = new Switch(this);
      sw.setChecked(AppData.setting.getScreenOn(mode));
      sw.setThumbTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(R.color.button)));
      sw.setTrackTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(R.color.button)));
      addRow(activitySetBinding.setScreenOn, icons[i], bgs[i], ons[i],
        getString(titles[i]), getString(R.string.set_screen_on_keep), sw, v -> sw.setChecked(!sw.isChecked()));

      // 超时输入行（关闭常亮时才有意义）
      EditText et = new EditText(this);
      et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
      et.setText(String.valueOf(AppData.setting.getScreenOnTimeout(mode)));
      et.setTextColor(getResources().getColor(R.color.onCardBackground));
      et.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14);
      et.setSingleLine(true);
      int pad = PublicTools.dp2px(6f);
      et.setPadding(pad, pad, pad, pad);
      et.setLayoutParams(new android.view.ViewGroup.LayoutParams(PublicTools.dp2px(90f),
        android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
      et.addTextChangedListener(new TextWatcher() {
        public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
        public void afterTextChanged(Editable s) {}
        public void onTextChanged(CharSequence s, int a, int b, int c) {
          try {
            int v = Integer.parseInt(s.toString());
            if (v >= 10) AppData.setting.setScreenOnTimeout(mode, v);
          } catch (Exception ignored) {
          }
        }
      });
      View timeoutRow = addRow(activitySetBinding.setScreenOn, icons[i], bgs[i], ons[i],
        getString(R.string.set_screen_on_timeout), getString(R.string.set_screen_on_timeout_hint), et, v -> et.requestFocus());
      // 互斥：开启"保持常亮"时隐藏超时行，关闭时显示
      timeoutRow.setVisibility(AppData.setting.getScreenOn(mode) ? View.GONE : View.VISIBLE);
      sw.setOnCheckedChangeListener((b, v) -> {
        AppData.setting.setScreenOn(mode, v);
        timeoutRow.setVisibility(v ? View.GONE : View.VISIBLE);
      });
    }
  }

  // 通用设置行：左侧图标 + 标题/说明 + 右侧控件；点击整行触发
  private View addRow(android.view.ViewGroup parent, int iconRes, int bgColor, int onColor,
                      String title, String detail, View control, View.OnClickListener click) {
    ItemSettingRowBinding row = ItemSettingRowBinding.inflate(getLayoutInflater());
    row.rowIcon.setImageResource(iconRes);
    row.rowIconBg.setBackgroundTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(bgColor)));
    row.rowIcon.setImageTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(onColor)));
    row.rowTitle.setText(title);
    if (detail == null || detail.isEmpty()) row.rowDetail.setVisibility(View.GONE);
    else { row.rowDetail.setText(detail); row.rowDetail.setVisibility(View.VISIBLE); }
    if (control != null) {
      if (control.getParent() != null) ((android.view.ViewGroup) control.getParent()).removeView(control);
      row.rowControl.addView(control);
    } else {
      ImageView arrow = new ImageView(this);
      arrow.setImageResource(R.drawable.chevron_right);
      arrow.setImageTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(R.color.onCardBackgroundSecond)));
      int size = PublicTools.dp2px(18f);
      arrow.setLayoutParams(new android.view.ViewGroup.LayoutParams(size, size));
      row.rowControl.addView(arrow);
    }
    row.rowRoot.setOnClickListener(click);
    android.view.View rowRoot = row.getRoot();
    if (rowRoot.getParent() != null) ((android.view.ViewGroup) rowRoot.getParent()).removeView(rowRoot);
    parent.addView(rowRoot);
    return row.getRoot();
  }

  private View addSwitchRow(android.view.ViewGroup parent, int iconRes, String title, String detail,
                            boolean checked, MyInterface.MyFunctionBoolean listener) {
    Switch sw = new Switch(this);
    sw.setChecked(checked);
    sw.setThumbTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(R.color.button)));
    sw.setTrackTintList(android.content.res.ColorStateList.valueOf(getResources().getColor(R.color.button)));
    sw.setOnCheckedChangeListener((b, v) -> listener.run(v));
    // 开关自己消费点击，避免整行点击冲突
    View row = addRow(parent, iconRes, R.color.color5, R.color.onColor5, title, detail, sw, v -> sw.setChecked(!sw.isChecked()));
    return row;
  }

  private View addSpinnerRow(android.view.ViewGroup parent, int iconRes, String title, String detail,
                             String current, ArrayAdapter<String> adapter, MyInterface.MyFunctionString listener) {
    Spinner sp = new Spinner(this);
    sp.setAdapter(adapter);
    sp.setSelection(adapter.getPosition(current));
    sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
      public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
        listener.run(sp.getSelectedItem().toString());
      }
      public void onNothingSelected(android.widget.AdapterView<?> p) {}
    });
    return addRow(parent, iconRes, R.color.color7, R.color.onColor7, title, detail, sp, v -> sp.performClick());
  }

  // HUD 显示信息项多选弹窗
  private void showHudItemsDialog() {
    boolean[] checked = PerfHudItems.checked(AppData.setting.getPerfHudItems());
    CharSequence[] labels = new CharSequence[PerfHudItems.LABELS.length];
    for (int i = 0; i < labels.length; i++) labels[i] = getString(PerfHudItems.LABELS[i]);
    new AlertDialog.Builder(this)
      .setTitle(R.string.set_perf_hud_items)
      .setMultiChoiceItems(labels, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
      .setPositiveButton(android.R.string.ok, (dialog, which) -> AppData.setting.setPerfHudItems(PerfHudItems.toCsv(checked)))
      .setNegativeButton(android.R.string.cancel, null)
      .show();
  }

  // 分析本机缓存大小与来源，并支持一键清除
  private void showCacheDialog() {
    final Dialog loading = ViewTools.createLoading(this).second;
    loading.show();
    new Thread(() -> {
      final CacheManager.CacheStats stats = CacheManager.scan(this.getApplicationContext());
      runOnUiThread(() -> {
        loading.cancel();
        if (isFinishing() || isDestroyed()) return;
        showCacheResultDialog(stats);
      });
    }, "cache-scan").start();
  }

  private void showCacheResultDialog(CacheManager.CacheStats stats) {
    cacheBinding = DialogCacheManagerBinding.inflate(getLayoutInflater());
    renderCacheDialog(stats);
    cacheDialog = new AlertDialog.Builder(this)
      .setTitle(R.string.cache_dialog_title)
      .setView(cacheBinding.getRoot())
      .setPositiveButton(R.string.cache_dialog_clear, (d, w) -> clearCache())
      .setNegativeButton(android.R.string.cancel, null)
      .setOnDismissListener(d -> {
        cacheDialog = null;
        cacheBinding = null;
      })
      .create();
    cacheDialog.show();
  }

  // 渲染缓存弹窗：APK 暂存列表支持单条安装/删除，其他缓存显示汇总
  private void renderCacheDialog(CacheManager.CacheStats stats) {
    if (cacheBinding == null) return;
    cacheBinding.cacheTotal.setText(getString(R.string.cache_total,
      CacheManager.formatSize(stats.totalBytes())));
    cacheBinding.cacheApkHeader.setText(getString(R.string.cache_apk_section,
      CacheManager.formatSize(stats.exportedApkBytes), stats.exportedApkCount));
    cacheBinding.cacheApkList.removeAllViews();
    if (stats.exportedApkFiles.isEmpty()) {
      cacheBinding.cacheApkEmpty.setVisibility(View.VISIBLE);
    } else {
      cacheBinding.cacheApkEmpty.setVisibility(View.GONE);
      for (java.io.File file : stats.exportedApkFiles) {
        ItemCacheApkBinding row = ItemCacheApkBinding.inflate(getLayoutInflater(),
          cacheBinding.cacheApkList, false);
        row.apkName.setText(resolveApkLabel(file));
        row.apkDetail.setText(file.getName() + " · " + CacheManager.formatSize(CacheManager.sizeOf(file)));
        row.getRoot().setOnClickListener(v -> installCachedApk(file));
        row.buttonInstall.setOnClickListener(v -> installCachedApk(file));
        row.buttonDelete.setOnClickListener(v -> deleteCachedApk(file));
        cacheBinding.cacheApkList.addView(row.getRoot());
      }
    }
    cacheBinding.cacheOther.setText(
      getString(R.string.cache_internal_item, CacheManager.formatSize(stats.internalCacheBytes)) + "\n"
        + getString(R.string.cache_external_item, CacheManager.formatSize(stats.externalCacheBytes)) + "\n"
        + getString(R.string.cache_transfer_item));
    cacheBinding.cacheHint.setText(R.string.cache_hint);
  }

  // 缓存 APK 显示应用名（文件名格式：包名.apk），失败时退回包名
  private String resolveApkLabel(java.io.File file) {
    String name = file.getName();
    String pkg = name.endsWith(".apk") ? name.substring(0, name.length() - 4) : name;
    try {
      android.content.pm.ApplicationInfo info = getPackageManager().getApplicationInfo(pkg, 0);
      CharSequence label = getPackageManager().getApplicationLabel(info);
      if (label != null && label.length() > 0) return label.toString();
    } catch (Exception ignored) {
    }
    return pkg;
  }

  // 从缓存列表重新发起本机安装
  private void installCachedApk(java.io.File file) {
    if (file == null || !file.exists()) {
      Toast.makeText(this, R.string.cache_apk_install_missing, Toast.LENGTH_SHORT).show();
      refreshCacheDialog();
      return;
    }
    pendingInstallLocalFile = file;
    if (LocalApkInstaller.install(this, file)) {
      Toast.makeText(this, R.string.toast_install_local_started, Toast.LENGTH_SHORT).show();
    } else {
      pendingInstallLocalFile = null;
      Toast.makeText(this, R.string.toast_install_local_fail, Toast.LENGTH_SHORT).show();
    }
  }

  // 单独删除一个缓存 APK
  private void deleteCachedApk(java.io.File file) {
    if (file == null) return;
    final String fileName = file.getName();
    new Thread(() -> {
      final boolean ok = CacheManager.delete(file);
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        Toast.makeText(this, ok ? getString(R.string.cache_apk_deleted, fileName)
          : getString(R.string.cache_apk_delete_fail), Toast.LENGTH_SHORT).show();
        if (ok) refreshCacheDialog();
      });
    }, "cache-delete").start();
  }

  // 重新扫描并刷新当前缓存列表弹窗
  private void refreshCacheDialog() {
    if (cacheDialog == null || !cacheDialog.isShowing()) return;
    new Thread(() -> {
      final CacheManager.CacheStats stats = CacheManager.scan(this.getApplicationContext());
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        if (cacheDialog != null && cacheDialog.isShowing()) renderCacheDialog(stats);
      });
    }, "cache-refresh").start();
  }

  private void clearCache() {
    new Thread(() -> {
      final long cleared = CacheManager.clear(this.getApplicationContext());
      runOnUiThread(() -> {
        if (isFinishing() || isDestroyed()) return;
        if (cleared > 0) {
          Toast.makeText(this, getString(R.string.cache_clear_success,
            CacheManager.formatSize(cleared)), Toast.LENGTH_SHORT).show();
        } else {
          Toast.makeText(this, R.string.cache_clear_nothing, Toast.LENGTH_SHORT).show();
        }
      });
    }, "cache-clear").start();
  }

  @Override
  protected void onSaveInstanceState(Bundle outState) {
    super.onSaveInstanceState(outState);
    if (pendingInstallLocalFile != null) {
      outState.putString("pending_install_local_file", pendingInstallLocalFile.getAbsolutePath());
    }
  }

  // 设置按钮监听
  private void setButtonListener() {
    activitySetBinding.backButton.setOnClickListener(v -> finish());
  }

  // ===== 导出：生成 JSON（后台）=====
  private String buildExportJson() {
    try {
      return AppData.dbHelper.exportDevicesJson();
    } catch (Exception e) {
      return null;
    }
  }

  private String fileName() {
    String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
    return "easycontrol_devices_" + ts + ".json";
  }

  // 导出到文件：先生成 JSON，再让用户选择保存目录和文件名（ACTION_CREATE_DOCUMENT），选定后写入
  private void exportToFile() {
    new Thread(() -> {
      final String json = buildExportJson();
      if (json == null) {
        runOnUiThread(() -> Toast.makeText(this, R.string.backup_export_fail, Toast.LENGTH_SHORT).show());
        return;
      }
      pendingExportJson = json;
      runOnUiThread(() -> {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.setType("application/json");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_TITLE, fileName());
        try {
          startActivityForResult(intent, REQUEST_EXPORT_FILE);
        } catch (Exception e) {
          pendingExportJson = null;
          Toast.makeText(this, R.string.backup_export_fail, Toast.LENGTH_SHORT).show();
        }
      });
    }, "backup-export").start();
  }

  // 把 JSON 写入用户选定的 URI
  private boolean writeToUri(Uri uri, String json) {
    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
      if (os == null) return false;
      os.write(json.getBytes("UTF-8"));
      os.flush();
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  // 复制到剪贴板
  private void exportToClipboard() {
    new Thread(() -> {
      final String json = buildExportJson();
      if (json == null) {
        runOnUiThread(() -> Toast.makeText(this, R.string.backup_export_fail, Toast.LENGTH_SHORT).show());
        return;
      }
      runOnUiThread(() -> {
        AppData.clipBoard.setPrimaryClip(android.content.ClipData.newPlainText("easycontrol_devices", json));
        Toast.makeText(this, R.string.backup_export_success_clipboard, Toast.LENGTH_SHORT).show();
      });
    }, "backup-clip-out").start();
  }

  // 从文件导入
  private void importFromFile() {
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.setType("*/*");
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    try {
      startActivityForResult(intent, REQUEST_IMPORT_FILE);
    } catch (Exception ignored) {
    }
  }

  // 从剪贴板导入
  private void importFromClipboard() {
    android.content.ClipData clip = AppData.clipBoard.getPrimaryClip();
    if (clip == null || clip.getItemCount() == 0) {
      Toast.makeText(this, R.string.backup_clipboard_empty, Toast.LENGTH_SHORT).show();
      return;
    }
    CharSequence text = clip.getItemAt(0).getText();
    if (text == null || text.toString().trim().isEmpty()) {
      Toast.makeText(this, R.string.backup_clipboard_empty, Toast.LENGTH_SHORT).show();
      return;
    }
    askImportMode(text.toString());
  }

  // 弹框选覆盖/合并
  private void askImportMode(final String json) {
    new AlertDialog.Builder(this)
      .setTitle(R.string.backup_import_title)
      .setMessage(R.string.backup_import_message)
      .setCancelable(true)
      .setPositiveButton(R.string.backup_overwrite, (d, w) -> doImport(json, true))
      .setNegativeButton(R.string.backup_merge, (d, w) -> doImport(json, false))
      .setNeutralButton(android.R.string.cancel, null)
      .show();
  }

  // 执行导入（后台）
  private void doImport(final String json, final boolean overwrite) {
    new Thread(() -> {
      int count;
      try {
        count = AppData.dbHelper.importDevicesJson(json, overwrite);
      } catch (Exception e) {
        count = -1;
      }
      final int result = count;
      runOnUiThread(() -> {
        if (result < 0) Toast.makeText(this, R.string.backup_import_fail, Toast.LENGTH_LONG).show();
        else {
          Toast.makeText(this, getString(R.string.backup_import_success, result), Toast.LENGTH_SHORT).show();
          // 通知 MainActivity 刷新设备列表
          sendBroadcast(new Intent(MyBroadcastReceiver.ACTION_UPDATE_DEVICE_LIST));
        }
      });
    }, "backup-import").start();
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    // 缓存列表 / 安装到本机：只有明确安装成功才删除暂存 APK，取消/失败/未回调一律保留
    if (requestCode == LocalApkInstaller.REQUEST_INSTALL_LOCAL) {
      java.io.File file = pendingInstallLocalFile;
      pendingInstallLocalFile = null;
      if (file != null && LocalApkInstaller.isSuccess(resultCode, data)) {
        CacheManager.delete(file);
        Toast.makeText(this, R.string.toast_install_local_cleaned, Toast.LENGTH_SHORT).show();
        refreshCacheDialog();
      } else {
        Toast.makeText(this, R.string.toast_install_local_kept, Toast.LENGTH_SHORT).show();
      }
      return;
    }
    if (requestCode == REQUEST_EXPORT_FILE) {
      if (resultCode == RESULT_OK && data != null && data.getData() != null && pendingExportJson != null) {
        Uri uri = data.getData();
        final String json = pendingExportJson;
        pendingExportJson = null;
        new Thread(() -> {
          final boolean ok = writeToUri(uri, json);
          runOnUiThread(() -> Toast.makeText(this,
            ok ? R.string.backup_export_success_file : R.string.backup_export_fail,
            Toast.LENGTH_LONG).show());
        }, "backup-file-out").start();
      } else {
        pendingExportJson = null;
      }
      return;
    }
    if (requestCode == REQUEST_IMPORT_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
      Uri uri = data.getData();
      new Thread(() -> {
        String json = null;
        try (InputStream is = getContentResolver().openInputStream(uri)) {
          if (is != null) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            json = new String(bos.toByteArray(), "UTF-8");
          }
        } catch (Exception ignored) {
        }
        final String result = json;
        runOnUiThread(() -> {
          if (result == null || result.trim().isEmpty())
            Toast.makeText(this, R.string.backup_import_fail, Toast.LENGTH_LONG).show();
          else askImportMode(result);
        });
      }, "backup-file-in").start();
    }
  }

  // 点击"设备列表"卡片：弹框列出四种导入导出操作
  private void showBackupMenu() {
    final String[] items = {
      getString(R.string.set_backup_export_file),
      getString(R.string.set_backup_import_file),
      getString(R.string.set_backup_export_clipboard),
      getString(R.string.set_backup_import_clipboard)
    };
    new AlertDialog.Builder(this)
      .setTitle(R.string.set_backup_title)
      .setItems(items, (d, which) -> {
        switch (which) {
          case 0: exportToFile(); break;
          case 1: importFromFile(); break;
          case 2: exportToClipboard(); break;
          case 3: importFromClipboard(); break;
        }
      })
      .setNegativeButton(android.R.string.cancel, null)
      .show();
  }
}
