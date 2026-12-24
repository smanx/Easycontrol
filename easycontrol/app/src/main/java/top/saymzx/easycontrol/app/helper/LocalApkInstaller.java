package top.saymzx.easycontrol.app.helper;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;

import androidx.core.content.FileProvider;

import java.io.File;

/**
 * 本机 APK 安装器封装：使用系统安装器并请求返回安装结果。
 * 只有明确返回安装成功才允许调用方删除暂存 APK；取消/失败/未返回结果一律保留。
 */
public final class LocalApkInstaller {
  public static final int REQUEST_INSTALL_LOCAL = 1004;

  private LocalApkInstaller() {}

  // 调起系统安装界面；返回 false 表示无法发起安装
  public static boolean install(Activity activity, File apkFile) {
    if (activity == null || apkFile == null || !apkFile.exists()) return false;
    try {
      Uri uri = FileProvider.getUriForFile(activity,
        activity.getPackageName() + ".fileprovider", apkFile);
      Intent intent = new Intent(Intent.ACTION_VIEW);
      intent.setDataAndType(uri, "application/vnd.android.package-archive");
      intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
      // 请求系统安装器返回结果（EXTRA_RETURN_RESULT）；注意不能加 FLAG_ACTIVITY_NEW_TASK，
      // 否则 startActivityForResult 无法拿到返回结果。
      intent.putExtra(Intent.EXTRA_RETURN_RESULT, true);
      if (intent.resolveActivity(activity.getPackageManager()) == null) return false;
      activity.startActivityForResult(intent, REQUEST_INSTALL_LOCAL);
      return true;
    } catch (Exception e) {
      return false;
    }
  }

  // 判断系统安装器返回结果是否明确为安装成功
  public static boolean isSuccess(int resultCode, Intent data) {
    if (resultCode != Activity.RESULT_OK) return false;
    if (data != null && data.hasExtra(PackageInstaller.EXTRA_STATUS)) {
      int status = data.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
      return status == PackageInstaller.STATUS_SUCCESS;
    }
    return true;
  }
}
