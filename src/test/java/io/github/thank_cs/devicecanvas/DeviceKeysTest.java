package io.github.thank_cs.devicecanvas;

import java.util.Map;

final class DeviceKeysTest {
    private static int assertions;

    public static void main(String[] args) {
        String host = "com.heytap.mydevices";
        check(DeviceKeys.hostProcess(host, host), "main process");
        check(DeviceKeys.hostProcess(host, host + ":cards"), "cards process");
        check(!DeviceKeys.hostProcess(host, host + ":feedback"), "feedback process excluded");
        check(!DeviceKeys.hostProcess("com.android.bluetooth", host), "Bluetooth stack excluded");
        check(!DeviceKeys.hostProcess("com.android.systemui", "com.android.systemui"), "SystemUI excluded");
        check(DeviceKeys.supportsHostVersion(1725020), "Device Space 17.25.20 remains supported");
        check(DeviceKeys.supportsHostVersion(1725030), "Device Space 17.25.30 supported after OTA");
        check(!DeviceKeys.supportsHostVersion(1725010), "unverified older build excluded");
        check(!DeviceKeys.supportsHostVersion(1725025), "unverified intermediate build excluded");
        check(!DeviceKeys.supportsHostVersion(1725031), "unverified newer build excluded");
        check(!DeviceKeys.supportsHostVersion((1L << 32) | 1725030L), "major version must also match");

        String first = DeviceKeys.bluetooth("12:34:56:78:9A:B1");
        String second = DeviceKeys.bluetooth("12:34:56:78:9A:B2");
        check(DeviceKeys.isBluetooth(first) && DeviceKeys.isBluetooth(second) && !first.equals(second), "same model devices have different Bluetooth keys");
        check(first.equals(DeviceKeys.bluetooth(" 12-34-56-78-9a-b1 ")), "address normalization");
        check(DeviceKeys.bluetooth("02:00:00:00:00:00").isEmpty(), "redacted address rejected");
        check(DeviceKeys.bluetooth("00:00:00:00:00:00").isEmpty(), "zero address rejected");
        check(DeviceKeys.bluetooth(null).isEmpty() && DeviceKeys.bluetooth("unknown").isEmpty(), "missing and unusable address rejected");
        check(!DeviceKeys.card("id-1").equals(DeviceKeys.card("id-2")), "same name cards keep separate identities");
        check(DeviceKeys.card("  ").isEmpty() && DeviceKeys.card(null).isEmpty(), "blank card identifiers rejected");
        check(!DeviceKeys.isCard(first) && !DeviceKeys.isBluetooth(DeviceKeys.card("id-1")), "key namespaces isolated");
        check(DeviceKeys.isSlot("card") && DeviceKeys.isSlot("detail") && !DeviceKeys.isSlot("icon"), "artwork slots isolated");

        String firstCard = DeviceKeys.card("id-1");
        String secondCard = DeviceKeys.card("id-2");
        String thirdCard = DeviceKeys.card("id-3");
        Map<String, String> assignments = Map.of(firstCard, "coast.png", secondCard, "hill.png");
        Map<String, String> routes = DeviceKeys.detailRoutes(Map.of(firstCard, first, secondCard, second, thirdCard, ""));
        check("coast.png".equals(assignments.get(routes.get(first))), "first same-model detail uses its own assignment");
        check("hill.png".equals(assignments.get(routes.get(second))), "second same-model detail uses its own assignment");
        check(routes.size() == 2 && !routes.containsValue(thirdCard), "no detail route without verified identity");
        routes = DeviceKeys.detailRoutes(Map.of(firstCard, first, secondCard, second, thirdCard, first));
        check(!routes.containsKey(first), "conflicting detail route keeps original artwork");
        check(secondCard.equals(routes.get(second)), "unambiguous detail route still works");
        check(DeviceKeys.detailRoutes(Map.of("invalid-card", first)).isEmpty(), "invalid card key never accepted");
        System.out.println("DeviceKeysTest passed (" + assertions + " assertions)");
    }

    private static void check(boolean result, String label) {
        if (!result) throw new AssertionError(label);
        assertions++;
    }
}
