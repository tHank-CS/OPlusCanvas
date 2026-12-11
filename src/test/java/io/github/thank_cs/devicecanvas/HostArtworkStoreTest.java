package io.github.thank_cs.devicecanvas;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

final class HostArtworkStoreTest {
    private static final String CARD_IMAGE = "11111111-1111-1111-1111-111111111111";
    private static final String DETAIL_IMAGE = "22222222-2222-2222-2222-222222222222";
    private static final String NEW_IMAGE = "33333333-3333-3333-3333-333333333333";
    private static final byte[] CARD_BYTES = {1, 2, 3};
    private static final byte[] DETAIL_BYTES = {4, 5, 6};
    private static int assertions;

    public static void main(String[] args) throws Exception {
        File testDirectory = new File(args[0]);
        HostArtworkStore firstProcess = new HostArtworkStore(testDirectory);
        Set<String> assigned = Set.of(CARD_IMAGE, DETAIL_IMAGE);
        AtomicInteger providerReads = new AtomicInteger();
        HostArtworkStore.ImageSource provider = id -> {
            providerReads.incrementAndGet();
            return new ByteArrayInputStream(id.equals(CARD_IMAGE) ? CARD_BYTES : DETAIL_BYTES);
        };

        check(firstProcess.readConfiguration() == null, "a new host starts with no stale configuration");
        firstProcess.sync("initial assignments", assigned, provider);
        check(providerReads.get() == 2, "read each assigned image once");
        firstProcess.sync("initial assignments", assigned, provider);
        check(providerReads.get() == 2, "unchanged assignments avoid provider image reads");

        HostArtworkStore restarted = new HostArtworkStore(testDirectory);
        check("initial assignments".equals(restarted.readConfiguration()), "new process can read saved settings without provider");
        check(restarted.available(assigned).equals(assigned), "new process can find both artwork slots");
        check(Arrays.equals(Files.readAllBytes(restarted.image(CARD_IMAGE).toPath()), CARD_BYTES), "card bytes preserved");
        check(Arrays.equals(Files.readAllBytes(restarted.image(DETAIL_IMAGE).toPath()), DETAIL_BYTES), "detail bytes preserved");

        try {
            restarted.sync("new assignments", Set.of(NEW_IMAGE), id -> { throw new IOException("provider stopped"); });
            throw new AssertionError("provider failure must be surfaced");
        } catch (IOException expected) {
            check("initial assignments".equals(restarted.readConfiguration()), "incomplete sync retains the last complete settings");
            check(restarted.available(assigned).equals(assigned), "incomplete sync retains old images");
        }

        restarted.sync("only detail remains", Set.of(DETAIL_IMAGE), provider);
        check(providerReads.get() == 2, "assignment update can reuse a stored image");
        check(!restarted.image(CARD_IMAGE).exists() && restarted.image(DETAIL_IMAGE).isFile(), "cleanup removes only unassigned copy");
        check("only detail remains".equals(restarted.readConfiguration()), "latest configuration was published");
        check(!HostArtworkStore.isImageId("../image"), "path traversal identifiers are rejected");
        System.out.println("HostArtworkStoreTest passed (" + assertions + " assertions)");
    }

    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
        assertions++;
    }
}
