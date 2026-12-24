package top.saymzx.easycontrol.app.entity;

import android.content.SharedPreferences;

import top.saymzx.easycontrol.app.helper.PerfHudItems;

import java.util.UUID;

public final class Setting {
  private final SharedPreferences sharedPreferences;

  private final SharedPreferences.Editor editor;
  // HUD 开关在解码线程每帧读取，缓存为字段避免每帧访问 SharedPreferences 的锁和 Map
  private volatile boolean perfHudEnabled;

  public String getLocale() {
    return sharedPreferences.getString("locale", "");
  }

  public void setLocale(String value) {
    editor.putString("locale", value);
    editor.commit();
  }

  public boolean getAutoRotate() {
    return sharedPreferences.getBoolean("autoRotate", true);
  }

  public void setAutoRotate(boolean value) {
    editor.putBoolean("autoRotate", value);
    editor.commit();
  }

  // ===== 本机屏幕常亮策略：三种投屏视图各自配置（0=全屏 1=悬浮小窗 2=悬浮按钮）=====
  // 是否常亮：true=一直亮；false=无操作超过超时时间后允许系统锁屏
  public boolean getScreenOn(int mode) {
    return sharedPreferences.getBoolean("screenOn_" + mode, true);
  }

  public void setScreenOn(int mode, boolean value) {
    editor.putBoolean("screenOn_" + mode, value);
    editor.commit();
  }

  // 无操作超时时间（秒）：到时后允许锁屏，默认 300 秒
  public int getScreenOnTimeout(int mode) {
    return sharedPreferences.getInt("screenOnTimeout_" + mode, 300);
  }

  public void setScreenOnTimeout(int mode, int value) {
    editor.putInt("screenOnTimeout_" + mode, value);
    editor.commit();
  }

  // ===== 性能信息 HUD：开关、横竖样式、拖动位置 =====
  public boolean getPerfHudEnabled() {
    return perfHudEnabled;
  }

  public void setPerfHudEnabled(boolean value) {
    perfHudEnabled = value;
    editor.putBoolean("perfHudEnabled", value);
    editor.commit();
  }

  public boolean getPerfHudVertical() {
    return sharedPreferences.getBoolean("perfHudVertical", true);
  }

  // HUD 是否显示标题（如 "FPS:"、"解码 "），默认显示
  public boolean getPerfHudShowTitle() {
    return sharedPreferences.getBoolean("perfHudShowTitle", true);
  }

  public void setPerfHudShowTitle(boolean value) {
    editor.putBoolean("perfHudShowTitle", value);
    editor.commit();
  }

  // HUD 显示的信息项（逗号分隔 id），默认全部显示
  public String getPerfHudItems() {
    return sharedPreferences.getString("perfHudItems", PerfHudItems.DEFAULT);
  }

  public void setPerfHudItems(String value) {
    editor.putString("perfHudItems", value);
    editor.commit();
  }

  public void setPerfHudVertical(boolean value) {
    editor.putBoolean("perfHudVertical", value);
    editor.commit();
  }

  public int getPerfHudX() {
    return sharedPreferences.getInt("perfHudX", 0);
  }

  public void setPerfHudX(int value) {
    editor.putInt("perfHudX", value);
    editor.commit();
  }

  public int getPerfHudY() {
    return sharedPreferences.getInt("perfHudY", 0);
  }

  public void setPerfHudY(int value) {
    editor.putInt("perfHudY", value);
    editor.commit();
  }

  // 横条样式的位置（与竖列分开保存）
  public int getPerfHudHorizontalX() {
    return sharedPreferences.getInt("perfHudHorizontalX", 0);
  }

  public void setPerfHudHorizontalX(int value) {
    editor.putInt("perfHudHorizontalX", value);
    editor.commit();
  }

  public int getPerfHudHorizontalY() {
    return sharedPreferences.getInt("perfHudHorizontalY", 0);
  }

  public void setPerfHudHorizontalY(int value) {
    editor.putInt("perfHudHorizontalY", value);
    editor.commit();
  }

  public String getLocalUUID() {
    if (!sharedPreferences.contains("UUID")) {
      editor.putString("UUID", UUID.randomUUID().toString());
      editor.commit();
    }
    return sharedPreferences.getString("UUID", "");
  }

  public Setting(SharedPreferences sharedPreferences) {
    this.sharedPreferences = sharedPreferences;
    this.editor = sharedPreferences.edit();
    this.perfHudEnabled = sharedPreferences.getBoolean("perfHudEnabled", false);
  }
}
