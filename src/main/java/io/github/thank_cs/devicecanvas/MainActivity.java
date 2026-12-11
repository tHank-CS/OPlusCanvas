package io.github.thank_cs.devicecanvas;

import static io.github.thank_cs.devicecanvas.DeviceKeys.CARD;
import static io.github.thank_cs.devicecanvas.DeviceKeys.DETAIL;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.text.DateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MainActivity extends Activity {
    private static final int PICK_IMAGE = 140;
    private static final String OPEN_DEVICE_SPACE = "com.oplus.mydevices.ACTION_DEVICE_CARD_HOME_ACTIVITY";
    private static final String CONTROL_CENTER_HINT = "请从控制中心打开设备空间。";
    private static final Pattern VERSION_NUMBER = Pattern.compile("^\\d+\\.\\d+\\.\\d+");
    private static final int PAPER = Color.rgb(242, 245, 242);
    private static final int TEXT = Color.rgb(25, 46, 40);
    private static final int MUTED = Color.rgb(63, 84, 76);
    private static final int GREEN = Color.rgb(8, 102, 78);
    private static final int MINT = Color.rgb(224, 239, 231);
    private static final int LINE = Color.rgb(216, 229, 220);
    private final ExecutorService imageWorker = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> previews = new LruCache<>(90);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ContentObserver observer = new ContentObserver(ui) {
        @Override public void onChange(boolean ownChange) {
            if (!importing) render();
        }
    };
    private ImageStore store;
    private ScrollView scroller;
    private LinearLayout content;
    private TextView hint;
    private Button deviceTab;
    private Button poolTab;
    private Button poolImportButton;
    private boolean poolPage;
    private boolean importing;
    private String pendingCard;
    private String pendingSlot;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = ImageStore.get(this);
        if (state != null) {
            poolPage = state.getBoolean("poolPage");
            pendingCard = state.getString("card");
            pendingSlot = state.getString("slot");
        }
        LinearLayout root = column();
        root.setBackgroundColor(PAPER);
        LinearLayout header = column();
        header.setPadding(dp(20), dp(14), dp(20), dp(6));
        root.addView(header);
        LinearLayout title = row();
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.addView(text(getString(R.string.app_name), 26, TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        String version = installedVersion();
        if (!version.isEmpty()) {
            TextView versionBadge = text(version, 12, GREEN, true);
            versionBadge.setSingleLine(true);
            versionBadge.setContentDescription("版本 " + version);
            versionBadge.setBackground(shape(MINT, 8, LINE));
            versionBadge.setPadding(dp(9), dp(4), dp(9), dp(4));
            LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            badgeParams.setMarginStart(dp(10));
            title.addView(versionBadge, badgeParams);
        }
        header.addView(title);
        attach(header, text(getString(R.string.app_subtitle), 14, MUTED, false), 3);
        hint = text("", 13, MUTED, false);
        attach(header, hint, 6);

        LinearLayout tabs = row();
        deviceTab = button("设备", false, v -> selectTab(false));
        poolTab = button("图片池", false, v -> selectTab(true));
        pair(tabs, deviceTab, poolTab);
        attach(header, tabs, 14);

        scroller = new ScrollView(this);
        scroller.setFillViewport(true);
        scroller.setClipToPadding(false);
        content = column();
        content.setPadding(dp(20), dp(8), dp(20), dp(24));
        scroller.addView(content, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroller, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        getContentResolver().registerContentObserver(ImageStore.BRIDGE, true, observer);
    }

    private String installedVersion() {
        try {
            return baseVersion(getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    private static String baseVersion(String versionName) {
        Matcher match = VERSION_NUMBER.matcher(versionName == null ? "" : versionName);
        return match.lookingAt() ? match.group() : "";
    }

    @Override protected void onResume() {
        super.onResume();
        render();
        getContentResolver().notifyChange(ImageStore.BRIDGE.buildUpon().appendPath("config").build(), null);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putBoolean("poolPage", poolPage);
        out.putString("card", pendingCard);
        out.putString("slot", pendingSlot);
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        getContentResolver().unregisterContentObserver(observer);
        imageWorker.shutdown();
        super.onDestroy();
    }

    private void selectTab(boolean pool) {
        if (poolPage == pool) return;
        poolPage = pool;
        scroller.scrollTo(0, 0);
        render();
    }

    private void render() {
        if (content == null || isFinishing() || isDestroyed()) return;
        int previousScroll = scroller.getScrollY();
        content.removeAllViews();
        poolImportButton = null;
        styleButton(deviceTab, !poolPage);
        styleButton(poolTab, poolPage);
        deviceTab.setSelected(!poolPage);
        poolTab.setSelected(poolPage);
        try {
            if (poolPage) showPool(store.pool());
            else showDevices(store.devices());
        } catch (Exception e) {
            hint.setText("模块数据暂时无法读取");
            empty("读取失败", "关闭并重新打开模块后再试。");
        }
        if (previousScroll > 0) scroller.post(() -> scroller.scrollTo(0, previousScroll));
    }

    private void showDevices(List<ImageStore.Device> devices) throws Exception {
        long seen = store.snapshotTime();
        hint.setText(seen == 0 ? "等待设备空间同步" : "上次同步 " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(seen)));
        if (devices.isEmpty()) {
            String message = seen == 0
                    ? "在 LSPosed 或 Vector 中启用本模块并勾选设备空间。首次安装或更新后，请先结束设备空间的旧进程，再打开首页同步。"
                    : "模块已收到设备空间的列表。添加设备并重新打开设备空间后，这里会显示对应卡片。";
            LinearLayout panel = empty(seen == 0 ? "还没有同步设备" : "设备空间没有卡片", message);
            attach(panel, button("跳转设备空间", true, v -> openDeviceSpace()), 12);
            attach(panel, text("如果无法跳转，请从控制中心打开设备空间。", 12, MUTED, false), 6);
            return;
        }
        Map<String, String> imageNames = new HashMap<>();
        for (ImageStore.PoolImage image : store.pool()) imageNames.put(image.id(), image.name());
        for (ImageStore.Device device : devices) {
            LinearLayout panel = panel();
            panel.addView(text(device.name().isEmpty() ? "未命名设备" : device.name(), 18, TEXT, true));
            attach(panel, text(type(device.type()) + " · " + transport(device) + " · " + connection(device.state()), 13, MUTED, false), 5);
            String label = device.card().substring(1, 9).toUpperCase(Locale.ROOT);
            String id = device.model().isEmpty() ? "设备编号 " + label : "型号 " + device.model() + " · 设备编号 " + label;
            attach(panel, text(id, 12, MUTED, false), 4);

            LinearLayout images = row();
            pair(images, pictureSlot(device, CARD, imageNames), pictureSlot(device, DETAIL, imageNames));
            attach(panel, images, 14);
            attach(content, panel, 10);
        }
    }

    private void openDeviceSpace() {
        try {
            startActivity(new Intent(OPEN_DEVICE_SPACE).setPackage(DeviceKeys.HOST));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, CONTROL_CENTER_HINT, Toast.LENGTH_LONG).show();
        }
    }

    private View pictureSlot(ImageStore.Device device, String slot, Map<String, String> names) throws Exception {
        String selected = store.imageFor(device.card(), slot);
        LinearLayout group = column();
        ImageView preview = preview(selected, 74);
        group.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(74)));
        Button change = button(CARD.equals(slot) ? "换卡片图" : "换详情大图", false, v -> choose(device, slot));
        change.setContentDescription((device.name().isEmpty() ? "未命名设备" : device.name()) + "，" + change.getText());
        attach(group, change, 5);
        String label = names.getOrDefault(selected, selected.isEmpty() ? "系统默认" : "图片不可用");
        TextView caption = text(label, 12, MUTED, false);
        caption.setMaxLines(2);
        if (DETAIL.equals(slot) && device.bluetooth().isEmpty()) caption.setText(label + " · 详情入口待识别");
        attach(group, caption, 2);
        return group;
    }

    private void showPool(List<ImageStore.PoolImage> images) throws Exception {
        hint.setText(images.size() + " 张图片 · 仅保存在本机");
        poolImportButton = button(importing ? "正在导入…" : "导入图片", true, v -> pick(null, null));
        poolImportButton.setEnabled(!importing);
        attach(content, poolImportButton, 8);
        if (images.isEmpty()) {
            empty("图片池为空", "可以一次选择多张图片，导入后为卡片图或详情大图选用。");
            return;
        }
        for (ImageStore.PoolImage image : images) {
            LinearLayout panel = row();
            panel.setGravity(Gravity.CENTER_VERTICAL);
            decorate(panel);
            panel.addView(preview(image.id(), 60), new LinearLayout.LayoutParams(dp(68), dp(60)));

            boolean assigned = store.isAssigned(image.id());
            LinearLayout labels = column();
            TextView name = text(image.name(), 15, TEXT, true);
            name.setMaxLines(2);
            labels.addView(name);
            attach(labels, text(assigned ? "正在使用" : "可选用", 12, MUTED, false), 4);
            LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            labelParams.setMarginStart(dp(12));
            panel.addView(labels, labelParams);

            Button delete = button("删除", false, v -> confirmDelete(image));
            delete.setEnabled(!assigned);
            delete.setContentDescription("删除 " + image.name());
            panel.addView(delete);
            attach(content, panel, 10);
        }
    }

    private void confirmDelete(ImageStore.PoolImage image) {
        new AlertDialog.Builder(this).setTitle("删除这张图片？").setMessage(image.name())
                .setNegativeButton("取消", null).setPositiveButton("删除", (dialog, which) -> {
                    try {
                        store.delete(image);
                        previews.remove(image.id());
                        render();
                    } catch (Exception e) {
                        error("删除失败", e);
                    }
                }).show();
    }

    private void choose(ImageStore.Device device, String slot) {
        try {
            List<ImageStore.PoolImage> pictures = store.pool();
            int selected = -1;
            String current = store.imageFor(device.card(), slot);
            String[] labels = new String[pictures.size() + 2];
            labels[0] = "使用系统默认图";
            labels[1] = "导入新图片…";
            if (current.isEmpty()) selected = 0;
            for (int i = 0; i < pictures.size(); i++) {
                labels[i + 2] = pictures.get(i).name();
                if (current.equals(pictures.get(i).id())) selected = i + 2;
            }
            new AlertDialog.Builder(this).setTitle(CARD.equals(slot) ? "选择卡片图" : "选择详情大图")
                    .setSingleChoiceItems(new PictureChoices(labels, pictures, selected), selected, (dialog, which) -> {
                        dialog.dismiss();
                        if (which == 1) pick(device.card(), slot);
                        else {
                            try {
                                store.assign(device.card(), slot, which == 0 ? "" : pictures.get(which - 2).id());
                            } catch (Exception e) {
                                error("保存失败", e);
                            }
                        }
                    }).setNegativeButton("取消", null).show();
        } catch (Exception e) {
            error("图片池暂不可读", e);
        }
    }

    private void pick(String card, String slot) {
        if (importing) return;
        pendingCard = card;
        pendingSlot = slot;
        Intent request = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
        if (card == null) request.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(request, PICK_IMAGE);
        } catch (ActivityNotFoundException e) {
            pendingCard = null;
            pendingSlot = null;
            error("无法打开图片选择器", e);
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_IMAGE) return;
        String card = pendingCard;
        String slot = pendingSlot;
        pendingCard = null;
        pendingSlot = null;
        if (resultCode != RESULT_OK || data == null) return;
        List<Uri> selected = selectedImages(data, card == null);
        if (selected.isEmpty()) return;
        importing = true;
        if (poolImportButton != null) {
            poolImportButton.setText("正在导入…");
            poolImportButton.setEnabled(false);
        }
        imageWorker.execute(() -> {
            int imported = 0;
            Exception problem = null;
            for (Uri source : selected) {
                try {
                    ImageStore.PoolImage photo = store.importImage(source);
                    if (card != null) store.assign(card, slot, photo.id());
                    imported++;
                } catch (ImageStore.PoolFullException e) {
                    problem = e;
                    break;
                } catch (Exception e) {
                    if (problem == null) problem = e;
                }
            }
            int saved = imported;
            Exception failure = problem;
            ui.post(() -> finishImport(card == null, selected.size(), saved, failure));
        });
    }

    private static List<Uri> selectedImages(Intent data, boolean multiple) {
        LinkedHashSet<Uri> selected = new LinkedHashSet<>();
        ClipData clips = data.getClipData();
        if (clips != null) {
            for (int i = 0; i < clips.getItemCount(); i++) {
                Uri uri = clips.getItemAt(i).getUri();
                if (uri == null) continue;
                selected.add(uri);
                if (!multiple) break;
            }
        }
        if ((multiple || selected.isEmpty()) && data.getData() != null) selected.add(data.getData());
        return List.copyOf(selected);
    }

    private void finishImport(boolean pool, int total, int saved, Exception failure) {
        importing = false;
        render();
        if (isFinishing() || isDestroyed()) return;
        if (!pool) {
            if (failure != null) error("图片导入或设置失败", failure);
            return;
        }
        if (saved == total) {
            Toast.makeText(this, "已导入 " + saved + " 张图片", Toast.LENGTH_SHORT).show();
            return;
        }
        String message = "已导入 " + saved + " 张，" + (total - saved) + " 张未导入。";
        if (failure instanceof IOException && failure.getMessage() != null) message += "\n" + failure.getMessage();
        new AlertDialog.Builder(this).setTitle("图片导入结果").setMessage(message)
                .setPositiveButton("确定", null).show();
    }

    private ImageView preview(String id, int height) {
        ImageView image = new ImageView(this);
        image.setBackground(shape(MINT, 10, 0));
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setMinimumHeight(dp(height));
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (!ImageStore.isImageId(id)) return image;
        Bitmap saved = previews.get(id);
        if (saved != null) image.setImageBitmap(saved);
        else {
            FilePreview file = new FilePreview(store.imageFile(id).getAbsolutePath(), new WeakReference<>(image));
            imageWorker.execute(() -> {
                if (file.view().get() == null) return;
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(file.path(), bounds);
                BitmapFactory.Options options = new BitmapFactory.Options();
                int max = Math.max(bounds.outWidth, bounds.outHeight);
                options.inSampleSize = 1;
                while (max > 256) {
                    max /= 2;
                    options.inSampleSize *= 2;
                }
                Bitmap bitmap = BitmapFactory.decodeFile(file.path(), options);
                if (bitmap != null) ui.post(() -> {
                    ImageView target = file.view().get();
                    if (target != null && !isDestroyed()) {
                        previews.put(id, bitmap);
                        target.setImageBitmap(bitmap);
                    }
                });
            });
        }
        return image;
    }

    private LinearLayout empty(String title, String message) {
        LinearLayout panel = panel();
        panel.addView(text(title, 19, TEXT, true));
        attach(panel, text(message, 14, MUTED, false), 7);
        attach(content, panel, 10);
        return panel;
    }

    private LinearLayout panel() { LinearLayout panel = column(); decorate(panel); return panel; }

    private void decorate(LinearLayout panel) {
        panel.setBackground(shape(Color.WHITE, 16, LINE));
        panel.setPadding(dp(14), dp(13), dp(14), dp(13));
    }

    private void attach(LinearLayout parent, View child, int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(top);
        parent.addView(child, params);
    }

    private void pair(LinearLayout parent, View first, View second) {
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        left.setMarginEnd(dp(8));
        parent.addView(first, left);
        parent.addView(second, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private Button button(String label, boolean primary, View.OnClickListener action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextSize(14);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(9), dp(6), dp(9), dp(6));
        button.setStateListAnimator(null);
        button.setOnClickListener(action);
        styleButton(button, primary);
        return button;
    }

    private void styleButton(Button button, boolean active) {
        int[][] states = {{-android.R.attr.state_enabled}, {android.R.attr.state_focused}, {}};
        button.setTextColor(new ColorStateList(states, new int[] {MUTED, active ? Color.WHITE : GREEN, active ? Color.WHITE : GREEN}));
        GradientDrawable defaultShape = shape(active ? GREEN : MINT, 10, 0);
        android.graphics.drawable.StateListDrawable fill = new android.graphics.drawable.StateListDrawable();
        fill.addState(states[0], shape(PAPER, 10, LINE));
        fill.addState(states[1], shape(active ? GREEN : MINT, 10, active ? TEXT : GREEN));
        fill.addState(states[2], defaultShape);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2808664E), fill, null));
    }

    private GradientDrawable shape(int color, int radius, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        if (stroke != 0) shape.setStroke(dp(1), stroke);
        return shape;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private LinearLayout row() { return new LinearLayout(this); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void error(String title, Exception e) {
        if (!isFinishing() && !isDestroyed()) new AlertDialog.Builder(this).setTitle(title)
                .setMessage(e instanceof IOException && e.getMessage() != null ? e.getMessage() : "请重试，或换一张常见图片格式的文件。")
                .setPositiveButton("确定", null).show();
    }

    private String type(String value) {
        String normalized = value.toUpperCase(Locale.ROOT);
        if (normalized.contains("HEADSET") || normalized.contains("EARPHONE") || normalized.contains("AIRPOD")) return "耳机";
        if (normalized.contains("SPEAKER") || normalized.contains("A2DP")) return "音频设备";
        return switch (normalized) {
            case "WATCH" -> "手表";
            case "BAND", "WRISTBAND" -> "手环";
            case "PAD", "TABLET" -> "平板";
            case "PC", "COMPUTER", "LAPTOP" -> "电脑";
            case "PHONE", "MOBILE" -> "手机";
            case "CAMERA", "DOORBELL" -> "摄像设备";
            case "BLUETOOTH", "BT", "BTDEVICE" -> "蓝牙设备";
            case "", "UNKNOWN" -> "未知类型";
            default -> value;
        };
    }

    private String transport(ImageStore.Device device) {
        String source = device.transport();
        if (!device.bluetooth().isEmpty() || "BLUETOOTH".equals(source) || "BTDEVICE".equals(device.type())
                || device.type().startsWith("BT_")) return "蓝牙";
        if ("WIFI".equals(source) || "WI_FI".equals(source) || "WLAN".equals(source)) return "Wi-Fi";
        if ("USB".equals(source) || "NFC".equals(source)) return source;
        return "连接方式未知";
    }

    private String connection(String state) {
        return switch (state.toUpperCase(Locale.ROOT)) {
            case "CONNECTED", "ONLINE" -> "已连接";
            case "CONNECTING" -> "连接中";
            case "DISCONNECTING" -> "断开中";
            case "DISCONNECTED", "OFFLINE" -> "未连接";
            case "DISCOVERED" -> "已发现";
            case "UNAVAILABLE" -> "不可用";
            case "", "UNKNOWN" -> "状态未知";
            default -> state;
        };
    }

    private record FilePreview(String path, WeakReference<ImageView> view) {}

    private final class PictureChoices extends BaseAdapter {
        private final String[] labels;
        private final List<ImageStore.PoolImage> pictures;
        private final int selected;

        PictureChoices(String[] labels, List<ImageStore.PoolImage> pictures, int selected) {
            this.labels = labels;
            this.pictures = pictures;
            this.selected = selected;
        }

        @Override public int getCount() { return labels.length; }
        @Override public Object getItem(int position) { return labels[position]; }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout item = row();
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(20), dp(6), dp(20), dp(6));
            item.setMinimumHeight(dp(52));
            if (position >= 2) item.addView(preview(pictures.get(position - 2).id(), 46), new LinearLayout.LayoutParams(dp(46), dp(46)));
            TextView label = text(labels[position], 15, selected == position ? GREEN : TEXT, selected == position);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (position >= 2) params.setMarginStart(dp(12));
            item.addView(label, params);
            if (selected == position) item.addView(text("当前", 12, GREEN, true));
            return item;
        }
    }
}
