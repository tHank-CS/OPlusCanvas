package io.github.thank_cs.devicecanvas;

import static io.github.thank_cs.devicecanvas.DeviceKeys.CARD;
import static io.github.thank_cs.devicecanvas.DeviceKeys.DETAIL;

import android.app.Application;
import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SpaceHook implements IXposedHookLoadPackage {
    private static final String OPLUS = "com.oplus.mydevices.";
    private static final String DATA = OPLUS + "domain.entities.cards.QuickCardDeviceData";
    private static final String TYPE = OPLUS + "domain.entities.device.DeviceType";
    private static final String CONVERTER = OPLUS + "quickapp.data.QuickCardDeviceDataConverter";
    private static final String BT_VIEW = OPLUS + "bluetooth.BlueToothCardView";
    private static final String COOPERATE = "com.heytap.mydevices.plugin.bluetooth.cooperate.ui.CooperateBluetoothDetailPanelFragment";

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam param) {
        if (!DeviceKeys.hostProcess(param.packageName, param.processName)) return;
        AtomicBoolean started = new AtomicBoolean();
        XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class, new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam call) {
                Context context = (Context) call.args[0];
                if (!DeviceKeys.HOST.equals(context.getPackageName()) || !started.compareAndSet(false, true)) return;
                try {
                    long version = context.getPackageManager().getPackageInfo(DeviceKeys.HOST, 0).getLongVersionCode();
                    if (!DeviceKeys.supportsHostVersion(version)) {
                        XposedBridge.log("OPlusCanvas: unsupported host version " + version);
                        return;
                    }
                    new Hooks(context, param.classLoader, (DeviceKeys.HOST + ":cards").equals(param.processName)).install();
                } catch (Exception | LinkageError e) {
                    XposedBridge.log("OPlusCanvas: initialization skipped: " + e.getClass().getSimpleName());
                }
            }
        });
    }

    private interface HookAction {
        void run(XC_MethodHook.MethodHookParam call) throws Throwable;
    }

    private static final class Hooks {
        private static final int MAX_METADATA = ImageStore.MAX_DEVICES * 2;
        private static final long SNAPSHOT_REFRESH_MS = 30_000;
        private static final long MAX_DETAIL_WAIT_MS = 500;
        private final Context context;
        private final ClassLoader loader;
        private final HostArtworkStore hostArtwork;
        private final boolean writesArtworkCache;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final ExecutorService work = Executors.newSingleThreadExecutor(r -> new Thread(r, "OPlusCanvas"));
        private final Set<String> reportedErrors = ConcurrentHashMap.newKeySet();
        private final Map<String, Metadata> metadata = new LinkedHashMap<>();
        private final Map<Object, CardBinding> cardImages = new WeakHashMap<>();
        private final Map<View, WeakReference<ImageView>> detailsByOwner = new WeakHashMap<>();
        private final Map<ImageView, DetailBinding> detailImages = new WeakHashMap<>();
        private final Set<String> loadingDetailImages = new HashSet<>();
        private final LruCache<String, Bitmap> bitmaps = new LruCache<>(12 * 1024 * 1024) {
            @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
        };
        private final Runnable sendSnapshot = this::sendSnapshot;
        private final Runnable requestConfig = () -> work.execute(this::loadConfiguration);
        private List<ImageStore.Device> visibleCards;
        private JSONObject assignments = new JSONObject();
        private JSONObject bluetoothRoutes = new JSONObject();
        private Set<String> cachedImages = Set.of();
        private String configuration = "";
        private String syncedArtwork = "";
        private ArtworkConfiguration lastLiveConfiguration;
        private boolean reportedArtworkFallback;
        private String lastSnapshot = "";
        private long lastSnapshotAt;
        private Method paintCard;
        private boolean configurationReady;
        private boolean bridgeAvailable;
        private boolean paintingDetail;

        Hooks(Context context, ClassLoader loader, boolean writesArtworkCache) {
            this.context = context;
            this.loader = loader;
            this.writesArtworkCache = writesArtworkCache;
            hostArtwork = new HostArtworkStore(new File(context.getNoBackupFilesDir(), "opluscanvas"));
        }

        void install() {
            hook("metadata", CONVERTER, "h", null, this::readMetadata,
                    OPLUS + "domain.ports.device.IDevice", CONVERTER + "$c", CONVERTER + "$e", CONVERTER + "$d", boolean.class);
            hook("snapshot", OPLUS + "deviceui.devicecard.adapter.DeviceCardAdapter", "J", null,
                    this::readSnapshot, List.class);
            try {
                paintCard = XposedHelpers.findMethodExact(type("aa.Mn"), "d", String.class, String.class, type(TYPE), Integer.class);
                XposedBridge.hookMethod(paintCard, callback("card image", this::replaceCardUri, null));
                hook("card bind", "aa.vn", "h", this::bindCard, null, DATA);
                hook("card release", "aa.vn", "i", this::unbindCard, null);
            } catch (Exception | LinkageError e) {
                report("card image setup", e);
            }
            hook("detail image", BT_VIEW, "k", this::unbindDetail, this::bindDetail);
            hook("detail address", BT_VIEW, "setBluetoothAddress", this::unbindDetail, this::bindDetail, String.class);
            hook("multi battery image", BT_VIEW, "g", this::unbindDetail, this::bindDetail, Drawable.class);
            hook("cooperate detail", COOPERATE, "initView", null, this::bindCooperateDetail, View.class);
            hook("cooperate release", COOPERATE, "onDestroyView", this::unbindCooperateDetail, null);
            XposedHelpers.findAndHookMethod(ImageView.class, "setImageDrawable", Drawable.class,
                    callback("detail drawable", this::interceptDetailDrawable, null));

            ContentObserver observer = new ContentObserver(main) {
                @Override public void onChange(boolean selfChange, Uri uri) {
                    String reason = uri == null ? "" : uri.getLastPathSegment();
                    if ("pool".equals(reason)) return;
                    main.removeCallbacks(requestConfig);
                    main.postDelayed(requestConfig, 90);
                    if ("config".equals(reason) && visibleCards != null) scheduleSnapshot();
                }
            };
            try {
                context.getContentResolver().registerContentObserver(ImageStore.BRIDGE, true, observer);
            } catch (RuntimeException e) {
                report("configuration observer", e);
            }
            work.execute(this::loadConfiguration);
        }

        private void readMetadata(XC_MethodHook.MethodHookParam call) {
            if (call.getResult() == null) return;
            String key = DeviceKeys.card(value(call.getResult(), "getId"));
            if (key.isEmpty()) return;
            Object device = call.args[0];
            String mac = DeviceKeys.bluetooth(value(device, "getMacAddress"));
            boolean bluetooth = Boolean.TRUE.equals(invoke(device, "isSupportBlueToothDevice"));
            String source = value(device, "getSourceType");
            String type = value(call.getResult(), "getDeviceType");
            bluetooth |= "BLUETOOTH".equals(source) || "BTDEVICE".equals(type) || type.startsWith("BT_");
            Metadata details = new Metadata(bluetooth ? mac : "", bluetooth ? "BLUETOOTH" : source);
            main.post(() -> {
                if (metadata.size() >= MAX_METADATA && !metadata.containsKey(key)) {
                    metadata.remove(metadata.keySet().iterator().next());
                }
                if (!details.equals(metadata.put(key, details)) && visibleCards != null) scheduleSnapshot();
            });
        }

        private void readSnapshot(XC_MethodHook.MethodHookParam call) {
            List<?> rows = (List<?>) call.args[0];
            List<ImageStore.Device> snapshot = new ArrayList<>();
            Set<String> unique = new HashSet<>();
            for (Object row : rows) {
                if (row == null || !(OPLUS + "deviceui.devicecard.c$a").equals(row.getClass().getName())) continue;
                Object data = invoke(row, "b");
                String key = DeviceKeys.card(value(data, "getId"));
                if (key.isEmpty() || !unique.add(key)) continue;
                snapshot.add(new ImageStore.Device(key, "", value(data, "getName"), value(data, "getDeviceType"),
                        "", value(data, "getConnectState"), value(data, "getModelId")));
                if (snapshot.size() == ImageStore.MAX_DEVICES) break;
            }
            main.post(() -> {
                visibleCards = snapshot;
                scheduleSnapshot();
            });
        }

        private void scheduleSnapshot() {
            main.removeCallbacks(sendSnapshot);
            main.postDelayed(sendSnapshot, 180);
        }

        private void sendSnapshot() {
            if (visibleCards == null) return;
            try {
                JSONArray result = new JSONArray();
                for (ImageStore.Device card : visibleCards) {
                    Metadata data = metadata.get(card.card());
                    result.put(data == null ? card.encode() : new ImageStore.Device(card.card(), data.bluetooth(),
                            card.name(), card.type(), data.transport(), card.state(), card.model()).encode());
                }
                String snapshot = result.toString();
                work.execute(() -> {
                    try {
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (!snapshot.equals(lastSnapshot) || now - lastSnapshotAt >= SNAPSHOT_REFRESH_MS) {
                            Bundle extras = new Bundle();
                            extras.putString("data", snapshot);
                            Bundle response = context.getContentResolver().call(ImageStore.BRIDGE, "snapshot", null, extras);
                            if (response != null) {
                                lastSnapshot = snapshot;
                                lastSnapshotAt = now;
                                readConfig(response);
                            }
                        }
                    } catch (Exception e) {
                        report("device synchronization", e);
                    }
                });
            } catch (Exception e) {
                report("snapshot serialization", e);
            }
        }

        private void loadConfiguration() {
            try {
                if (readConfig(context.getContentResolver().call(ImageStore.BRIDGE, "config", null, null))) return;
            } catch (Exception e) {
                report("read configuration", e);
            }
            try {
                ArtworkConfiguration local = lastLiveConfiguration;
                if (local == null) {
                    String saved = hostArtwork.readConfiguration();
                    if (saved != null) local = ArtworkConfiguration.parse(saved);
                }
                if (local != null) {
                    Set<String> available = hostArtwork.available(local.images());
                    publishConfiguration(local, available, false);
                    if (!reportedArtworkFallback) {
                        reportedArtworkFallback = true;
                        XposedBridge.log("OPlusCanvas: bridge unavailable, using local artwork cache: " + available.size());
                    }
                    return;
                }
            } catch (Exception e) {
                report("read cached configuration", e);
            }
            main.post(() -> {
                if (!configurationReady) {
                    configurationReady = true;
                    refreshDetailImages();
                }
            });
        }

        private boolean readConfig(Bundle response) throws Exception {
            if (response == null) return false;
            String data = response.getString("data");
            if (data == null) return false;
            ArtworkConfiguration live = ArtworkConfiguration.parse(data);
            lastLiveConfiguration = live;
            Set<String> existing = hostArtwork.available(live.images());
            publishConfiguration(live, existing, true);
            if (writesArtworkCache && (!syncedArtwork.equals(data) || !existing.equals(live.images()))) {
                work.execute(() -> syncArtwork(live));
            }
            return true;
        }

        private void syncArtwork(ArtworkConfiguration artwork) {
            if (lastLiveConfiguration != artwork) return;
            try {
                hostArtwork.sync(artwork.encoded(), artwork.images(),
                        id -> context.getContentResolver().openInputStream(bridgeImageUri(id)));
                syncedArtwork = artwork.encoded();
                publishConfiguration(artwork, hostArtwork.available(artwork.images()), true);
                XposedBridge.log("OPlusCanvas: local artwork synchronized: " + artwork.images().size());
            } catch (Exception e) {
                report("cache assigned artwork", e);
            }
        }

        private void publishConfiguration(ArtworkConfiguration artwork, Set<String> cached, boolean live) {
            main.post(() -> {
                boolean redraw = !configurationReady || !configuration.equals(artwork.encoded()) || bridgeAvailable != live;
                configurationReady = true;
                configuration = artwork.encoded();
                assignments = artwork.assignments();
                bluetoothRoutes = artwork.bluetoothRoutes();
                cachedImages = cached;
                bridgeAvailable = live;
                if (redraw) refreshImages();
            });
        }

        private void bindCard(XC_MethodHook.MethodHookParam call) {
            Object helper = XposedHelpers.getObjectField(call.thisObject, "e");
            String key = DeviceKeys.card(value(call.args[0], "getId"));
            if (helper != null) cardImages.put(helper, new CardBinding(key));
        }

        private void unbindCard(XC_MethodHook.MethodHookParam call) {
            cardImages.remove(XposedHelpers.getObjectField(call.thisObject, "e"));
        }

        private void replaceCardUri(XC_MethodHook.MethodHookParam call) {
            CardBinding binding = cardImages.get(call.thisObject);
            if (binding == null) return;
            binding.stockArguments = call.args.clone();
            String selected = cardImageUri(binding.key);
            binding.selected = selected;
            if (!selected.isEmpty()) call.args[0] = selected;
        }

        private void unbindDetail(XC_MethodHook.MethodHookParam call) {
            clearDetail((View) call.thisObject);
        }

        private void bindDetail(XC_MethodHook.MethodHookParam call) {
            View card = (View) call.thisObject;
            Object multi = XposedHelpers.getObjectField(card, "o");
            boolean multiMode = "MULTI".equals(enumOrString(XposedHelpers.getObjectField(card, "f")));
            ImageView image = (ImageView) XposedHelpers.getObjectField(card, "g");
            if (multiMode) image = multi instanceof View ? namedImage((View) multi, "airpods_image") : null;
            if (image != null) trackDetail(card, image, (String) XposedHelpers.getObjectField(card, "c"), multiMode);
        }

        private void bindCooperateDetail(XC_MethodHook.MethodHookParam call) {
            Object root = XposedHelpers.getObjectField(call.thisObject, "panelBodyRoot");
            if (root instanceof View) {
                ImageView image = namedImage((View) root, "device_icon");
                String mac = (String) XposedHelpers.getObjectField(call.thisObject, "mac");
                if (image != null) trackDetail((View) root, image, mac, false);
            }
        }

        private void unbindCooperateDetail(XC_MethodHook.MethodHookParam call) {
            Object root = XposedHelpers.getObjectField(call.thisObject, "panelBodyRoot");
            if (root instanceof View) clearDetail((View) root);
        }

        private void trackDetail(View owner, ImageView image, String address, boolean replaceBackground) {
            String key = DeviceKeys.bluetooth(address);
            WeakReference<ImageView> reference = detailsByOwner.get(owner);
            DetailBinding current = detailImages.get(image);
            if (reference != null && reference.get() == image && current != null
                    && current.replaceBackground == replaceBackground && current.key.equals(key)) return;
            clearDetail(owner);
            if (key.isEmpty()) return;
            DetailBinding binding = new DetailBinding(key, replaceBackground);
            detailsByOwner.put(owner, new WeakReference<>(image));
            detailImages.put(image, binding);
            showDetail(image, binding);
        }

        private void clearDetail(View owner) {
            WeakReference<ImageView> reference = detailsByOwner.remove(owner);
            ImageView image = reference == null ? null : reference.get();
            if (image == null) return;
            DetailBinding previous = detailImages.remove(image);
            if (previous != null) finishDetail(image, previous, null);
        }

        private void interceptDetailDrawable(XC_MethodHook.MethodHookParam call) {
            if (paintingDetail || Looper.myLooper() != Looper.getMainLooper()) return;
            DetailBinding binding = detailImages.get((ImageView) call.thisObject);
            if (binding != null && binding.applied != null) {
                binding.original = (Drawable) call.args[0];
                call.args[0] = binding.applied;
            }
        }

        private void showDetail(ImageView view, DetailBinding binding) {
            if (!configurationReady) {
                holdDetail(view, binding);
                return;
            }
            String selected = imageFor(bluetoothRoutes.optString(binding.key), DETAIL);
            if (selected.equals(binding.requested)) {
                if (selected.isEmpty()) revealDetail(view, binding);
                return;
            }
            binding.requested = selected;
            if (selected.isEmpty()) {
                finishDetail(view, binding, null);
                return;
            }
            Bitmap cached = bitmaps.get(selected);
            if (cached != null) {
                finishDetail(view, binding, cached);
                return;
            }
            if (binding.applied == null) holdDetail(view, binding);
            loadDetailBitmap(selected);
        }

        private void loadDetailBitmap(String selected) {
            if (!loadingDetailImages.add(selected)) return;
            Uri source = imageUri(selected);
            work.execute(() -> {
                Bitmap bitmap = null;
                try (InputStream input = context.getContentResolver().openInputStream(source)) {
                    if (input != null) bitmap = BitmapFactory.decodeStream(input);
                    if (bitmap != null) bitmaps.put(selected, bitmap);
                } catch (Exception e) {
                    report("load detail image", e);
                }
                Bitmap result = bitmap;
                main.post(() -> {
                    loadingDetailImages.remove(selected);
                    for (ImageView image : new ArrayList<>(detailImages.keySet())) {
                        DetailBinding binding = detailImages.get(image);
                        if (binding == null || !selected.equals(binding.requested)) continue;
                        if (result == null) binding.requested = "";
                        finishDetail(image, binding, result);
                    }
                });
            });
        }

        private void holdDetail(ImageView view, DetailBinding binding) {
            if (binding.reveal != null || binding.waitExpired) return;
            binding.alpha = view.getAlpha();
            view.setAlpha(0f);
            WeakReference<ImageView> target = new WeakReference<>(view);
            binding.reveal = () -> {
                ImageView image = target.get();
                if (image != null && detailImages.get(image) == binding) {
                    binding.waitExpired = true;
                    revealDetail(image, binding);
                }
            };
            main.postDelayed(binding.reveal, MAX_DETAIL_WAIT_MS);
        }

        private void revealDetail(ImageView view, DetailBinding binding) {
            if (binding.reveal == null) return;
            main.removeCallbacks(binding.reveal);
            binding.reveal = null;
            if (view.getAlpha() == 0f) view.setAlpha(binding.alpha);
        }

        private void finishDetail(ImageView view, DetailBinding binding, Bitmap bitmap) {
            try {
                restoreDetail(view, binding);
                if (bitmap != null) applyDetail(view, binding, bitmap);
            } finally {
                revealDetail(view, binding);
            }
        }

        private void applyDetail(ImageView view, DetailBinding binding, Bitmap bitmap) {
            binding.original = view.getDrawable();
            binding.background = view.getBackground();
            binding.scale = view.getScaleType();
            binding.applied = new BitmapDrawable(view.getResources(), bitmap);
            paintingDetail = true;
            try {
                if (binding.replaceBackground) view.setBackground(null);
                view.setScaleType(ImageView.ScaleType.FIT_CENTER);
                view.setImageDrawable(binding.applied);
            } finally {
                paintingDetail = false;
            }
        }

        private void restoreDetail(ImageView view, DetailBinding binding) {
            if (binding.applied == null) return;
            paintingDetail = true;
            try {
                if (view.getDrawable() == binding.applied) view.setImageDrawable(binding.original);
                if (binding.replaceBackground && view.getBackground() == null) view.setBackground(binding.background);
                if (view.getScaleType() == ImageView.ScaleType.FIT_CENTER) view.setScaleType(binding.scale);
                binding.applied = null;
            } finally {
                paintingDetail = false;
            }
        }

        private void refreshImages() {
            if (paintCard != null) {
                for (Object helper : new ArrayList<>(cardImages.keySet())) {
                    CardBinding card = cardImages.get(helper);
                    if (card == null || card.stockArguments == null || card.selected.equals(cardImageUri(card.key))) continue;
                    try {
                        paintCard.invoke(helper, card.stockArguments);
                    } catch (Exception e) {
                        report("refresh card image", e);
                    }
                }
            }
            refreshDetailImages();
        }

        private void refreshDetailImages() {
            for (ImageView view : new ArrayList<>(detailImages.keySet())) {
                DetailBinding detail = detailImages.get(view);
                if (detail != null) showDetail(view, detail);
            }
        }

        private String imageFor(String key, String slot) {
            JSONObject row = assignments.optJSONObject(key);
            String id = row == null ? "" : row.optString(slot);
            return ImageStore.isImageId(id) && (bridgeAvailable || cachedImages.contains(id)) ? id : "";
        }

        private String cardImageUri(String card) {
            String id = imageFor(card, CARD);
            return id.isEmpty() ? "" : imageUri(id).toString();
        }

        private Uri imageUri(String id) {
            return cachedImages.contains(id) ? Uri.fromFile(hostArtwork.image(id)) : bridgeImageUri(id);
        }

        private static Uri bridgeImageUri(String id) {
            return ImageStore.BRIDGE.buildUpon().appendPath("image").appendPath(id).build();
        }

        private ImageView namedImage(View root, String name) {
            int id = root.getResources().getIdentifier(name, "id", DeviceKeys.HOST);
            View view = id == 0 ? null : root.findViewById(id);
            return view instanceof ImageView ? (ImageView) view : null;
        }

        private Class<?> type(String name) throws ClassNotFoundException { return Class.forName(name, false, loader); }

        private void hook(String label, String owner, String name, HookAction before, HookAction after, Object... types) {
            try {
                Class<?>[] classes = new Class<?>[types.length];
                for (int i = 0; i < types.length; i++) classes[i] = types[i] instanceof String ? type((String) types[i]) : (Class<?>) types[i];
                XposedBridge.hookMethod(XposedHelpers.findMethodExact(type(owner), name, classes), callback(label, before, after));
            } catch (Exception | LinkageError e) {
                report(label + " setup", e);
            }
        }

        private XC_MethodHook callback(String label, HookAction before, HookAction after) {
            return new XC_MethodHook() {
                @Override protected void beforeHookedMethod(MethodHookParam call) {
                    runHook(label, before, call);
                }
                @Override protected void afterHookedMethod(MethodHookParam call) {
                    if (!call.hasThrowable()) runHook(label, after, call);
                }
            };
        }

        private void runHook(String label, HookAction action, XC_MethodHook.MethodHookParam call) {
            if (action == null) return;
            try {
                action.run(call);
            } catch (Throwable e) {
                if (e instanceof VirtualMachineError) throw (VirtualMachineError) e;
                report(label, e);
            }
        }

        private void report(String label, Throwable e) {
            if (reportedErrors.add(label)) XposedBridge.log("OPlusCanvas: " + label + ": " + e.getClass().getSimpleName());
        }

        private static Object invoke(Object value, String method) { return XposedHelpers.callMethod(value, method); }
        private static String value(Object object, String getter) { return enumOrString(invoke(object, getter)); }
        private static String enumOrString(Object object) {
            if (object instanceof Enum<?>) return ((Enum<?>) object).name();
            return object instanceof String ? (String) object : "";
        }

        private record Metadata(String bluetooth, String transport) {}

        private record ArtworkConfiguration(String encoded, JSONObject assignments, JSONObject bluetoothRoutes, Set<String> images) {
            static ArtworkConfiguration parse(String data) throws Exception {
                JSONObject result = new JSONObject(data);
                JSONObject cards = result.getJSONObject("cards");
                Set<String> images = new HashSet<>();
                for (java.util.Iterator<String> keys = cards.keys(); keys.hasNext();) {
                    JSONObject row = cards.getJSONObject(keys.next());
                    String card = row.optString(CARD);
                    String detail = row.optString(DETAIL);
                    if (ImageStore.isImageId(card)) images.add(card);
                    if (ImageStore.isImageId(detail)) images.add(detail);
                }
                return new ArtworkConfiguration(data, cards, result.getJSONObject("bluetoothRoutes"), images);
            }
        }

        private static final class CardBinding {
            final String key;
            Object[] stockArguments;
            String selected = "";
            CardBinding(String key) { this.key = key; }
        }

        private static final class DetailBinding {
            final String key;
            final boolean replaceBackground;
            String requested = "";
            Drawable applied;
            Drawable original;
            Drawable background;
            ImageView.ScaleType scale;
            Runnable reveal;
            float alpha;
            boolean waitExpired;
            DetailBinding(String key, boolean replaceBackground) {
                this.key = key;
                this.replaceBackground = replaceBackground;
            }
        }
    }
}
