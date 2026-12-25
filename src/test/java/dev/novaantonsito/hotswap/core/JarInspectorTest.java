package dev.novaantonsito.hotswap.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JarInspectorTest {
    private static final List<Reason> CLEAN = List.of();
    @TempDir Path dir;

    private List<Reason> inspect(String file, byte[] content) throws IOException {
        return new JarInspector(Jars.RULES).inspect(Jars.write(dir.resolve("a.jar"), "a 1", Map.of(file, content)));
    }

    @Test
    void plainModIsFree() throws IOException {
        assertEquals(CLEAN, inspect("mod/Main.class", Jars.calling("game/Other", "call")));
        assertEquals(CLEAN, inspect("data/a/recipe/x.json", new byte[0]));
    }

    @Test
    void jarWithoutMetadataIsNotAMod() throws IOException {
        assertEquals(List.of(Reason.of("not_a_mod")), new JarInspector(Jars.RULES).inspect(Jars.write(dir.resolve("b.jar"), null, Map.of("x", new byte[1]))));
    }

    @Test
    void startupFilesAndWorldData() throws IOException {
        assertEquals(List.of(Reason.of("nested_jars")), inspect("nested/lib.jar", new byte[0]));
        assertEquals(List.of(Reason.of("world_data")), inspect("data/other/worldgen/biome/x.json", new byte[0]));
    }

    @Test
    void findsForbiddenTypesWhereverTheyAreNamed() throws IOException {
        List<Reason> content = List.of(Reason.of("content"));
        assertEquals(content, inspect("mod/Main.class", Jars.calling("game/Block", "call")));
        assertEquals(content, inspect("mod/Main.class", Jars.classWith("mod/Main", "(Lgame/Block;)V", m -> {})), "parameter");
        assertEquals(content, inspect("mod/Main.class", Jars.classWith("mod/Main", "([[Lgame/Block;)V", m -> {})), "array");
    }

    @Test
    void findsPermanentCallsAlsoAsMethodReferences() throws IOException {
        List<Reason> permanent = List.of(Reason.of("permanent_call", "Items.register"));
        assertEquals(permanent, inspect("mod/Main.class", Jars.calling("game/Items", "register")));
        assertEquals(permanent, inspect("mod/Main.class", Jars.methodReferenceTo("game/Items", "register")));
        assertEquals(CLEAN, inspect("mod/Main.class", Jars.calling("game/Items", "find")));
    }

    @Test
    void findsPluginsOfOtherMods() throws IOException {
        assertEquals(List.of(Reason.of("plugin", "Viewer")), inspect("mod/Main.class", Jars.annotated("Lviewer/Plugin;")));
        assertEquals(CLEAN, inspect("mod/Main.class", Jars.annotated("Lother/Plugin;")));
    }

    @Test
    void readsAChangedJarAgain() throws IOException {
        JarInspector inspector = new JarInspector(Jars.RULES);
        Path jar = Jars.write(dir.resolve("c.jar"), "a 1", Map.of());
        assertEquals(CLEAN, inspector.inspect(jar));
        Jars.write(jar, "a 1", Map.of("nested/lib.jar", new byte[0]));
        assertEquals(List.of(Reason.of("nested_jars")), inspector.inspect(jar));
    }

    @Test
    void brokenJarsAreErrorsAndNotFreeMods() throws IOException {
        assertThrows(IOException.class, () -> inspect("mod/Main.class", new byte[] {1, 2, 3}));
        Path half = Files.write(dir.resolve("half.jar"), new byte[] {'P', 'K', 3, 4});
        assertThrows(IOException.class, () -> new JarInspector(Jars.RULES).inspect(half));
    }
}
