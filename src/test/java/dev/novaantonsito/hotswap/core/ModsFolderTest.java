package dev.novaantonsito.hotswap.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModsFolderTest {
    @TempDir Path dir;
    private long clock = 1_700_000_000_000L;

    private Path put(String name, String content) throws IOException {
        Path file = Files.writeString(dir.resolve(name), content);
        Files.setLastModifiedTime(file, FileTime.fromMillis(clock += 5000));
        return file;
    }

    @Test
    void reportsNewAndChangedJarsOnce() throws IOException {
        Path old = put("old.jar", "1");
        ModsFolder folder = new ModsFolder(dir);
        assertEquals(List.of(), folder.poll());

        Path added = put("new.jar", "1");
        put("notes.txt", "1");
        assertEquals(List.of(), folder.poll(), "seen once, may still be downloading");
        assertEquals(List.of(added), folder.poll());
        assertEquals(List.of(), folder.poll());

        put("old.jar", "2");
        folder.poll();
        assertEquals(List.of(old), folder.poll());
    }

    @Test
    void waitsWhileAJarKeepsGrowing() throws IOException {
        ModsFolder folder = new ModsFolder(dir);
        for (int i = 1; i < 5; i++) {
            put("big.jar", "x".repeat(i));
            assertEquals(List.of(), folder.poll());
        }
        assertEquals(1, folder.poll().size());
    }

    @Test
    void sameContentWithAnotherDateIsNotAChange() throws IOException {
        put("a.jar", "1");
        ModsFolder folder = new ModsFolder(dir);
        put("a.jar", "1");
        folder.poll();
        assertEquals(List.of(), folder.poll());
    }

    @Test
    void deletedAndPutBackIsReported() throws IOException {
        Path jar = put("a.jar", "1");
        ModsFolder folder = new ModsFolder(dir);
        Files.delete(jar);
        assertEquals(List.of(), folder.poll());
        put("a.jar", "1");
        folder.poll();
        assertEquals(List.of(jar), folder.poll());
    }

    @Test
    void copiesAreSeparateAndOldSessionsAreCleaned() throws IOException {
        Path jar = put("a.jar", "1");
        Path temp = dir.resolve("temp");
        Files.createDirectories(temp.resolve("999999999"));
        Files.writeString(temp.resolve("999999999/0-x.jar"), "left behind");
        Files.createDirectories(temp.resolve("photos"));
        JarCopies copies = new JarCopies(temp);
        assertFalse(Files.exists(temp.resolve("999999999")));
        assertTrue(Files.exists(temp.resolve("photos")), "not ours");

        Path copy = copies.copy(jar);
        Files.delete(jar);
        assertEquals("1", Files.readString(copy));
        copies.delete(dir.resolve("temp/photos"));
        assertTrue(Files.exists(temp.resolve("photos")));
        copies.delete(copy);
        assertFalse(Files.exists(copy));
    }
}
