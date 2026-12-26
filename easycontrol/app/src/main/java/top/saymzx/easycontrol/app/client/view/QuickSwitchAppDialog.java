package top.saymzx.easycontrol.app.client.view;

import android.app.Dialog;
import android.content.Context;
import android.os.Build;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.databinding.DialogQuickSwitchAppBinding;
import top.saymzx.easycontrol.app.databinding.ItemCastAppBinding;
import top.saymzx.easycontrol.app.entity.Device;
import top.saymzx.easycontrol.app.helper.AppStore;

/**
 * 单应用投屏“快速切换应用”弹窗：
 * 与设备投屏页 APP 列表使用同一套展示逻辑：收藏 / 最近运行 / 所有应用三段 + 关键字筛选，
 * 行布局与配置标记、收藏星标、图标随机色均与投屏页一致。
 */
public final class QuickSwitchAppDialog {
  public interface OnAppSelected {
    void onSelected(String pkg, String name);
  }

  private QuickSwitchAppDialog() {
  }

  public static void show(Context context, Device device, boolean overlayWindow, OnAppSelected onSelected) {
    if (context == null || device == null) return;
    // 收藏/最近/APP 配置按真实设备 uuid 存储；当前投屏实例 uuid 是多实例随机值
    final String storeUuid = device.getOriginUuid();
    final LayoutInflater inflater = LayoutInflater.from(context);
    final DialogQuickSwitchAppBinding binding = DialogQuickSwitchAppBinding.inflate(inflater);
    final Dialog dialog = new Dialog(context);
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
    dialog.setContentView(binding.getRoot());
    dialog.setCancelable(true);
    dialog.setCanceledOnTouchOutside(true);

    final List<String> allPackages = new ArrayList<>();
    final Map<String, String> nameOfPkg = new HashMap<>();
    final Set<String> favorites = AppStore.getFavorites(storeUuid);
    final List<AppStore.RecentApp> recents = new ArrayList<>(AppStore.getRecents(storeUuid));
    final Map<String, String> recentNames = new HashMap<>();
    for (AppStore.RecentApp r : recents) {
      if (r.name != null && !r.name.isEmpty()) recentNames.put(r.pkg, r.name);
    }
    final boolean[] appsLoaded = {false};

    // 列表项渲染：与 CastActivity.appRow 相同的行样式与数据解析
    final Runnable render = () -> {
      String keyword = String.valueOf(binding.qsSearch.getText()).trim().toLowerCase();

      // 收藏
      binding.favList.removeAllViews();
      int favShown = 0;
      for (String pkg : favorites) {
        if (!matches(pkg, keyword, nameOfPkg, recentNames)) continue;
        binding.favList.addView(appRow(inflater, context, dialog, device, storeUuid, pkg,
          resolveName(pkg, nameOfPkg, recentNames), favorites, onSelected));
        favShown++;
      }
      binding.favHeader.setVisibility(favShown == 0 ? View.GONE : View.VISIBLE);

      // 最近运行（始终显示区域，空时显示占位提示）
      binding.recentList.removeAllViews();
      int recentShown = 0;
      for (AppStore.RecentApp r : recents) {
        if (!matches(r.pkg, keyword, nameOfPkg, recentNames)) continue;
        String name = (r.name == null || r.name.isEmpty()) ? resolveName(r.pkg, nameOfPkg, recentNames) : r.name;
        binding.recentList.addView(appRow(inflater, context, dialog, device, storeUuid, r.pkg,
          name, favorites, onSelected));
        recentShown++;
      }
      binding.recentHeader.setVisibility(View.VISIBLE);
      binding.recentEmpty.setVisibility(recentShown == 0 ? View.VISIBLE : View.GONE);

      // 所有应用
      binding.allList.removeAllViews();
      int allShown = 0;
      for (String pkg : allPackages) {
        if (!matches(pkg, keyword, nameOfPkg, recentNames)) continue;
        binding.allList.addView(appRow(inflater, context, dialog, device, storeUuid, pkg,
          resolveName(pkg, nameOfPkg, recentNames), favorites, onSelected));
        allShown++;
      }
      binding.allHeader.setVisibility(allShown == 0 ? View.GONE : View.VISIBLE);

      boolean any = favShown + recentShown + allShown > 0;
      binding.appEmpty.setVisibility((appsLoaded[0] || !keyword.isEmpty()) && !any ? View.VISIBLE : View.GONE);
      binding.loadingHint.setVisibility(appsLoaded[0] ? View.GONE : View.VISIBLE);
    };

    binding.qsSearch.addTextChangedListener(new TextWatcher() {
      @Override
      public void beforeTextChanged(CharSequence s, int start, int count, int after) {
      }

      @Override
      public void onTextChanged(CharSequence s, int start, int before, int count) {
        render.run();
      }

      @Override
      public void afterTextChanged(Editable s) {
      }
    });

    // 进入弹窗不自动聚焦搜索框、不主动弹输入法；用户点击输入框再输入
    binding.getRoot().setFocusableInTouchMode(true);
    binding.getRoot().requestFocus();

    // 列表区域高度按屏幕高度自适应，避免小屏溢出/大屏太矮
    DisplayMetrics dm = context.getResources().getDisplayMetrics();
    int listHeight = Math.min((int) (dm.heightPixels * 0.58f), (int) (420 * dm.density));
    ViewGroup.LayoutParams scrollLp = binding.qsScroll.getLayoutParams();
    scrollLp.height = listHeight;
    binding.qsScroll.setLayoutParams(scrollLp);

    Window window = dialog.getWindow();
    if (window != null) {
      window.setBackgroundDrawableResource(android.R.color.transparent);
      if (overlayWindow) {
        // 小窗投屏的菜单是 TYPE_APPLICATION_OVERLAY 悬浮窗，普通 Dialog 会被它盖住
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
          window.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY);
        else window.setType(WindowManager.LayoutParams.TYPE_PHONE);
      }
    }

    render.run();
    dialog.show();
    if (window != null) window.setLayout((int) (dm.widthPixels * 0.92f), ViewGroup.LayoutParams.WRAP_CONTENT);

    // 收藏/最近立即可用；所有应用异步从被控端拉取，加载完成后按当前关键字重新筛选
    AdbTools.getAppList(device, output -> {
      if (!dialog.isShowing()) return;
      appsLoaded[0] = true;
      if (output == null) {
        Toast.makeText(context, R.string.toast_get_apps_fail, Toast.LENGTH_SHORT).show();
        render.run();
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
      Collections.sort(allPackages);
      if (allPackages.isEmpty()) {
        Toast.makeText(context, R.string.toast_get_apps_empty, Toast.LENGTH_SHORT).show();
      }
      render.run();
    });
  }

  // 名称与包名任一包含关键字即可（与投屏页筛选逻辑一致）
  private static boolean matches(String pkg, String keyword, Map<String, String> nameOfPkg,
                                 Map<String, String> recentNames) {
    if (keyword.isEmpty()) return true;
    if (pkg.toLowerCase().contains(keyword)) return true;
    String name = nameOfPkg.get(pkg);
    if (name != null && name.toLowerCase().contains(keyword)) return true;
    String recentName = recentNames.get(pkg);
    return recentName != null && recentName.toLowerCase().contains(keyword);
  }

  private static String resolveName(String pkg, Map<String, String> nameOfPkg, Map<String, String> recentNames) {
    String name = nameOfPkg.get(pkg);
    if (name == null || name.isEmpty()) name = recentNames.get(pkg);
    if (name == null || name.isEmpty()) name = pkg;
    // 去掉历史记录里可能带上的“ (包名)”后缀
    int paren = name.indexOf("  (");
    if (paren > 0) name = name.substring(0, paren);
    return name;
  }

  private static View appRow(LayoutInflater inflater, Context context, Dialog dialog, Device device,
                             String storeUuid, String pkg, String displayName, Set<String> favorites,
                             OnAppSelected onSelected) {
    ItemCastAppBinding row = ItemCastAppBinding.inflate(inflater);
    String name = displayName == null || displayName.isEmpty() ? pkg : displayName;
    row.appName.setText(name);
    row.appPackage.setText(pkg);

    // 配置标记：独立配置橙色 / 设备配置灰色（与投屏页一致）
    boolean hasCfg = AppStore.hasConfig(storeUuid, pkg);
    row.appCfgMark.setText(hasCfg ? R.string.cast_cfg_mark : R.string.cast_dev_cfg_mark);
    row.appCfgMark.setTextColor(context.getResources().getColor(
      hasCfg ? R.color.onColor2 : R.color.onCardBackgroundSecond));

    // 收藏星标
    row.appFavStar.setVisibility(favorites.contains(pkg) ? View.VISIBLE : View.GONE);

    // 图标框随机色（与主界面设备卡片/投屏页应用行一致）
    int idx = pkg.hashCode() & 0x7fffffff;
    int[] colors = {R.color.color1, R.color.color2, R.color.color3, R.color.color4, R.color.color5,
      R.color.color6, R.color.color7, R.color.color8, R.color.color9};
    int[] onColors = {R.color.onColor1, R.color.onColor2, R.color.onColor3, R.color.onColor4, R.color.onColor5,
      R.color.onColor6, R.color.onColor7, R.color.onColor8, R.color.onColor9};
    int ci = idx % colors.length;
    row.appIconBg.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
      context.getResources().getColor(colors[ci])));
    row.appIcon.setImageTintList(android.content.res.ColorStateList.valueOf(
      context.getResources().getColor(onColors[ci])));

    row.getRoot().setOnClickListener(v -> {
      dialog.dismiss();
      if (onSelected != null) onSelected.onSelected(pkg, name);
    });
    return row.getRoot();
  }
}
