package top.saymzx.easycontrol.app.entity;

/** 投屏方式：镜像 / 空扩展屏（虚拟屏无应用）/ 单应用（虚拟屏+指定应用）。 */
public final class CastMode {
  public static final int MIRROR = 0;
  public static final int EXTEND = 1;
  public static final int APP = 2;

  private CastMode() {}
}
