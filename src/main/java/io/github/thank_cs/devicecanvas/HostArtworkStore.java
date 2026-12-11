package io.github.thank_cs.devicecanvas;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

final class HostArtworkStore {
    private static final Pattern IMAGE_ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
    private static final int MAX_CONFIG_BYTES = 512 * 1024;
    private final File directory;
    private final File configuration;

    interface ImageSource {
        InputStream open(String image) throws IOException;
    }

    HostArtworkStore(File directory) {
        this.directory = directory;
        configuration = new File(directory, "config.json");
    }

    static boolean isImageId(String id) {
        return id != null && IMAGE_ID.matcher(id).matches();
    }

    File image(String id) {
        if (!isImageId(id)) throw new IllegalArgumentException("Bad image identifier");
        return new File(directory, id + ".png");
    }

    String readConfiguration() throws IOException {
        if (!configuration.isFile()) return null;
        if (configuration.length() > MAX_CONFIG_BYTES) throw new IOException("Artwork configuration is too large");
        return new String(Files.readAllBytes(configuration.toPath()), StandardCharsets.UTF_8);
    }

    Set<String> available(Set<String> images) {
        Set<String> found = new HashSet<>();
        for (String id : images) {
            File file = image(id);
            if (file.isFile() && file.length() > 0) found.add(id);
        }
        return found;
    }

    void sync(String encoded, Set<String> images, ImageSource source) throws IOException {
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_CONFIG_BYTES) {
            throw new IOException("Artwork configuration is too large");
        }
        Set<String> existing = available(images);
        if (existing.equals(images) && encoded.equals(readConfiguration())) return;
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create artwork cache");

        for (String id : images) {
            if (existing.contains(id)) continue;
            try (InputStream input = source.open(id)) {
                if (input == null) throw new IOException("Assigned artwork is unavailable");
                storeImage(image(id), input);
            }
        }

        File pending = new File(directory, "config.pending");
        try {
            try (FileOutputStream output = new FileOutputStream(pending)) {
                output.write(encoded.getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
            replace(pending, configuration);
        } finally {
            Files.deleteIfExists(pending.toPath());
        }

        File[] cached = directory.listFiles((dir, name) -> name.endsWith(".png")
                && isImageId(name.substring(0, name.length() - 4)));
        if (cached == null) return;
        for (File file : cached) {
            String id = file.getName().substring(0, file.getName().length() - 4);
            if (!images.contains(id)) Files.deleteIfExists(file.toPath());
        }
    }

    private void storeImage(File target, InputStream input) throws IOException {
        File pending = new File(directory, "image.pending");
        try {
            try (FileOutputStream output = new FileOutputStream(pending)) {
                byte[] buffer = new byte[16 * 1024];
                int total = 0;
                for (int count; (count = input.read(buffer)) != -1;) {
                    total += count;
                    if (total > MAX_IMAGE_BYTES) throw new IOException("Assigned artwork is too large");
                    output.write(buffer, 0, count);
                }
                if (total == 0) throw new IOException("Assigned artwork is empty");
                output.getFD().sync();
            }
            replace(pending, target);
        } finally {
            Files.deleteIfExists(pending.toPath());
        }
    }

    private static void replace(File source, File target) throws IOException {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
