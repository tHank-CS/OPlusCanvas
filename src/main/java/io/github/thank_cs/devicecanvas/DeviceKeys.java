package io.github.thank_cs.devicecanvas;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class DeviceKeys {
    static final String HOST = "com.heytap.mydevices";
    static final String CARD = "card";
    static final String DETAIL = "detail";
    private static final Pattern MAC = Pattern.compile("(?:[0-9A-F]{2}:){5}[0-9A-F]{2}");
    private static final Pattern CARD_KEY = Pattern.compile("c[0-9a-f]{64}");
    private static final Pattern BLUETOOTH_KEY = Pattern.compile("b[0-9a-f]{64}");

    private DeviceKeys() {}

    static boolean hostProcess(String packageName, String processName) {
        return HOST.equals(packageName) && (HOST.equals(processName) || (HOST + ":cards").equals(processName));
    }

    static boolean supportsHostVersion(long versionCode) {
        // Card hooks use obfuscated names. Only accept builds with verified bindings.
        return versionCode == 1725020 || versionCode == 1725030;
    }

    static String card(String hostId) {
        return hostId == null || hostId.trim().isEmpty() ? "" : "c" + digest(hostId);
    }

    static String bluetooth(String address) {
        if (address == null) return "";
        String normalized = address.trim().replace('-', ':').toUpperCase(Locale.ROOT);
        if (!MAC.matcher(normalized).matches() || "00:00:00:00:00:00".equals(normalized)
                || "02:00:00:00:00:00".equals(normalized)) return "";
        return "b" + digest(normalized);
    }

    static boolean isCard(String key) {
        return key != null && CARD_KEY.matcher(key).matches();
    }

    static boolean isBluetooth(String key) {
        return key != null && BLUETOOTH_KEY.matcher(key).matches();
    }

    static boolean isSlot(String slot) {
        return CARD.equals(slot) || DETAIL.equals(slot);
    }

    static Map<String, String> detailRoutes(Map<String, String> cardAddresses) {
        Map<String, String> routes = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (Map.Entry<String, String> entry : cardAddresses.entrySet()) {
            String bluetooth = entry.getValue();
            if (!isCard(entry.getKey()) || !isBluetooth(bluetooth) || ambiguous.contains(bluetooth)) continue;
            if (routes.putIfAbsent(bluetooth, entry.getKey()) != null) {
                routes.remove(bluetooth);
                ambiguous.add(bluetooth);
            }
        }
        return routes;
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b & 255) >>> 4, 16));
                hex.append(Character.forDigit(b & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
