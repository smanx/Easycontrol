package top.saymzx.easycontrol.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;
import android.widget.ArrayAdapter;

import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import top.saymzx.easycontrol.app.databinding.ActivitySetBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.helper.MyBroadcastReceiver;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.helper.PerfHudItems;

public class SetActivity extends Activity {
  private static final int REQUEST_IMPORT_FILE = 1;
  private static final int REQUEST_EXPORT_FILE = 2;
  private ActivitySetBinding activitySetBinding;
  // 待导出的 JSON（用户选好保存位置后写入）
  private String pendingExportJson = null;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setStatusAndNavBar(this);
    ViewTools.setLocale(this);
    activitySetBinding = ActivitySetBinding.inflate(this.getLayoutInflater());
    setContentView(activitySetBinding.getRoot());
    // 设置页面
    drawUi();
    setButtonListener();
  }

  // 设置默认值
  private void drawUi() {
    // 设备列表导入导出：合并为一项，点击弹框列出四种操作
    activitySetBinding.setBackup.addView(ViewTools.createTextCard(this, getString(R.string.set_backup_title), () -> showBackupMenu()).getRoot());
    // 其他
    activitySetBinding.setOther.addView(ViewTools.createTextCard(this, getString(R.string.set_other_ip), () -> startActivity(new Intent(this, IpActivity.class))).getRoot());
    activitySetBinding.setOther.addView(ViewTools.createTextCard(this, getString(R.string.set_other_locale), () -> {
      AppData.setting.setLocale(AppData.setting.getLocale().equals("en") ? "zh" : "en");
      Toast.makeText(this, getString(R.string.toast_change_locale), Toast.LENGTH_SHORT).show();
    }).getRoot());
    // 性能信息 HUD（单独成块）：开关 + 横竖样式 + 选择显示的信息
    activitySetBinding.setHud.addView(ViewTools.createSwitchCard(this, getString(R.string.set_perf_hud), getString(R.string.set_perf_hud_detail), AppData.setting.getPerfHudEnabled(), isChecked -> AppData.setting.setPerfHudEnabled(isChecked)).getRoot());
    activitySetBinding.setHud.addView(ViewTools.createSwitchCard(this, getString(R.string.set_perf_hud_show_title), getString(R.string.set_perf_hud_show_title_detail), AppData.setting.getPerfHudShowTitle(), isChecked -> AppData.setting.setPerfHudShowTitle(isChecked)).getRoot());
    String[] hudStyles = {getString(R.string.set_perf_hud_vertical), getString(R.string.set_perf_hud_horizontal)};
    ArrayAdapter<String> hudStyleAdapter = new ArrayAdapter<>(AppData.applicationContext, R.layout.item_spinner_item, hudStyles);
    String hudStyleNow = AppData.setting.getPerfHudVertical() ? hudStyles[0] : hudStyles[1];
    activitySetBinding.setHud.addView(ViewTools.createSpinnerCard(this, getString(R.string.set_perf_hud_style), getString(R.string.set_perf_hud_style_detail), hudStyleNow, hudStyleAdapter, str -> AppData.setting.setPerfHudVertical(hudStyles[0].equals(str))).getRoot());
    // HUD 显示内容：多选弹窗
    activitySetBinding.setHud.addView(ViewTools.createTextCard(this, getString(R.string.set_perf_hud_items), () -> showHudItemsDialog()).getRoot());
    // 关于
    activitySetBinding.setAbout.addView(ViewTools.createTextCard(this, getString(R.string.set_about_website), () -> PublicTools.startUrl(this, "https://gitee.com/mingzhixianweb/easycontrol")).getRoot());
    activitySetBinding.setAbout.addView(ViewTools.createTextCard(this, getString(R.string.set_about_privacy), () -> PublicTools.startUrl(this, "https://gitee.com/mingzhixianweb/easycontrol/blob/master/PRIVACY.md")).getRoot());
    activitySetBinding.setAbout.addView(ViewTools.createTextCard(this, getString(R.string.set_about_version) + BuildConfig.VERSION_NAME, () -> PublicTools.startUrl(this, "https://gitee.com/mingzhixianweb/easycontrol/releases/latest")).getRoot());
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
