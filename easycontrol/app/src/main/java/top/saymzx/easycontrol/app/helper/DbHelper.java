package top.saymzx.easycontrol.app.helper;

import android.annotation.SuppressLint;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;

import top.saymzx.easycontrol.app.entity.Device;

public class DbHelper extends SQLiteOpenHelper {

  private static final String dataBaseName = "app.db";
  // 升到 35：新增悬浮按钮横向位置 miniX（支持任意位置拖动）
  // 升到 34：移除分辨率预检标记 resolutionChecked（改用分辨率宽高是否已填写判断）
  // 升到 33：分辨率开关移除，宽高均填写才自动生效；旧版未启用自定义分辨率的设备清空宽高
  // 升到 32：新增分辨率预检已决策标记 resolutionChecked（下次投屏跳过预检弹窗）
  // 升到 31：新增连接后/断开后 ADB 操作字段（亮屏/熄屏/锁屏/解锁 + 连接后延迟）
  // 升到 36：新增码流最大宽度 streamMaxWidth（独立限制视频码流分辨率长边）
  private static final int version = 36;
  private final String tableName = "DevicesDb";

  public DbHelper(Context context) {
    super(context, dataBaseName, null, version);
  }

  @Override
  public void onCreate(SQLiteDatabase db) {
    StringBuilder stringBuilder = new StringBuilder();
    stringBuilder.append("CREATE TABLE " + tableName + " (");
    stringBuilder.append("uuid text PRIMARY KEY,");
    stringBuilder.append("type integer,");
    stringBuilder.append("name text,");
    stringBuilder.append("address text,");
    stringBuilder.append("startApp text,");
    stringBuilder.append("ppi integer,");
    stringBuilder.append("adbPort integer,");
    stringBuilder.append("serverPort integer,");
    stringBuilder.append("listenClip integer,");
    stringBuilder.append("isAudio integer,");
    stringBuilder.append("maxSize integer,");
    stringBuilder.append("streamMaxWidth integer,");
    stringBuilder.append("maxFps integer,");
    stringBuilder.append("maxVideoBit integer,");
    stringBuilder.append("useH265 integer,");
    stringBuilder.append("connectOnStart integer,");
    stringBuilder.append("customResolutionOnConnect integer,");
    stringBuilder.append("wakeOnConnect integer,");
    stringBuilder.append("lightOffOnConnect integer,");
    stringBuilder.append("showNavBarOnConnect integer,");
    stringBuilder.append("changeToFullOnConnect integer,");
    stringBuilder.append("keepWakeOnRunning integer,");
    stringBuilder.append("changeResolutionOnRunning integer,");
    stringBuilder.append("dragResize integer,");
    stringBuilder.append("smallToMiniOnRunning integer,");
    stringBuilder.append("fullToMiniOnRunning integer,");
    stringBuilder.append("miniTimeoutOnRunning integer,");
    stringBuilder.append("lockOnClose integer,");
    stringBuilder.append("screenOffOnClose integer,");
    stringBuilder.append("lightOnClose integer,");
    stringBuilder.append("reconnectOnClose integer,");
    stringBuilder.append("wakeOnConnectAdb integer,");
    stringBuilder.append("sleepOnConnectAdb integer,");
    stringBuilder.append("lockOnConnectAdb integer,");
    stringBuilder.append("unlockOnConnectAdb integer,");
    stringBuilder.append("connectOpDelay integer,");
    stringBuilder.append("wakeOnCloseAdb integer,");
    stringBuilder.append("sleepOnCloseAdb integer,");
    stringBuilder.append("lockOnCloseAdb integer,");
    stringBuilder.append("unlockOnCloseAdb integer,");
    stringBuilder.append("closeDelay integer,");
    stringBuilder.append("customResolutionWidth integer,");
    stringBuilder.append("customResolutionHeight integer,");
    stringBuilder.append("smallX integer,");
    stringBuilder.append("smallY integer,");
    stringBuilder.append("smallLength integer,");
    stringBuilder.append("smallXLan integer,");
    stringBuilder.append("smallYLan integer,");
    stringBuilder.append("smallLengthLan integer,");
    stringBuilder.append("miniX integer,");
    stringBuilder.append("miniY integer,");
    stringBuilder.append("sortOrder integer);");
    db.execSQL(stringBuilder.toString());
  }

  @SuppressLint("Range")
  @Override
  public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
    if (oldVersion < version) {
      // 获取旧数据（旧表可能没有 sortOrder 列，必须不用排序查询）
      ArrayList<Device> devices = getAllUnsorted(db);
      // 修改表名
      db.execSQL("alter table " + tableName + " rename to tempTable");
      // 新建新表
      onCreate(db);
      // 将数据搬移至新表
      for (Device device : devices) {
        // 新模型下未启用自定义分辨率即表示宽高为空
        if (!device.customResolutionOnConnect) {
          device.customResolutionWidth = 0;
          device.customResolutionHeight = 0;
        }
        db.insert(tableName, null, getValues(device));
      }
      // 删除旧表
      db.execSQL("drop table tempTable");
    }
  }

  // 读取数据库设备列表
  @SuppressLint("Range")
  public ArrayList<Device> getAll() {
    return getAll(getReadableDatabase());
  }

  private ArrayList<Device> getAll(SQLiteDatabase db) {
    ArrayList<Device> devices = new ArrayList<>();
    try (Cursor cursor = db.query(tableName, null, null, null, null, null, "sortOrder ASC")) {
      if (cursor.moveToFirst()) do devices.add(getDeviceFormCursor(cursor)); while (cursor.moveToNext());
    }
    return devices;
  }

  // 升级时读取旧表：不做排序（旧表可能没有 sortOrder 列）
  private ArrayList<Device> getAllUnsorted(SQLiteDatabase db) {
    ArrayList<Device> devices = new ArrayList<>();
    try (Cursor cursor = db.query(tableName, null, null, null, null, null, null)) {
      if (cursor.moveToFirst()) do devices.add(getDeviceFormCursor(cursor)); while (cursor.moveToNext());
    }
    return devices;
  }

  // 查找
  @SuppressLint("Range")
  public Device getByUUID(String uuid) {
    Device device = null;
    try (Cursor cursor = getReadableDatabase().query(tableName, null, "uuid=?", new String[]{uuid}, null, null, null)) {
      if (cursor.moveToFirst()) device = getDeviceFormCursor(cursor);
    }
    return device;
  }

  // 新建/克隆设备统一追加到列表末尾：取当前最大 sortOrder + 1
  private int getNextSortOrder() {
    try (Cursor cursor = getReadableDatabase().rawQuery("select coalesce(max(sortOrder), -1) + 1 from " + tableName, null)) {
      if (cursor.moveToFirst()) return cursor.getInt(0);
    }
    return 0;
  }

  // 新增（新建、克隆、自动发现的有线设备）统一排到最后
  public void insert(Device device) {
    device.sortOrder = getNextSortOrder();
    getWritableDatabase().insert(tableName, null, getValues(device));
  }

  // 更新
  public void update(Device device) {
    getWritableDatabase().update(tableName, getValues(device), "uuid=?", new String[]{device.uuid});
  }

  // 删除
  public void delete(Device device) {
    getWritableDatabase().delete(tableName, "uuid=?", new String[]{device.uuid});
  }

  // 批量保存设备排序顺序
  public void updateSortOrder(ArrayList<Device> devices) {
    SQLiteDatabase db = getWritableDatabase();
    db.beginTransaction();
    try {
      for (int i = 0; i < devices.size(); i++) {
        devices.get(i).sortOrder = i;
        ContentValues values = new ContentValues();
        values.put("sortOrder", i);
        db.update(tableName, values, "uuid=?", new String[]{devices.get(i).uuid});
      }
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
    }
  }

  private ContentValues getValues(Device device) {
    // 旧配置迁移：旧版断开时三项(锁屏/息屏/恢复背光)映射到新版断开后 ADB 四项。
    // 仅当新字段均为默认值、且旧字段有值时迁移，避免覆盖用户已设置的新配置。
    if (!device.wakeOnCloseAdb && !device.sleepOnCloseAdb && !device.lockOnCloseAdb && !device.unlockOnCloseAdb) {
      if (device.lockOnClose) device.lockOnCloseAdb = true;
      else if (device.screenOffOnClose) device.sleepOnCloseAdb = true;
      else if (device.lightOnClose) device.wakeOnCloseAdb = true;
    }
    ContentValues values = new ContentValues();
    values.put("uuid", device.uuid);
    values.put("type", device.type);
    values.put("name", device.name);
    values.put("address", device.address);
    values.put("startApp", device.startApp);
    values.put("ppi", device.ppi);
    values.put("adbPort", device.adbPort);
    values.put("serverPort", device.serverPort);
    values.put("listenClip", device.listenClip ? 1 : 0);
    values.put("isAudio", device.isAudio ? 1 : 0);
    values.put("maxSize", device.maxSize);
    values.put("streamMaxWidth", device.streamMaxWidth);
    values.put("maxFps", device.maxFps);
    values.put("maxVideoBit", device.maxVideoBit);
    values.put("useH265", device.useH265 ? 1 : 0);
    values.put("connectOnStart", device.connectOnStart ? 1 : 0);
    values.put("customResolutionOnConnect", device.customResolutionOnConnect ? 1 : 0);
    values.put("wakeOnConnect", device.wakeOnConnect ? 1 : 0);
    values.put("lightOffOnConnect", device.lightOffOnConnect ? 1 : 0);
    values.put("showNavBarOnConnect", device.showNavBarOnConnect ? 1 : 0);
    values.put("changeToFullOnConnect", device.changeToFullOnConnect ? 1 : 0);
    values.put("keepWakeOnRunning", device.keepWakeOnRunning ? 1 : 0);
    values.put("changeResolutionOnRunning", device.changeResolutionOnRunning ? 1 : 0);
    values.put("dragResize", device.dragResize ? 1 : 0);
    values.put("smallToMiniOnRunning", device.smallToMiniOnRunning ? 1 : 0);
    values.put("fullToMiniOnRunning", device.fullToMiniOnRunning ? 1 : 0);
    values.put("miniTimeoutOnRunning", device.miniTimeoutOnRunning ? 1 : 0);
    values.put("lockOnClose", device.lockOnClose ? 1 : 0);
    values.put("screenOffOnClose", device.screenOffOnClose ? 1 : 0);
    values.put("lightOnClose", device.lightOnClose ? 1 : 0);
    values.put("reconnectOnClose", device.reconnectOnClose ? 1 : 0);
    values.put("wakeOnConnectAdb", device.wakeOnConnectAdb ? 1 : 0);
    values.put("sleepOnConnectAdb", device.sleepOnConnectAdb ? 1 : 0);
    values.put("lockOnConnectAdb", device.lockOnConnectAdb ? 1 : 0);
    values.put("unlockOnConnectAdb", device.unlockOnConnectAdb ? 1 : 0);
    values.put("connectOpDelay", device.connectOpDelay);
    values.put("wakeOnCloseAdb", device.wakeOnCloseAdb ? 1 : 0);
    values.put("sleepOnCloseAdb", device.sleepOnCloseAdb ? 1 : 0);
    values.put("lockOnCloseAdb", device.lockOnCloseAdb ? 1 : 0);
    values.put("unlockOnCloseAdb", device.unlockOnCloseAdb ? 1 : 0);
    values.put("closeDelay", device.closeDelay);
    values.put("customResolutionWidth", device.customResolutionWidth);
    values.put("customResolutionHeight", device.customResolutionHeight);
    values.put("smallX", device.smallX);
    values.put("smallY", device.smallY);
    values.put("smallLength", device.smallLength);
    values.put("smallXLan", device.smallXLan);
    values.put("smallYLan", device.smallYLan);
    values.put("smallLengthLan", device.smallLengthLan);
    values.put("miniX", device.miniX);
    values.put("miniY", device.miniY);
    values.put("sortOrder", device.sortOrder);
    return values;
  }

  @SuppressLint("Range")
  private Device getDeviceFormCursor(Cursor cursor) {
    Device device = new Device(cursor.getString(cursor.getColumnIndex("uuid")), cursor.getInt(cursor.getColumnIndex("type")));
    for (int i = 0; i < cursor.getColumnCount(); i++) {
      switch (cursor.getColumnName(i)) {
        case "name": {
          device.name = cursor.getString(i);
          break;
        }
        case "address": {
          device.address = cursor.getString(i);
          break;
        }
        case "startApp": {
          device.startApp = cursor.getString(i);
          break;
        }
        case "ppi": {
          device.ppi = cursor.getInt(i);
          break;
        }
        case "adbPort": {
          device.adbPort = cursor.getInt(i);
          break;
        }
        case "serverPort": {
          device.serverPort = cursor.getInt(i);
          break;
        }
        case "listenClip": {
          device.listenClip = cursor.getInt(i) == 1;
          break;
        }
        case "isAudio": {
          device.isAudio = cursor.getInt(i) == 1;
          break;
        }
        case "maxSize": {
          device.maxSize = cursor.getInt(i);
          break;
        }
        case "streamMaxWidth": {
          device.streamMaxWidth = cursor.getInt(i);
          break;
        }
        case "maxFps": {
          device.maxFps = cursor.getInt(i);
          break;
        }
        case "maxVideoBit": {
          device.maxVideoBit = cursor.getInt(i);
          break;
        }
        case "useH265": {
          device.useH265 = cursor.getInt(i) == 1;
          break;
        }
        case "connectOnStart": {
          device.connectOnStart = cursor.getInt(i) == 1;
          break;
        }
        case "customResolutionOnConnect": {
          device.customResolutionOnConnect = cursor.getInt(i) == 1;
          break;
        }
        case "wakeOnConnect": {
          device.wakeOnConnect = cursor.getInt(i) == 1;
          break;
        }
        case "lightOffOnConnect": {
          device.lightOffOnConnect = cursor.getInt(i) == 1;
          break;
        }
        case "showNavBarOnConnect": {
          device.showNavBarOnConnect = cursor.getInt(i) == 1;
          break;
        }
        case "changeToFullOnConnect": {
          device.changeToFullOnConnect = cursor.getInt(i) == 1;
          break;
        }
        case "keepWakeOnRunning": {
          device.keepWakeOnRunning = cursor.getInt(i) == 1;
          break;
        }
        case "changeResolutionOnRunning": {
          device.changeResolutionOnRunning = cursor.getInt(i) == 1;
          break;
        }
        case "dragResize": {
          device.dragResize = cursor.getInt(i) == 1;
          break;
        }
        case "smallToMiniOnRunning": {
          device.smallToMiniOnRunning = cursor.getInt(i) == 1;
          break;
        }
        case "fullToMiniOnRunning": {
          device.fullToMiniOnRunning = cursor.getInt(i) == 1;
          break;
        }
        case "miniTimeoutOnRunning": {
          device.miniTimeoutOnRunning = cursor.getInt(i) == 1;
          break;
        }
        case "lockOnClose": {
          device.lockOnClose = cursor.getInt(i) == 1;
          break;
        }
        case "screenOffOnClose": {
          device.screenOffOnClose = cursor.getInt(i) == 1;
          break;
        }
        case "lightOnClose": {
          device.lightOnClose = cursor.getInt(i) == 1;
          break;
        }
        case "reconnectOnClose": {
          device.reconnectOnClose = cursor.getInt(i) == 1;
          break;
        }
        case "wakeOnConnectAdb": {
          device.wakeOnConnectAdb = cursor.getInt(i) == 1;
          break;
        }
        case "sleepOnConnectAdb": {
          device.sleepOnConnectAdb = cursor.getInt(i) == 1;
          break;
        }
        case "lockOnConnectAdb": {
          device.lockOnConnectAdb = cursor.getInt(i) == 1;
          break;
        }
        case "unlockOnConnectAdb": {
          device.unlockOnConnectAdb = cursor.getInt(i) == 1;
          break;
        }
        case "connectOpDelay": {
          device.connectOpDelay = cursor.getInt(i);
          break;
        }
        case "wakeOnCloseAdb": {
          device.wakeOnCloseAdb = cursor.getInt(i) == 1;
          break;
        }
        case "sleepOnCloseAdb": {
          device.sleepOnCloseAdb = cursor.getInt(i) == 1;
          break;
        }
        case "lockOnCloseAdb": {
          device.lockOnCloseAdb = cursor.getInt(i) == 1;
          break;
        }
        case "unlockOnCloseAdb": {
          device.unlockOnCloseAdb = cursor.getInt(i) == 1;
          break;
        }
        case "closeDelay": {
          device.closeDelay = cursor.getInt(i);
          break;
        }
        case "customResolutionWidth": {
          device.customResolutionWidth = cursor.getInt(i);
          break;
        }
        case "customResolutionHeight": {
          device.customResolutionHeight = cursor.getInt(i);
          break;
        }
        case "smallX": {
          device.smallX = cursor.getInt(i);
          break;
        }
        case "smallY": {
          device.smallY = cursor.getInt(i);
          break;
        }
        case "smallLength": {
          device.smallLength = cursor.getInt(i);
          break;
        }
        case "smallXLan": {
          device.smallXLan = cursor.getInt(i);
          break;
        }
        case "smallYLan": {
          device.smallYLan = cursor.getInt(i);
          break;
        }
        case "smallLengthLan": {
          device.smallLengthLan = cursor.getInt(i);
          break;
        }
        case "miniX": {
          device.miniX = cursor.getInt(i);
          break;
        }
        case "miniY": {
          device.miniY = cursor.getInt(i);
          break;
        }
        case "sortOrder": {
          device.sortOrder = cursor.getInt(i);
          break;
        }
      }
    }
    mergeLegacyStreamMaxWidth(device);
    return device;
  }

  // 旧版“码流最大宽度”已废弃并与“最大大小”合并：读取旧数据时取两者中较小的非零值
  private static void mergeLegacyStreamMaxWidth(Device device) {
    if (device.streamMaxWidth > 0) {
      device.maxSize = device.maxSize > 0
        ? Math.min(device.maxSize, device.streamMaxWidth)
        : device.streamMaxWidth;
      device.streamMaxWidth = 0;
    }
  }

  // ===== 设备列表导入导出（JSON，带版本号）=====
  private static final int EXPORT_VERSION = 1;

  // 把单个设备显式序列化为 JSONObject（不用反射，避免 R8 混淆字段名）
  public static org.json.JSONObject deviceToJson(Device d) throws org.json.JSONException {
    org.json.JSONObject o = new org.json.JSONObject();
    o.put("uuid", d.uuid);
    o.put("type", d.type);
    o.put("name", d.name);
    o.put("address", d.address);
    o.put("startApp", d.startApp);
    o.put("ppi", d.ppi);
    o.put("adbPort", d.adbPort);
    o.put("serverPort", d.serverPort);
    o.put("listenClip", d.listenClip);
    o.put("isAudio", d.isAudio);
    o.put("maxSize", d.maxSize);
    o.put("maxFps", d.maxFps);
    o.put("maxVideoBit", d.maxVideoBit);
    o.put("useH265", d.useH265);
    o.put("connectOnStart", d.connectOnStart);
    o.put("customResolutionOnConnect", d.customResolutionOnConnect);
    o.put("wakeOnConnect", d.wakeOnConnect);
    o.put("lightOffOnConnect", d.lightOffOnConnect);
    o.put("showNavBarOnConnect", d.showNavBarOnConnect);
    o.put("changeToFullOnConnect", d.changeToFullOnConnect);
    o.put("keepWakeOnRunning", d.keepWakeOnRunning);
    o.put("changeResolutionOnRunning", d.changeResolutionOnRunning);
    o.put("dragResize", d.dragResize);
    o.put("smallToMiniOnRunning", d.smallToMiniOnRunning);
    o.put("fullToMiniOnRunning", d.fullToMiniOnRunning);
    o.put("miniTimeoutOnRunning", d.miniTimeoutOnRunning);
    o.put("lockOnClose", d.lockOnClose);
    o.put("screenOffOnClose", d.screenOffOnClose);
    o.put("lightOnClose", d.lightOnClose);
    o.put("reconnectOnClose", d.reconnectOnClose);
    o.put("wakeOnConnectAdb", d.wakeOnConnectAdb);
    o.put("sleepOnConnectAdb", d.sleepOnConnectAdb);
    o.put("lockOnConnectAdb", d.lockOnConnectAdb);
    o.put("unlockOnConnectAdb", d.unlockOnConnectAdb);
    o.put("connectOpDelay", d.connectOpDelay);
    o.put("wakeOnCloseAdb", d.wakeOnCloseAdb);
    o.put("sleepOnCloseAdb", d.sleepOnCloseAdb);
    o.put("lockOnCloseAdb", d.lockOnCloseAdb);
    o.put("unlockOnCloseAdb", d.unlockOnCloseAdb);
    o.put("closeDelay", d.closeDelay);
    o.put("customResolutionWidth", d.customResolutionWidth);
    o.put("customResolutionHeight", d.customResolutionHeight);
    o.put("smallX", d.smallX);
    o.put("smallY", d.smallY);
    o.put("smallLength", d.smallLength);
    o.put("smallXLan", d.smallXLan);
    o.put("smallYLan", d.smallYLan);
    o.put("smallLengthLan", d.smallLengthLan);
    o.put("miniX", d.miniX);
    o.put("miniY", d.miniY);
    o.put("sortOrder", d.sortOrder);
    return o;
  }

  // 从 JSONObject 反序列化设备；字段缺失时用默认值，容错
  public static Device jsonToDevice(org.json.JSONObject o) throws org.json.JSONException {
    String uuid = o.getString("uuid");
    int type = o.getInt("type");
    Device d = new Device(uuid, type);
    d.name = o.optString("name", uuid);
    d.address = o.optString("address", "");
    d.startApp = o.optString("startApp", "");
    d.ppi = o.optInt("ppi", 0);
    d.adbPort = o.optInt("adbPort", 5555);
    d.serverPort = o.optInt("serverPort", 25166);
    d.listenClip = o.optBoolean("listenClip", true);
    d.isAudio = o.optBoolean("isAudio", false);
    d.maxSize = o.optInt("maxSize", 0);
    // 兼容旧备份中的“码流最大宽度”：合并到最大大小后丢弃
    int legacyStreamMaxWidth = o.optInt("streamMaxWidth", 0);
    if (legacyStreamMaxWidth > 0) {
      d.maxSize = d.maxSize > 0 ? Math.min(d.maxSize, legacyStreamMaxWidth) : legacyStreamMaxWidth;
    }
    d.maxFps = o.optInt("maxFps", 60);
    d.maxVideoBit = o.optInt("maxVideoBit", 10);
    d.useH265 = o.optBoolean("useH265", false);
    d.connectOnStart = o.optBoolean("connectOnStart", false);
    d.customResolutionOnConnect = o.optBoolean("customResolutionOnConnect", false);
    d.wakeOnConnect = o.optBoolean("wakeOnConnect", true);
    d.lightOffOnConnect = o.optBoolean("lightOffOnConnect", false);
    d.showNavBarOnConnect = o.optBoolean("showNavBarOnConnect", true);
    d.changeToFullOnConnect = o.optBoolean("changeToFullOnConnect", false);
    d.keepWakeOnRunning = o.optBoolean("keepWakeOnRunning", true);
    d.changeResolutionOnRunning = o.optBoolean("changeResolutionOnRunning", false);
    d.dragResize = o.optBoolean("dragResize", false);
    d.smallToMiniOnRunning = o.optBoolean("smallToMiniOnRunning", false);
    d.fullToMiniOnRunning = o.optBoolean("fullToMiniOnRunning", true);
    d.miniTimeoutOnRunning = o.optBoolean("miniTimeoutOnRunning", false);
    d.lockOnClose = o.optBoolean("lockOnClose", false);
    d.screenOffOnClose = o.optBoolean("screenOffOnClose", false);
    d.lightOnClose = o.optBoolean("lightOnClose", false);
    d.reconnectOnClose = o.optBoolean("reconnectOnClose", false);
    d.wakeOnConnectAdb = o.optBoolean("wakeOnConnectAdb", false);
    d.sleepOnConnectAdb = o.optBoolean("sleepOnConnectAdb", false);
    d.lockOnConnectAdb = o.optBoolean("lockOnConnectAdb", false);
    d.unlockOnConnectAdb = o.optBoolean("unlockOnConnectAdb", false);
    d.connectOpDelay = o.optInt("connectOpDelay", 2);
    d.wakeOnCloseAdb = o.optBoolean("wakeOnCloseAdb", false);
    d.sleepOnCloseAdb = o.optBoolean("sleepOnCloseAdb", false);
    d.lockOnCloseAdb = o.optBoolean("lockOnCloseAdb", false);
    d.unlockOnCloseAdb = o.optBoolean("unlockOnCloseAdb", false);
    // JSON 场景的旧配置迁移（APP 独立配置里可能存的是旧字段）
    if (!d.wakeOnCloseAdb && !d.sleepOnCloseAdb && !d.lockOnCloseAdb && !d.unlockOnCloseAdb) {
      if (o.optBoolean("lockOnClose", false)) d.lockOnCloseAdb = true;
      else if (o.optBoolean("screenOffOnClose", false)) d.sleepOnCloseAdb = true;
      else if (o.optBoolean("lightOnClose", false)) d.wakeOnCloseAdb = true;
    }
    d.closeDelay = o.optInt("closeDelay", 2);
    d.customResolutionWidth = o.optInt("customResolutionWidth", 0);
    d.customResolutionHeight = o.optInt("customResolutionHeight", 0);
    d.smallX = o.optInt("smallX", 200);
    d.smallY = o.optInt("smallY", 200);
    d.smallLength = o.optInt("smallLength", 800);
    d.smallXLan = o.optInt("smallXLan", 200);
    d.smallYLan = o.optInt("smallYLan", 200);
    d.smallLengthLan = o.optInt("smallLengthLan", 800);
    d.miniX = o.optInt("miniX", 0);
    d.miniY = o.optInt("miniY", 200);
    d.sortOrder = o.optInt("sortOrder", 0);
    return d;
  }

  // 导出全部设备为 JSON 字符串（含版本号）
  public String exportDevicesJson() throws org.json.JSONException {
    org.json.JSONObject root = new org.json.JSONObject();
    root.put("version", EXPORT_VERSION);
    org.json.JSONArray arr = new org.json.JSONArray();
    for (Device d : getAll()) arr.put(deviceToJson(d));
    root.put("devices", arr);
    return root.toString(2);
  }

  // 导入设备。overwrite=true 覆盖现有；false 按 uuid 去重合并。返回导入条数。
  public int importDevicesJson(String json, boolean overwrite) throws org.json.JSONException {
    org.json.JSONObject root = new org.json.JSONObject(json);
    org.json.JSONArray arr = root.getJSONArray("devices");
    SQLiteDatabase db = getWritableDatabase();
    db.beginTransaction();
    try {
      if (overwrite) db.delete(tableName, null, null);
      int count = 0;
      for (int i = 0; i < arr.length(); i++) {
        Device d = jsonToDevice(arr.getJSONObject(i));
        if (overwrite) {
          db.insert(tableName, null, getValues(d));
          count++;
        } else {
          // 合并：uuid 不存在才插入
          try (Cursor c = db.query(tableName, new String[]{"uuid"}, "uuid=?", new String[]{d.uuid}, null, null, null)) {
            if (!c.moveToFirst()) {
              db.insert(tableName, null, getValues(d));
              count++;
            }
          }
        }
      }
      db.setTransactionSuccessful();
      return count;
    } finally {
      db.endTransaction();
    }
  }
}
