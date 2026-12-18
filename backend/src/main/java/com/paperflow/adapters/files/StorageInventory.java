package com.paperflow.adapters.files;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

public final class StorageInventory implements AutoCloseable {
    public record Report(Instant checkedAt, List<Location> locations) {}
    public record Location(String id, String path, String state, String filesystem, String mountPoint, String volume,
                           Long totalBytes, Long usableBytes) {}

    private final Path root;
    private final Map<String, Path> paths = new LinkedHashMap<>();
    private final ExecutorService probes;

    public StorageInventory(Path storage) {
        root = storage.toAbsolutePath().normalize();
        paths.put("root", root);
        paths.put("originals", root.resolve("originals"));
        paths.put("parsed", root.resolve(ParseDirectories.PARSED));
        paths.put("imports", root.resolve("imports"));
        paths.put("staging", root.resolve(ParseDirectories.STAGING));
        paths.put("historicalOriginal", root.resolve("original/papers/openalex"));
        paths.put("historicalParsed", root.resolve("output/papers/openalex_rs"));
        paths.put("shared", root.resolve("output/papers/openalex"));
        paths.put("temp", Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize());
        // A blocked network mount must not consume unbounded request threads or queue work indefinitely.
        probes = new ThreadPoolExecutor(0, paths.size(), 30, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
            var thread = new Thread(task, "storage-inventory");
            thread.setDaemon(true);
            return thread;
        });
    }

    public Report check() {
        Map<FileStore, String> volumes = new ConcurrentHashMap<>();
        var mounts = mountPoints();
        var checks = paths.entrySet().stream().map(entry -> {
            String id = entry.getKey();
            Path path = entry.getValue();
            Location timeout = unavailable(id, path, "TIMEOUT");
            try {
                return CompletableFuture.supplyAsync(() -> inspect(id, path, volumes, mounts), probes)
                        .completeOnTimeout(timeout, 2, TimeUnit.SECONDS);
            } catch (RejectedExecutionException busy) {
                return CompletableFuture.completedFuture(timeout);
            }
        }).toList();
        var locations = checks.stream().map(CompletableFuture::join).toList();
        return new Report(Instant.now(), locations);
    }

    private Location inspect(String id, Path path, Map<FileStore, String> volumes, List<Path> mounts) {
        try {
            Path real = path.toRealPath();
            if ((!id.equals("temp") && !real.startsWith(root.toRealPath()))
                    || !Files.isDirectory(real) || !Files.isReadable(real) || !Files.isExecutable(real)) {
                return unavailable(id, path, "UNAVAILABLE");
            }
            FileStore store = Files.getFileStore(real);
            boolean writable = !store.isReadOnly() && Files.isWritable(real);
            String volume = volumes.computeIfAbsent(store, key -> id);
            String mount = mounts.stream().filter(real::startsWith)
                    .max(java.util.Comparator.comparingInt(Path::getNameCount)).map(Path::toString).orElse(null);
            return new Location(id, path.toString(), writable ? "READ_WRITE" : "READ_ONLY",
                    store.type(), mount, volume, store.getTotalSpace(), store.getUsableSpace());
        } catch (NoSuchFileException missing) {
            return unavailable(id, path, "MISSING");
        } catch (IOException | RuntimeException inaccessible) {
            return unavailable(id, path, "UNAVAILABLE");
        }
    }

    private static List<Path> mountPoints() {
        // Field 5 is the target in this mount namespace. Never return mount sources or options.
        try (var lines = Files.lines(Path.of("/proc/self/mountinfo"))) {
            return lines.map(line -> line.split(" ", 6)).filter(fields -> fields.length == 6)
                    .map(fields -> Path.of(fields[4].replace("\\040", " ").replace("\\011", "\t")
                            .replace("\\012", "\n").replace("\\134", "\\"))).toList();
        } catch (IOException | java.io.UncheckedIOException | SecurityException | java.nio.file.InvalidPathException ignored) {
            return List.of();
        }
    }

    private Location unavailable(String id, Path path, String state) {
        return new Location(id, path.toString(), state, null, null, null, null, null);
    }

    @Override public void close() {
        probes.shutdownNow();
    }
}
