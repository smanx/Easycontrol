package top.saymzx.easycontrol.app.helper;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.Pair;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.animation.ValueAnimator;
import android.view.animation.OvershootInterpolator;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Random;
import java.util.UUID;

import top.saymzx.easycontrol.app.DeviceDetailActivity;
import top.saymzx.easycontrol.app.R;
import top.saymzx.easycontrol.app.client.Client;
import top.saymzx.easycontrol.app.client.tools.AdbTools;
import top.saymzx.easycontrol.app.databinding.ItemDevicesItemBinding;
import top.saymzx.easycontrol.app.databinding.ItemLoadingBinding;
import top.saymzx.easycontrol.app.databinding.ItemSetDeviceBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.entity.Device;

public class DeviceListAdapter extends RecyclerView.Adapter<DeviceListAdapter.ViewHolder> {

  private final Context context;
  private Device sendFileDevice;
  private static final int[] colors = {R.color.color1, R.color.color2, R.color.color3, R.color.color4, R.color.color5, R.color.color6, R.color.color7, R.color.color8, R.color.color9};
  private static final int[] onColors = {R.color.onColor1, R.color.onColor2, R.color.onColor3, R.color.onColor4, R.color.onColor5, R.color.onColor6, R.color.onColor7, R.color.onColor8, R.color.onColor9};

  // 生成随机数
  private final Random random = new Random();

  // 官方拖拽排序助手
  private ItemTouchHelper itemTouchHelper;

  public static class ViewHolder extends RecyclerView.ViewHolder {
    final ItemDevicesItemBinding binding;
    // 投屏中流动边框动画（复用时先停旧动画）
    ValueAnimator castingAnimator;

    ViewHolder(ItemDevicesItemBinding binding) {
      super(binding.getRoot());
      this.binding = binding;
    }
  }

  public DeviceListAdapter(Context c) {
    queryDevices();
    context = c;
  }

  @NonNull
  @Override
  public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
    ItemDevicesItemBinding binding = ItemDevicesItemBinding.inflate(LayoutInflater.from(context), parent, false);
    return new ViewHolder(binding);
  }

  @Override
  public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
    Device device = AdbTools.devicesList.get(position);
    ItemDevicesItemBinding devicesItemBinding = holder.binding;
    // 设置卡片值
    int colorInt = random.nextInt(8);
    devicesItemBinding.deviceIconBackground.setBackgroundTintList(ColorStateList.valueOf(context.getResources().getColor(colors[colorInt])));
    devicesItemBinding.deviceIcon.setImageTintList(ColorStateList.valueOf(context.getResources().getColor(onColors[colorInt])));
    devicesItemBinding.deviceIcon.setImageResource(device.isNetworkDevice() ? R.drawable.wifi : R.drawable.link);
    devicesItemBinding.deviceType.setText(context.getString(device.isNetworkDevice() ? R.string.main_device_type_network : R.string.main_device_type_link));
    devicesItemBinding.deviceName.setText(device.name);
    View root = devicesItemBinding.getRoot();
    // 投屏中标识：整卡片流动呼吸的绿色描边（替代原来的小绿点）
    if (holder.castingAnimator != null) {
      holder.castingAnimator.cancel();
      holder.castingAnimator = null;
    }
    if (Client.isCasting(device.uuid)) {
      // 用独立 GradientDrawable 做描边，避免共享 drawable 导致多卡片动画串扰
      GradientDrawable border = (GradientDrawable) context.getDrawable(R.drawable.casting_border).mutate();
      border.setAlpha(255);
      root.setBackground(border);
      ValueAnimator anim = ValueAnimator.ofInt(70, 255);
      anim.setDuration(1500);
      anim.setRepeatCount(ValueAnimator.INFINITE);
      anim.setRepeatMode(ValueAnimator.RESTART);
      anim.addUpdateListener(a -> border.setAlpha((Integer) a.getAnimatedValue()));
      anim.start();
      holder.castingAnimator = anim;
    } else {
      root.setBackground(context.getDrawable(R.drawable.device_item_background));
    }
    // 按压反馈：按下轻微缩小，抬起带回弹，点击/滚动都有灵动反馈
    final boolean[] longPressTriggered = {false};
    root.setOnTouchListener((v, event) -> {
      switch (event.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          longPressTriggered[0] = false;
          v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(100).start();
          break;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
          // 长按时由脉冲动画负责回弹，这里不重复触发
          if (longPressTriggered[0]) break;
          v.animate().scaleX(1f).scaleY(1f).setDuration(180)
              .setInterpolator(new OvershootInterpolator(1.1f)).start();
          break;
      }
      return false;
    });
    // 单击事件：弹出投屏方式选择界面（镜像/空扩展屏/单应用）
    root.setOnClickListener(v -> {
      android.content.Intent intent = new android.content.Intent(context, top.saymzx.easycontrol.app.client.view.CastActivity.class);
      intent.putExtra("uuid", device.uuid);
      context.startActivity(intent);
    });
    // 长按事件：触发瞬间来一次压缩回弹脉冲，明确告知用户已响应
    root.setOnLongClickListener(v -> {
      longPressTriggered[0] = true;
      v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80)
          .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(200)
              .setInterpolator(new OvershootInterpolator(1.4f)).start()).start();
      onLongClickCard(device);
      return true;
    });
    // 拖动把手：只在把手上按下才进入拖拽排序，不影响卡片点击/长按
    devicesItemBinding.dragHandle.setOnTouchListener((v, event) -> {
      if (event.getActionMasked() == MotionEvent.ACTION_DOWN && itemTouchHelper != null)
        itemTouchHelper.startDrag(holder);
      return true;
    });
  }

  @Override
  public int getItemCount() {
    return AdbTools.devicesList.size();
  }

  // 绑定到 RecyclerView：配置间距装饰与 ItemTouchHelper（含拖动动画）
  public void attachToRecyclerView(RecyclerView recyclerView) {
    // RecyclerView 必须显式设置布局管理器（ListView 不需要，迁移时容易漏）
    recyclerView.setLayoutManager(new LinearLayoutManager(context));
    // 复刻原 ListView 的 14dp item 间距（最后一项不留底部空白）
    final int gap = Math.round(14 * context.getResources().getDisplayMetrics().density);
    recyclerView.addItemDecoration(new RecyclerView.ItemDecoration() {
      @Override
      public void getItemOffsets(@NonNull Rect outRect, @NonNull View view, @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
        int pos = parent.getChildAdapterPosition(view);
        outRect.bottom = (pos == state.getItemCount() - 1) ? 0 : gap;
      }
    });

    itemTouchHelper = new ItemTouchHelper(new ItemTouchHelper.Callback() {
      @Override
      public int getMovementFlags(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
        // 只允许上下拖动排序，不允许左右滑动删除
        return makeMovementFlags(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
      }

      @Override
      public boolean onMove(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder from, @NonNull RecyclerView.ViewHolder to) {
        int fromPos = from.getBindingAdapterPosition();
        int toPos = to.getBindingAdapterPosition();
        if (fromPos == RecyclerView.NO_POSITION || toPos == RecyclerView.NO_POSITION) return false;
        Device moved = AdbTools.devicesList.remove(fromPos);
        AdbTools.devicesList.add(toPos, moved);
        // notifyItemMoved 触发官方 DefaultItemAnimator 的让位动画
        notifyItemMoved(fromPos, toPos);
        return true;
      }

      @Override
      public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
        // 不启用侧滑
      }

      @Override
      public boolean isLongPressDragEnabled() {
        // 关闭长按拖动，只能由右侧把手触发
        return false;
      }

      @Override
      public void onSelectedChanged(@Nullable RecyclerView.ViewHolder viewHolder, int actionState) {
        super.onSelectedChanged(viewHolder, actionState);
        // 拖动时抬升（缩放由按下反馈统一处理，避免动画冲突）
        if (viewHolder != null && actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
          viewHolder.itemView.setElevation(8f);
        }
      }

      @Override
      public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder viewHolder) {
        super.clearView(recyclerView, viewHolder);
        // 放下时恢复，并持久化排序结果
        viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
        viewHolder.itemView.setElevation(0f);
        AppData.dbHelper.updateSortOrder(AdbTools.devicesList);
      }
    });
    itemTouchHelper.attachToRecyclerView(recyclerView);
  }

  // 卡片长按事件
  private void onLongClickCard(Device device) {
    ItemSetDeviceBinding itemSetDeviceBinding = ItemSetDeviceBinding.inflate(LayoutInflater.from(context));
    Dialog dialog = ViewTools.createDialog(context, true, itemSetDeviceBinding.getRoot());
    // 有线设备
    itemSetDeviceBinding.buttonStartWireless.setVisibility(device.isLinkDevice() ? View.VISIBLE : View.GONE);
    // 设置监听
    itemSetDeviceBinding.buttonStartWireless.setOnClickListener(v -> {
      dialog.cancel();
      restartWireless(device);
    });
    itemSetDeviceBinding.buttonRecover.setOnClickListener(v -> {
      dialog.cancel();
      reset(device);
    });
    itemSetDeviceBinding.buttonChange.setOnClickListener(v -> {
      dialog.cancel();
      Intent intent = new Intent(context, DeviceDetailActivity.class);
      intent.putExtra("uuid", device.uuid);
      context.startActivity(intent);
    });
    itemSetDeviceBinding.buttonClone.setOnClickListener(v -> {
      dialog.cancel();
      cloneDevice(device);
    });
    itemSetDeviceBinding.buttonDelete.setOnClickListener(v -> {
      AppData.dbHelper.delete(device);
      update();
      dialog.cancel();
    });
    dialog.show();
    itemSetDeviceBinding.buttonPushFile.setOnClickListener(v -> {
      dialog.cancel();
      sendFileDevice = device;
      Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
      intent.setType("*/*");
      intent.addCategory(Intent.CATEGORY_OPENABLE);
      intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, false);
      ((Activity) context).startActivityForResult(intent, 1);
    });
  }

  private void queryDevices() {
    ArrayList<Device> rawDevices = AppData.dbHelper.getAll();
    // 按数据库 sortOrder（拖动排序的结果）顺序显示；仅过滤掉不在线的有线设备，
    // 不再强制"有线在前无线在后"分组，否则会打乱用户拖动排序的结果。
    AdbTools.devicesList.clear();
    for (Device device : rawDevices) {
      if (device.isLinkDevice()) {
        if (AdbTools.usbDevicesList.containsKey(device.address)) AdbTools.devicesList.add(device);
      } else if (device.isNetworkDevice()) {
        AdbTools.devicesList.add(device);
      }
    }
  }

  private void restartWireless(Device device) {
    Pair<ItemLoadingBinding, Dialog> loading = ViewTools.createLoading(context);
    loading.second.show();
    AdbTools.restartOnTcpip(device, result -> AppData.uiHandler.post(() -> {
      loading.second.cancel();
      Toast.makeText(context, context.getString(result ? R.string.toast_success : R.string.toast_fail), Toast.LENGTH_SHORT).show();
    }));
  }

  // 克隆设备：复制全部配置，换一个新的 uuid，名称追加“克隆”标识
  private void cloneDevice(Device device) {
    Device cloned = device.clone(UUID.randomUUID().toString());
    cloned.name = device.name + context.getString(R.string.device_clone_suffix);
    AppData.dbHelper.insert(cloned);
    update();
    Toast.makeText(context, context.getString(R.string.toast_success), Toast.LENGTH_SHORT).show();
  }

  private void reset(Device device) {
    Pair<ItemLoadingBinding, Dialog> loading = ViewTools.createLoading(context);
    loading.second.show();
    AdbTools.runOnceCmd(device, "wm size reset", result -> AppData.uiHandler.post(() -> {
      loading.second.cancel();
      Toast.makeText(context, context.getString(result ? R.string.toast_success : R.string.toast_fail), Toast.LENGTH_SHORT).show();
    }));
  }

  public void pushFile(InputStream inputStream, String fileName) {
    if (inputStream == null) return;
    Pair<ItemLoadingBinding, Dialog> loading = ViewTools.createLoading(context);
    loading.second.show();
    AdbTools.pushFile(sendFileDevice, inputStream, fileName, process -> AppData.uiHandler.post(() -> {
      if (process < 0) {
        loading.second.cancel();
        Toast.makeText(context, context.getString(R.string.toast_fail), Toast.LENGTH_SHORT).show();
      } else if (process == 100) {
        loading.second.cancel();
        Toast.makeText(context, context.getString(R.string.toast_success), Toast.LENGTH_SHORT).show();
      } else loading.first.text.setText(process + " %");
    }));
  }

  public void update() {
    queryDevices();
    notifyDataSetChanged();
  }

}
