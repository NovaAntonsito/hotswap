package dev.novaantonsito.hotswap.forge;

import cpw.mods.jarhandling.JarMetadata;
import cpw.mods.jarhandling.SecureJar;
import dev.novaantonsito.hotswap.game.HotSwap;
import java.io.IOException;
import java.lang.module.Configuration;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraftforge.eventbus.EventSubclassTransformer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.moddiscovery.ModFile;
import net.minecraftforge.fml.loading.moddiscovery.ModFileInfo;
import net.minecraftforge.fml.loading.moddiscovery.ModFileParser;
import net.minecraftforge.securemodules.SecureModuleClassLoader;
import net.minecraftforge.securemodules.SecureModuleFinder;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;

/** A jar with its own class loader on top of the game, before any of its code runs. */
final class PreparedMod {
    final ModFile file;
    final ModuleLayer layer;
    final Module module;

    private PreparedMod(ModFile file, ModuleLayer layer, Module module) {
        this.file = file;
        this.layer = layer;
        this.module = module;
    }

    static boolean isLive(Module module) { return module.getClassLoader() instanceof Loader; }

    static PreparedMod read(Path jar) throws Exception {
        Metadata[] metadata = new Metadata[1];
        SecureJar contents = SecureJar.from(self -> metadata[0] = new Metadata(self), jar);
        try {
            // Whoever finds the jars at startup also knows how to walk through one of them.
            ModFile own = (ModFile) ModList.get().getModFileById(HotSwap.ID).getFile();
            ModFile file = new ModFile(contents, own.getProvider(), ModFileParser::modsTomlParser);
            metadata[0].file = file;
            if (!file.identifyMods() || file.getModFileInfo() == null || file.getModInfos().isEmpty()) throw new IllegalArgumentException("No mod in " + jar.getFileName());
            if (file.getModFileInfo().getFileProperties().containsKey(ModFileInfo.NOT_A_FORGE_MOD_PROP)) throw new IllegalArgumentException("Made for another loader: " + jar.getFileName());
            file.identifyLanguage();
            file.setScanResult(file.compileContent(), null);

            ModuleLayer game = PreparedMod.class.getModule().getLayer();
            Set<ModuleLayer> below = withParents(game);
            String name = contents.name();
            Configuration configuration = game.configuration().resolve(SecureModuleFinder.of(contents), ModuleFinder.of(), Set.of(name));
            Loader loader = new Loader(name, configuration, List.copyOf(below));
            ModuleLayer.Controller controller = ModuleLayer.defineModules(configuration, List.of(game), m -> loader);
            Module module = controller.layer().findModule(name).orElseThrow();
            for (ModuleLayer layer : below) {
                for (Module other : layer.modules()) if (!other.getName().equals(name)) controller.addReads(module, other);
            }
            return new PreparedMod(file, controller.layer(), module);
        } catch (Throwable t) {
            close(contents);
            throw t;
        }
    }

    static void close(SecureJar jar) throws IOException { jar.getRootPath().getFileSystem().close(); }

    private static Set<ModuleLayer> withParents(ModuleLayer start) {
        Set<ModuleLayer> all = new LinkedHashSet<>();
        ArrayDeque<ModuleLayer> queue = new ArrayDeque<>(List.of(start));
        while (!queue.isEmpty()) {
            ModuleLayer layer = queue.poll();
            if (all.add(layer)) queue.addAll(layer.parents());
        }
        return all;
    }

    /**
     * An open module that declares no dependencies. As the automatic module Forge makes at startup,
     * Java would refuse a second version: "Module X reads another module named X".
     */
    private static final class Metadata implements JarMetadata {
        private final SecureJar jar;
        ModFile file;

        Metadata(SecureJar jar) { this.jar = jar; }

        @Override
        public String name() { return file.getModInfos().getFirst().getModId(); }

        @Override
        public String version() { return file.getModFileInfo().versionString(); }

        @Override
        public ModuleDescriptor descriptor() {
            return ModuleDescriptor.newOpenModule(name()).version(version()).packages(jar.getPackages()).build();
        }
    }

    private static final class Loader extends SecureModuleClassLoader {
        static { ClassLoader.registerAsParallelCapable(); }

        private static final EventSubclassTransformer EVENTS = new EventSubclassTransformer();

        /** Java remembers every jar opened through an address, which would keep the file in use for good. */
        private static final URLStreamHandler WITHOUT_CACHE = new URLStreamHandler() {
            @Override
            @SuppressWarnings("deprecation")
            protected URLConnection openConnection(URL url) throws IOException {
                URLConnection connection = new URL(url.toExternalForm()).openConnection();
                connection.setUseCaches(false);
                return connection;
            }
        };

        Loader(String name, Configuration configuration, List<ModuleLayer> below) {
            super("hotswap-" + name, null, configuration, below, List.of());
            fallbackClassLoader = PreparedMod.class.getClassLoader();
        }

        @Override
        @SuppressWarnings("deprecation")
        protected URL findResource(String module, String name) throws IOException {
            URL found = super.findResource(module, name);
            return found == null ? null : new URL(null, found.toExternalForm(), WITHOUT_CACHE);
        }

        /** Forge completes every event class as it loads; without that, an event of the mod would reach the listeners of its parent. */
        @Override
        protected byte[] maybeTransformClassBytes(byte[] bytes, String name, String context) {
            if (bytes.length == 0) return bytes;
            ClassReader reader = new ClassReader(bytes);
            if (reader.getSuperName() == null || reader.getSuperName().equals("java/lang/Object")) return bytes;
            ClassNode node = new ClassNode();
            reader.accept(node, 0);
            Thread thread = Thread.currentThread();
            ClassLoader before = thread.getContextClassLoader();
            thread.setContextClassLoader(this); // where Forge looks for the parent of the class
            try {
                if (EVENTS.transform(node, Type.getObjectType(node.name)).isEmpty()) return bytes;
            } finally {
                thread.setContextClassLoader(before);
            }
            ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            return writer.toByteArray();
        }
    }
}
