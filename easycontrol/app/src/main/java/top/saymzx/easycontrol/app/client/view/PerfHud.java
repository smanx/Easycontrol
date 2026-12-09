package top.saymzx.easycontrol.app.client.view;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.helper.PublicTools;

/**
 * 投屏性能信息 HUD：覆盖在投屏画面顶部，可拖动。
 * - 竖列：左上角多行显示；横条：顶部中间单行显示（文字完整，不截断）。
 * - 开关、横竖样式、拖动位置均为全局设置（Setting），全屏与小窗共用一套。
 * - 由 ClientController 每秒推送文本，updateText 时感知设置变化实时生效。
 * - 窗口模式（小窗悬浮窗）下：用与窗口等大的裁剪容器包裹 HUD，超出窗口的文字
 *   不显示（被裁剪），但可拖动 HUD 把超出部分拖进窗口查看，不做 ellipsize 截断。
 */
public class PerfHud {
  private final TextView textView;
  private final FrameLayout mask; // 窗口模式下的裁剪容器，尺寸=窗口大小
  private ViewGroup parent;
  private View sizeRef; // 窗口尺寸参照（小窗 body），避免用被 mask 撑大的 root 尺寸
  private boolean attached = false;
  private boolean windowMode = false;
  private int windowW = 0, windowH = 0;
  private int maskX = 0, maskY = 0; // mask 相对 root 的位置，对齐 body 实际边界（含 margin，不含阴影）
  private boolean lastEnabled;
  private boolean lastVertical;
  // 竖列与横条各自保存位置，避免切换样式时沿用它样式的偏移导致横条偏出屏幕
  private int offsetXV, offsetYV;
  private int offsetXH, offsetYH;
  private int offsetX, offsetY;
  private int contentWidth = 0; // 文字完整宽度（不受容器限制），避免被 FrameLayout 的 AT_MOST 截断
  private float dragStartX, dragStartY;
  private int dragBaseX, dragBaseY;
  private final int screenW, screenH, baseMargin;

  public PerfHud(Context context) {
    DisplayMetrics dm = context.getResources().getDisplayMetrics();
    screenW = dm.widthPixels;
    screenH = dm.heightPixels;
    baseMargin = PublicTools.dp2px(8f);
    textView = new TextView(context);
    // 半透明深色圆角背景 + 浅色字体
    GradientDrawable bg = new GradientDrawable();
    bg.setColor(0xCC1C1C1C);
    bg.setCornerRadius(PublicTools.dp2px(6f));
    textView.setBackground(bg);
    textView.setTextColor(Color.rgb(0xF0, 0xF0, 0xF0));
    textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
    int pad = PublicTools.dp2px(6f);
    textView.setPadding(pad, pad, pad, pad);
    // 不设 elevation：高 elevation 子 View 会绕过父容器裁剪，导致超出窗口的文字仍显示
    // 文字完整显示，绝不截断；超出显示区域的部分由容器裁剪
    textView.setEllipsize(null);
    mask = new FrameLayout(context);
    mask.setClipChildren(true);
    mask.setClipToPadding(true);
    // mask 需盖在小窗 body(elevation=4dp) 之上，否则 HUD 被画面挡住
    mask.setElevation(PublicTools.dp2px(12f));
    offsetXV = AppData.setting.getPerfHudX();
    offsetYV = AppData.setting.getPerfHudY();
    offsetXH = AppData.setting.getPerfHudHorizontalX();
    offsetYH = AppData.setting.getPerfHudHorizontalY();
    lastEnabled = AppData.setting.getPerfHudEnabled();
    lastVertical = AppData.setting.getPerfHudVertical();
    loadOffset();
    applyStyle();
    setDragListener();
  }

  private void loadOffset() {
    if (lastVertical) {
      offsetX = offsetXV;
      offsetY = offsetYV;
    } else {
      offsetX = offsetXH;
      offsetY = offsetYH;
    }
  }

  private void saveOffset() {
    if (lastVertical) {
      offsetXV = offsetX;
      offsetYV = offsetY;
      AppData.setting.setPerfHudX(offsetX);
      AppData.setting.setPerfHudY(offsetY);
    } else {
      offsetXH = offsetX;
      offsetYH = offsetY;
      AppData.setting.setPerfHudHorizontalX(offsetX);
      AppData.setting.setPerfHudHorizontalY(offsetY);
    }
  }

  private void applyStyle() {
    // 文字完整：不限宽、不省略。超出的部分靠显示区域裁剪，拖动可拖进来。
    if (lastVertical) {
      textView.setSingleLine(false);
      textView.setMaxWidth(Integer.MAX_VALUE);
      textView.setGravity(Gravity.START | Gravity.TOP);
    } else {
      textView.setSingleLine(true);
      textView.setMaxWidth(Integer.MAX_VALUE);
      textView.setGravity(Gravity.CENTER);
    }
    measureContentWidth();
    textView.requestLayout();
  }

  /**
   * 用 UNSPECIFIED 测量文字的完整宽度，作为 TextView 的固定宽度。
   * 否则 FrameLayout 对 WRAP_CONTENT 子 View 施加 AT_MOST 容器宽度，
   * 横条文字会被 TextView 自身截断，拖动也看不到被截掉的内容。
   */
  private void measureContentWidth() {
    int w = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
    int h = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
    textView.measure(w, h);
    contentWidth = textView.getMeasuredWidth();
  }

  private FrameLayout.LayoutParams buildTextParams() {
    int gravity = lastVertical ? (Gravity.TOP | Gravity.START) : (Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    // width 用测量出的完整内容宽度，height 仍 WRAP_CONTENT
    int width = contentWidth > 0 ? contentWidth : FrameLayout.LayoutParams.WRAP_CONTENT;
    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
      width, FrameLayout.LayoutParams.WRAP_CONTENT, gravity);
    lp.leftMargin = offsetX;
    lp.topMargin = baseMargin + offsetY;
    return lp;
  }

  /** mask 精确对齐 body 的实际边界（body 有 6dp margin + 阴影在外侧），裁剪边界与窗口边框一致。 */
  private void syncWindowBounds() {
    if (sizeRef == null) return;
    windowW = sizeRef.getWidth();
    windowH = sizeRef.getHeight();
    // body 在 root 中带 layout_margin，getLeft/getTop 是相对 root 的真实位置；
    // 阴影(elevation)绘制在 body 边界之外，不计入裁剪范围。
    maskX = sizeRef.getLeft();
    maskY = sizeRef.getTop();
  }

  private FrameLayout.LayoutParams buildMaskParams() {
    int w = windowW > 0 ? windowW : FrameLayout.LayoutParams.WRAP_CONTENT;
    int h = windowH > 0 ? windowH : FrameLayout.LayoutParams.WRAP_CONTENT;
    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h, Gravity.TOP | Gravity.START);
    lp.leftMargin = maskX;
    lp.topMargin = maskY;
    return lp;
  }

  public void attach(ViewGroup p, boolean isWindowMode, View sizeView) {
    parent = p;
    sizeRef = sizeView;
    windowMode = isWindowMode;
    lastEnabled = AppData.setting.getPerfHudEnabled();
    if (lastEnabled) {
      doAttach();
      relayout();
    }
  }

  private void doAttach() {
    if (parent == null || attached) return;
    try {
      if (windowMode) {
        // 裁剪容器对齐 body 实际边界，避免 HUD 把窗口撑大；HUD 放入其中被裁剪
        syncWindowBounds();
        mask.addView(textView, buildTextParams());
        parent.addView(mask, buildMaskParams());
      } else {
        parent.addView(textView, buildTextParams());
      }
      attached = true;
    } catch (Exception ignored) {
    }
  }

  private void doDetach() {
    if (!attached) return;
    try {
      if (windowMode) {
        mask.removeView(textView);
        if (parent != null) parent.removeView(mask);
      } else if (parent != null) {
        parent.removeView(textView);
      }
    } catch (Exception ignored) {
    }
    attached = false;
  }

  public void detach() {
    doDetach();
    parent = null;
  }

  /** ClientController 推送性能文本；同时感知全局设置变化实时生效。 */
  public void updateText(String text) {
    boolean enabled = AppData.setting.getPerfHudEnabled();
    if (enabled != lastEnabled) {
      lastEnabled = enabled;
      if (enabled) {
        doAttach();
        relayout();
      } else doDetach();
    }
    boolean vertical = AppData.setting.getPerfHudVertical();
    if (vertical != lastVertical) {
      lastVertical = vertical;
      loadOffset();
      applyStyle();
      if (attached) {
        textView.setLayoutParams(buildTextParams());
        relayout();
      }
    }
    if (attached) {
      textView.setText(vertical ? text : text.replace('\n', ' '));
      // 内容变化后重新测量完整宽度并应用，避免文字被容器宽度截断
      measureContentWidth();
      textView.setLayoutParams(buildTextParams());
      // 每秒刷新：窗口缩放后重算裁剪容器尺寸
      if (windowMode) relayout();
    }
  }

  /** 窗口模式下同步裁剪容器尺寸，并在测量完成后钳制位置。 */
  private void relayout() {
    if (!attached) return;
    if (windowMode && sizeRef != null) {
      syncWindowBounds();
      if (windowW > 0 && windowH > 0) mask.setLayoutParams(buildMaskParams());
    }
    applyStyle();
    textView.post(() -> {
      if (!attached) return;
      if (windowMode && sizeRef != null) {
        syncWindowBounds();
        if (windowW > 0 && windowH > 0) mask.setLayoutParams(buildMaskParams());
      }
      measureContentWidth();
      clampOffset();
      textView.setLayoutParams(buildTextParams());
    });
  }

  /** 窗口模式下钳制偏移：保证 HUD 至少露出一角可被拖回，其余可被拖进窗口。 */
  private void clampOffset() {
    if (!windowMode || windowW <= 0 || windowH <= 0) return;
    int w = textView.getWidth();
    int h = textView.getHeight();
    if (w <= 0 || h <= 0) return;
    int keep = PublicTools.dp2px(32f); // 至少保留可见可拖动的部分
    if (lastVertical) {
      offsetX = clamp(offsetX, -(w - keep), windowW - keep);
      offsetY = clamp(offsetY, -(h - keep), windowH - keep);
    } else {
      int left = (windowW - w) / 2 + offsetX;
      left = clamp(left, -(w - keep), windowW - keep);
      offsetX = left - (windowW - w) / 2;
      offsetY = clamp(offsetY, -(h - keep), windowH - keep);
    }
  }

  private static int clamp(int v, int lo, int hi) {
    if (lo > hi) return 0;
    return Math.max(lo, Math.min(v, hi));
  }

  @SuppressLint("ClickableViewAccessibility")
  private void setDragListener() {
    textView.setOnTouchListener((v, event) -> {
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          dragStartX = event.getRawX();
          dragStartY = event.getRawY();
          dragBaseX = offsetX;
          dragBaseY = offsetY;
          return true;
        case MotionEvent.ACTION_MOVE:
          offsetX = (int) (dragBaseX + event.getRawX() - dragStartX);
          offsetY = (int) (dragBaseY + event.getRawY() - dragStartY);
          if (windowMode) {
            clampOffset();
          } else {
            offsetX = Math.max(-baseMargin, Math.min(offsetX, screenW - baseMargin));
            offsetY = Math.max(-baseMargin, Math.min(offsetY, screenH - baseMargin));
          }
          textView.setLayoutParams(buildTextParams());
          saveOffset();
          return true;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
          return true;
      }
      return false;
    });
  }
}
