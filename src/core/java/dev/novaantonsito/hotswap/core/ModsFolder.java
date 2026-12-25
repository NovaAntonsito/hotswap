package dev.novaantonsito.hotswap.core;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Notices jars that appear or change in the mods folder. */
public final class ModsFolder {
    private record Stamp(long size, long modified) {}

    private final Path folder;
    private final Map<Path, Stamp> settled = new HashMap<>();
    private final Map<Path, Stamp> moving = new HashMap<>();
    private final Map<Path, String> hashes = new HashMap<>();

    /** Whatever is there now is taken as known. */
    public ModsFolder(Path folder) throws IOException {
        this.folder = folder;
        for (var entry : scan().entrySet()) {
            settled.put(entry.getKey(), entry.getValue());
            hashes.put(entry.getKey(), JarCopies.hash(entry.getKey()));
        }
    }

    /**
     * New or modified jars since the last call. A jar is reported once its size and date stay the
     * same between two calls, so one that is still downloading is left alone.
     */
    public synchronized List<Path> poll() throws IOException {
        Map<Path, Stamp> now = scan();
        settled.keySet().retainAll(now.keySet());
        moving.keySet().retainAll(now.keySet());
        hashes.keySet().retainAll(now.keySet());
        List<Path> changed = new ArrayList<>();
        for (var entry : now.entrySet()) {
            Path jar = entry.getKey();
            Stamp stamp = entry.getValue();
            if (stamp.equals(settled.get(jar))) {
                moving.remove(jar);
            } else if (stamp.equals(moving.get(jar))) {
                String hash;
                try {
                    hash = JarCopies.hash(jar);
                } catch (IOException e) {
                    continue; // still held by whoever is writing it
                }
                moving.remove(jar);
                settled.put(jar, stamp);
                if (!hash.equals(hashes.put(jar, hash))) changed.add(jar);
            } else {
                moving.put(jar, stamp);
            }
        }
        return changed;
    }

    /** Takes this jar as known, because whoever put it there already asked. */
    public synchronized void accept(Path jar) throws IOException {
        hashes.put(jar, JarCopies.hash(jar));
        settled.put(jar, new Stamp(Files.size(jar), Files.getLastModifiedTime(jar).toMillis()));
        moving.remove(jar);
    }

    private Map<Path, Stamp> scan() throws IOException {
        Map<Path, Stamp> jars = new HashMap<>();
        if (!Files.isDirectory(folder)) return jars;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, "*.jar")) {
            for (Path file : files) {
                try {
                    if (Files.isRegularFile(file)) jars.put(file, new Stamp(Files.size(file), Files.getLastModifiedTime(file).toMillis()));
                } catch (IOException e) {
                    // Deleted between listing and reading.
                }
            }
        }
        return jars;
    }
}
