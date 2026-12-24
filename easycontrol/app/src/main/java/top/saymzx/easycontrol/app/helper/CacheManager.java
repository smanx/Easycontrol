package top.saymzx.easycontrol.app.helper;

import android.content.Context;

import java.io.File;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 本机缓存分析与清理。
 * 目前应用产生的缓存来源：
 * 1) 安装到本机时从被控端拉取并暂存在 Android/data/<pkg>/files/exported 下的 APK；
 * 2) 应用内部 cache 目录（系统/运行时缓存，如 ART 编译产物）；
 * 3) 应用外部 cache 目录。
 * 投屏（scrcpy 流）和文件推送/拉取走流式传输，不在本机落盘形成持久缓存。
 */
public final class CacheManager {
  private CacheManager() {}

  public static final class CacheStats {
    public long exportedApkBytes = 0;
    public int exportedApkCount = 0;
    public final List<File> exportedApkFiles = new ArrayList<>();
    public long internalCacheBytes = 0;
    public long externalCacheBytes = 0;

    public long totalBytes() {
      return exportedApkBytes + internalCacheBytes + externalCacheBytes;
    }
  }

  // “安装到本机”拉取 APK 的暂存目录（应用外部私有目录，无需存储权限）
  public static File getExportedApkDir(Context context) {
    File externalFilesDir = context.getExternalFilesDir(null);
    if (externalFilesDir == null) return null;
    return new File(externalFilesDir, "exported");
  }

  public static CacheStats scan(Context context) {
    CacheStats stats = new CacheStats();
    File exportedDir = getExportedApkDir(context);
    if (exportedDir != null && exportedDir.exists()) {
      File[] files = exportedDir.listFiles();
      if (files != null) {
        for (File f : files) {
          if (f.isFile()) {
            stats.exportedApkBytes += f.length();
            stats.exportedApkFiles.add(f);
          } else {
            long size = dirSize(f);
            stats.exportedApkBytes += size;
            stats.exportedApkFiles.add(f);
          }
          stats.exportedApkCount++;
        }
      }
    }
    stats.internalCacheBytes = dirSize(context.getCacheDir());
    stats.externalCacheBytes = dirSize(context.getExternalCacheDir());
    Collections.sort(stats.exportedApkFiles, (a, b) -> Long.compare(sizeOf(b), sizeOf(a)));
    return stats;
  }

  // 删除单个文件/目录
  public static boolean delete(File file) {
    if (file == null || !file.exists()) return false;
    try {
      deleteRecursively(file);
      return !file.exists();
    } catch (Exception e) {
      return false;
    }
  }

  // 一键清理全部缓存，返回清理前扫描到的缓存总大小
  public static long clear(Context context) {
    CacheStats before = scan(context);
    deleteChildren(getExportedApkDir(context));
    deleteChildren(context.getCacheDir());
    deleteChildren(context.getExternalCacheDir());
    return before.totalBytes();
  }

  public static long sizeOf(File file) {
    if (file == null) return 0;
    if (file.isFile()) return file.length();
    return dirSize(file);
  }

  private static long dirSize(File dir) {
    if (dir == null || !dir.exists()) return 0;
    if (dir.isFile()) return dir.length();
    long total = 0;
    File[] files = dir.listFiles();
    if (files != null) {
      for (File f : files) total += dirSize(f);
    }
    return total;
  }

  private static void deleteChildren(File dir) {
    if (dir == null || !dir.exists() || !dir.isDirectory()) return;
    File[] files = dir.listFiles();
    if (files == null) return;
    for (File f : files) deleteRecursively(f);
  }

  private static void deleteRecursively(File file) {
    if (file == null || !file.exists()) return;
    if (file.isDirectory()) {
      File[] files = file.listFiles();
      if (files != null) {
        for (File f : files) deleteRecursively(f);
      }
    }
    //noinspection ResultOfMethodCallIgnored
    file.delete();
  }

  public static String formatSize(long bytes) {
    if (bytes < 1024) return bytes + " B";
    double value = bytes;
    String[] units = {"KB", "MB", "GB", "TB"};
    int unitIndex = -1;
    do {
      value /= 1024d;
      unitIndex++;
    } while (value >= 1024d && unitIndex < units.length - 1);
    return new DecimalFormat("0.##", new java.text.DecimalFormatSymbols(Locale.US)).format(value)
      + " " + units[unitIndex];
  }
}
