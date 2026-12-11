package io.github.thank_cs.devicecanvas;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;

import org.json.JSONException;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

public final class ImageBridge extends ContentProvider {
    @Override public boolean onCreate() {
        return true;
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        checkCaller();
        ImageStore store = ImageStore.get(getContext());
        Bundle result = new Bundle();
        try {
            switch (method) {
                case "snapshot":
                    if (store.saveSnapshot(extras == null ? null : extras.getString("data"))) {
                        result.putString("data", store.configuration());
                    }
                    break;
                case "config":
                    result.putString("data", store.configuration());
                    break;
                default:
                    throw new IllegalArgumentException("Unknown bridge method");
            }
        } catch (IOException | JSONException e) {
            throw new IllegalStateException("Device Space Artwork store is unavailable", e);
        }
        return result;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        checkCaller();
        List<String> path = uri.getPathSegments();
        if (!"r".equals(mode) || path.size() != 2 || !"image".equals(path.get(0)) || !ImageStore.isImageId(path.get(1))) {
            throw new FileNotFoundException("Unknown image");
        }
        ImageStore store = ImageStore.get(getContext());
        String id = path.get(1);
        try {
            synchronized (store) {
                if (!store.isAssigned(id)) throw new FileNotFoundException("Image is not assigned");
                return ParcelFileDescriptor.open(store.imageFile(id), ParcelFileDescriptor.MODE_READ_ONLY);
            }
        } catch (JSONException e) {
            throw new FileNotFoundException("Image assignments are unavailable");
        }
    }

    private void checkCaller() {
        int uid = Binder.getCallingUid();
        if (uid == Process.myUid()) return;
        if (!DeviceKeys.HOST.equals(getCallingPackage())) throw new SecurityException("Only Device Space may use this bridge");
    }

    @Override public String getType(Uri uri) {
        return "image/png";
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        throw new UnsupportedOperationException();
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }

    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
