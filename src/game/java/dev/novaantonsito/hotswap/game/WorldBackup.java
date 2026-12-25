package dev.novaantonsito.hotswap.game;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.stream.Stream;
import java.util.zip.ZipFile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.storage.LevelStorageException;
import net.minecraft.world.level.storage.LevelStorageSource;

/** Saves the open world and copies it to the backups folder, like the button in the world list. */
public final class WorldBackup {
    private WorldBackup() {}

    /** @return the backup, already opened once to be sure it can be read */
    public static Path make(LevelStorageSource.LevelStorageAccess world) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer server = mc.getSingleplayerServer();
        if (server == null) throw new IllegalStateException("No world is open");
        Path folder = mc.getLevelSource().getBackupPath();
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    if (!server.saveEverything(true, true, true)) throw new IOException("The world could not be saved");
                    long since = System.currentTimeMillis() - 2000; // some disks round the date down
                    world.makeWorldBackup();
                    return newest(folder, since);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }, server).get();
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        }
    }

    /** The folder of the world played last, or null when there is none. Looks at the disk, so not for every frame. */
    public static String last() {
        LevelStorageSource worlds = Minecraft.getInstance().getLevelSource();
        try {
            return worlds.findLevelCandidates().levels().stream().filter(world -> Files.isRegularFile(world.dataFile()))
                    .max(Comparator.comparingLong(world -> world.dataFile().toFile().lastModified())).map(LevelStorageSource.LevelDirectory::directoryName).orElse(null);
        } catch (LevelStorageException e) {
            return null;
        }
    }

    /** The same copy, of the world played last, when none is open. */
    static Path makeOfLast() throws Exception {
        String world = last();
        if (world == null) throw new IllegalStateException("There are no worlds");
        LevelStorageSource worlds = Minecraft.getInstance().getLevelSource();
        long since = System.currentTimeMillis() - 2000;
        try (var access = worlds.createAccess(world)) {
            access.makeWorldBackup();
        }
        return newest(worlds.getBackupPath(), since);
    }

    private static Path newest(Path folder, long since) throws IOException {
        Path newest;
        try (Stream<Path> files = Files.list(folder)) {
            newest = files.filter(f -> f.toString().endsWith(".zip") && f.toFile().lastModified() >= since)
                    .max(Comparator.comparingLong(f -> f.toFile().lastModified()))
                    .orElseThrow(() -> new IOException("The backup is not in " + folder));
        }
        try (ZipFile zip = new ZipFile(newest.toFile())) {
            if (zip.stream().noneMatch(entry -> entry.getName().endsWith("/level.dat"))) throw new IOException("The backup has no level.dat");
        }
        return newest;
    }
}
