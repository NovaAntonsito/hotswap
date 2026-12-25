package dev.novaantonsito.hotswap.game;

import dev.novaantonsito.hotswap.core.Reason;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackType;

/** What can be asked to the game itself, whatever the loader is. */
public final class GameChecks {
    /** Opens one file the way the game does, or null when the mod's pack has no such file. */
    public interface Pack { InputStream open(ResourceLocation id) throws Exception; }

    private GameChecks() {}

    /** Null when mods can be changed now. */
    public static Reason unavailable() {
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (mc.getConnection() != null && server == null) return Reason.of("multiplayer");
        if (server != null && server.isPublished()) return Reason.of("lan");
        if (mc.getOverlay() != null || (server != null && (mc.player == null || !server.isReady()))
                || (server == null && mc.level != null)) return Reason.of("loading");
        return null;
    }

    /** Blocks, items, entities or anything else in a registry, under the mod's name or made of its classes. */
    public static boolean hasContent(String modId, Module module) {
        for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
            if (registry.key().location().getNamespace().equals(modId)) return true;
            for (ResourceLocation id : registry.keySet()) if (id.getNamespace().equals(modId)) return true;
            for (Object value : registry) if (value.getClass().getModule() == module) return true;
        }
        return false;
    }

    /** The name of a thread that runs code of the mod, or null. */
    public static String threadOf(Module module) {
        for (var entry : Thread.getAllStackTraces().entrySet()) {
            Thread thread = entry.getKey();
            if (thread.getName().equals("Render thread") || thread.getName().equals("Server thread")) continue;
            if (thread.getClass().getModule() == module
                    || Arrays.stream(entry.getValue()).anyMatch(frame -> module.getName().equals(frame.getModuleName()))) return thread.getName();
        }
        return null;
    }

    /** The game must be serving the very bytes of this jar, not the ones of the previous version. */
    public static void resources(Path jarRoot, PackType type, Pack pack, List<String> wrong) throws Exception {
        Path root = jarRoot.resolve(type.getDirectory());
        if (!Files.isDirectory(root)) return;
        List<Path> files;
        try (Stream<Path> found = Files.walk(root)) { files = found.filter(Files::isRegularFile).toList(); }
        for (Path file : files) {
            String path = root.relativize(file).toString().replace('\\', '/');
            int split = path.indexOf('/');
            ResourceLocation id = split < 0 ? null : ResourceLocation.tryBuild(path.substring(0, split), path.substring(split + 1));
            if (id == null) continue; // the game ignores files with such names
            try (InputStream in = pack.open(id)) {
                if (in != null && Arrays.equals(in.readAllBytes(), Files.readAllBytes(file))) continue;
            }
            wrong.add(id.toString());
            return;
        }
    }
}
