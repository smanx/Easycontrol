package top.saymzx.easycontrol.app.helper;

/**
 * 开源构建版本的激活辅助类占位实现。
 *
 * 原项目官方安装包通过激活服务器校验激活码，相关实现未包含在开源代码中
 * （见 .gitignore 中忽略的 ActiveHelper.java）。为了让开源代码能够直接编译，
 * 这里提供一个“永远成功”的空实现：无需联网、无需激活码即可使用全部功能。
 */
public final class ActiveHelper {

  private ActiveHelper() {
  }

  /** 模拟激活：任何激活码都视为成功。 */
  public static boolean active(String activeKey) {
    return true;
  }

  /** 模拟取消激活：始终成功。 */
  public static boolean deactivate(String activeKey) {
    return true;
  }
}
