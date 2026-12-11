package io.github.thank_cs.devicecanvas;

import static io.github.thank_cs.devicecanvas.DeviceKeys.CARD;
import static io.github.thank_cs.devicecanvas.DeviceKeys.DETAIL;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class ImageStore {
    static final Uri BRIDGE = Uri.parse("content://io.github.thank_cs.devicecanvas.bridge");
    static final int MAX_DEVICES = 256;
    private static final int MAX_IMAGES = 150;
    private static final int MAX_SIDE = 1024;
    private static ImageStore instance;

    record Device(String card, String bluetooth, String name, String type, String transport,
                  String state, String model) {
        static Device read(JSONObject row) {
            return new Device(row.optString("card"), row.optString("bluetooth"), row.optString("name"),
                    row.optString("type"), row.optString("transport"), row.optString("state"), row.optString("model"));
        }

        JSONObject encode() throws JSONException {
            return new JSONObject().put("card", card).put("bluetooth", bluetooth).put("name", name)
                    .put("type", type).put("transport", transport).put("state", state).put("model", model);
        }

        Device sanitized() {
            return new Device(card, DeviceKeys.isBluetooth(bluetooth) ? bluetooth : "", label(name, 100),
                    label(type, 48), label(transport, 48), label(state, 40), label(model, 64));
        }
    }

    record PoolImage(String id, String name) {}

    static final class PoolFullException extends IOException {
        PoolFullException() { super("图片池已满，最多可存 150 张图片"); }
    }

    static synchronized ImageStore get(Context context) {
        if (instance == null) instance = new ImageStore(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final SharedPreferences prefs;
    private final File directory;

    private ImageStore(Context context) {
        this.context = context;
        prefs = context.getSharedPreferences("art", Context.MODE_PRIVATE);
        directory = new File(context.getFilesDir(), "images");
    }

    synchronized boolean saveSnapshot(String encoded) throws JSONException, IOException {
        if (encoded == null || encoded.length() > 240_000) throw new IllegalArgumentException("Bad device snapshot");
        JSONArray incoming = new JSONArray(encoded);
        if (incoming.length() > MAX_DEVICES) throw new IllegalArgumentException("Too many devices");
        JSONArray clean = new JSONArray();
        Map<String, Device> previous = new HashMap<>();
        for (Device device : devices()) previous.put(device.card(), device);
        Set<String> unique = new HashSet<>();
        for (int i = 0; i < incoming.length(); i++) {
            Device device = Device.read(incoming.getJSONObject(i)).sanitized();
            if (!DeviceKeys.isCard(device.card()) || !unique.add(device.card())) continue;
            Device old = previous.get(device.card());
            if (old != null && device.transport().isEmpty()) {
                device = new Device(device.card(), old.bluetooth(), device.name(), device.type(), old.transport(),
                        device.state(), device.model());
            }
            clean.put(device.encode());
        }
        String snapshot = clean.toString();
        String old = prefs.getString("devices", null);
        long now = System.currentTimeMillis();
        if (snapshot.equals(old) && Math.abs(now - snapshotTime()) < 30_000) return false;
        write(prefs.edit().putString("devices", snapshot).putLong("seen", now));
        changed("snapshot");
        return !snapshot.equals(old);
    }

    long snapshotTime() {
        return prefs.getLong("seen", 0);
    }

    synchronized List<Device> devices() throws JSONException {
        List<Device> devices = new ArrayList<>();
        JSONArray snapshot = new JSONArray(prefs.getString("devices", "[]"));
        for (int i = 0; i < snapshot.length(); i++) devices.add(Device.read(snapshot.getJSONObject(i)));
        return devices;
    }

    synchronized List<PoolImage> pool() throws JSONException {
        List<PoolImage> result = new ArrayList<>();
        JSONArray items = new JSONArray(prefs.getString("pool", "[]"));
        for (int i = 0; i < items.length(); i++) {
            JSONObject entry = items.getJSONObject(i);
            String id = entry.getString("id");
            if (isImageId(id) && imageFile(id).isFile()) result.add(new PoolImage(id, entry.getString("name")));
        }
        return result;
    }

    synchronized String imageFor(String card, String slot) throws JSONException {
        JSONObject row = assignments().optJSONObject(card);
        return row == null ? "" : row.optString(slot);
    }

    synchronized void assign(String card, String slot, String image) throws JSONException, IOException {
        if (!DeviceKeys.isCard(card) || !DeviceKeys.isSlot(slot)) throw new IllegalArgumentException("Bad assignment");
        if (!image.isEmpty() && (!isImageId(image) || !imageFile(image).isFile())) {
            throw new IOException("所选图片已不可用");
        }
        JSONObject assignments = assignments();
        JSONObject slots = assignments.optJSONObject(card);
        if (slots == null) slots = new JSONObject();
        if (image.isEmpty()) slots.remove(slot);
        else slots.put(slot, image);
        if (slots.length() == 0) assignments.remove(card);
        else assignments.put(card, slots);
        write(prefs.edit().putString("assignments", assignments.toString()));
        changed("config");
    }

    synchronized String configuration() throws JSONException {
        JSONObject cards = assignments();
        Map<String, String> cardAddresses = new HashMap<>();
        for (Device device : devices()) cardAddresses.put(device.card(), device.bluetooth());
        JSONObject routes = new JSONObject(DeviceKeys.detailRoutes(cardAddresses));
        return new JSONObject().put("cards", cards).put("bluetoothRoutes", routes).toString();
    }

    synchronized boolean isAssigned(String image) throws JSONException {
        JSONObject assignments = assignments();
        for (Iterator<String> keys = assignments.keys(); keys.hasNext();) {
            JSONObject row = assignments.getJSONObject(keys.next());
            if (image.equals(row.optString(CARD)) || image.equals(row.optString(DETAIL))) return true;
        }
        return false;
    }

    PoolImage importImage(Uri source) throws IOException, JSONException {
        synchronized (this) { poolForImport(); }
        ContentResolver resolver = context.getContentResolver();
        Bitmap image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, source), (decoder, info, unused) -> {
            int width = info.getSize().getWidth();
            int height = info.getSize().getHeight();
            if (width <= 0 || height <= 0 || (long) width * height > 80_000_000L) {
                throw new IllegalArgumentException("图片尺寸超出可导入范围");
            }
            float ratio = Math.max(width, height) / (float) MAX_SIDE;
            if (ratio > 1) decoder.setTargetSize(Math.max(1, Math.round(width / ratio)), Math.max(1, Math.round(height / ratio)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
        try {
            return persistImage(image, sourceName(resolver, source));
        } finally {
            image.recycle();
        }
    }

    private JSONArray poolForImport() throws JSONException, PoolFullException {
        JSONArray pool = new JSONArray(prefs.getString("pool", "[]"));
        if (pool.length() >= MAX_IMAGES) throw new PoolFullException();
        return pool;
    }

    private PoolImage persistImage(Bitmap image, String name) throws IOException, JSONException {
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) throw new IOException("无法创建图片池");
        String id = UUID.randomUUID().toString();
        File picture = imageFile(id);
        File temporary = File.createTempFile("import-", ".png.part", directory);
        boolean committed = false;
        try {
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("无法保存图片");
                output.getFD().sync();
            }
            synchronized (this) {
                JSONArray pool = poolForImport();
                if (!temporary.renameTo(picture)) throw new IOException("无法写入图片池");
                pool.put(new JSONObject().put("id", id).put("name", name));
                write(prefs.edit().putString("pool", pool.toString()));
                committed = true;
            }
            changed("pool");
            return new PoolImage(id, name);
        } finally {
            if (!committed) picture.delete();
            if (temporary.exists()) temporary.delete();
        }
    }

    synchronized void delete(PoolImage image) throws IOException, JSONException {
        if (isAssigned(image.id())) throw new IOException("图片仍在使用，请先恢复对应卡片或详情的默认图");
        JSONArray pool = new JSONArray(prefs.getString("pool", "[]"));
        for (int i = 0; i < pool.length(); i++) {
            if (image.id().equals(pool.getJSONObject(i).getString("id"))) {
                File file = imageFile(image.id());
                if (file.exists() && !file.delete()) throw new IOException("无法删除图片文件");
                pool.remove(i);
                write(prefs.edit().putString("pool", pool.toString()));
                changed("pool");
                return;
            }
        }
    }

    File imageFile(String id) {
        if (!isImageId(id)) throw new IllegalArgumentException("Bad image identifier");
        return new File(directory, id + ".png");
    }

    static boolean isImageId(String id) {
        return HostArtworkStore.isImageId(id);
    }

    private JSONObject assignments() throws JSONException {
        return new JSONObject(prefs.getString("assignments", "{}"));
    }

    private static String sourceName(ContentResolver resolver, Uri source) {
        try (Cursor cursor = resolver.query(source, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                String name = label(cursor.getString(0), 80);
                if (!name.isEmpty()) return name;
            }
        } catch (RuntimeException ignored) {
            // The document provider may expose a stream without display metadata.
        }
        return "导入图片";
    }

    private static String label(String text, int max) {
        String result = text.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        return result.substring(0, Math.min(result.length(), max));
    }

    private static void write(SharedPreferences.Editor editor) throws IOException {
        if (!editor.commit()) throw new IOException("无法保存模块数据");
    }

    private void changed(String kind) {
        context.getContentResolver().notifyChange(BRIDGE.buildUpon().appendPath(kind).build(), null);
    }
}
