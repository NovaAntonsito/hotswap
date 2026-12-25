package dev.novaantonsito.hotswap.core;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Private copies of jars. Mods are always loaded from here, because Windows locks a jar while it is
 * in use and the player must stay free to replace or delete the one in the mods folder.
 */
public final class JarCopies {
    private final Path folder;
    private int next;

    /** Also deletes what earlier sessions left behind, except what another running game still uses. */
    public JarCopies(Path folder) throws IOException {
        this.folder = Files.createDirectories(folder).resolve(Long.toString(ProcessHandle.current().pid()));
        try (DirectoryStream<Path> sessions = Files.newDirectoryStream(folder)) {
            for (Path session : sessions) if (!inUse(session)) deleteSession(session);
        }
        Files.createDirectories(this.folder);
    }

    private static boolean inUse(Path session) {
        try {
            long pid = Long.parseLong(session.getFileName().toString());
            return pid != ProcessHandle.current().pid() && ProcessHandle.of(pid).isPresent();
        } catch (NumberFormatException e) {
            return true; // not ours
        }
    }

    private static void deleteSession(Path session) {
        try (DirectoryStream<Path> jars = Files.newDirectoryStream(session, "*.jar")) {
            for (Path jar : jars) Files.deleteIfExists(jar);
            Files.deleteIfExists(session);
        } catch (IOException e) {
            // Still locked. The next session tries again.
        }
    }

    public synchronized Path copy(Path jar) throws IOException {
        String before = hash(jar);
        Path copy = Files.copy(jar, folder.resolve(next++ + "-" + jar.getFileName()));
        if (!hash(copy).equals(before) || !hash(jar).equals(before)) {
            Files.deleteIfExists(copy);
            throw new IOException(jar.getFileName() + " changed while it was being copied");
        }
        return copy;
    }

    public boolean owns(Path jar) { return jar.startsWith(folder); }

    /** Best effort: what cannot be deleted now is deleted by the next session. */
    public void delete(Path copy) {
        if (!owns(copy)) return;
        try {
            Files.deleteIfExists(copy);
        } catch (IOException e) {
            // See above.
        }
    }

    public static String hash(Path jar) throws IOException {
        try (var in = Files.newInputStream(jar)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
