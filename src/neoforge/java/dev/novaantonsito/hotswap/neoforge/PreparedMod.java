package dev.novaantonsito.hotswap.neoforge;

import cpw.mods.cl.JarModuleFinder;
import cpw.mods.cl.ModuleClassLoader;
import cpw.mods.jarhandling.JarContents;
import cpw.mods.jarhandling.LazyJarMetadata;
import cpw.mods.jarhandling.SecureJar;
import dev.novaantonsito.hotswap.neoforge.graft.Graft;
import java.lang.module.Configuration;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.ModFileParser;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;

/** A jar with its own class loader on top of the game, before any of its code runs. */
final class PreparedMod {
    final ModFile file;
    final ModuleLayer layer;
    final Module module;
    /** Null unless the experimental mode is needed. */
    final Graft graft;

    private PreparedMod(ModFile file, ModuleLayer layer, Module module, Graft graft) {
        this.file = file;
        this.layer = layer;
        this.module = module;
        this.graft = graft;
    }

    static PreparedMod readWithMixins(Path jar) throws Exception {
        Graft graft = Graft.read(jar);
        ModFile file = graft.files().getFirst();
        return new PreparedMod(file, graft.layer(), graft.layer().findModule(file.getModFileInfo().moduleName()).orElseThrow(), graft);
    }

    static PreparedMod read(Path jar) throws Exception {
        Metadata metadata = new Metadata(JarContents.of(jar));
        ModFile file = new ModFile(SecureJar.from(metadata.contents, metadata), ModFileParser::modsTomlParser, ModFileDiscoveryAttributes.DEFAULT);
        try {
            metadata.file = file;
            if (!file.identifyMods() || file.getModInfos().isEmpty()) throw new IllegalArgumentException("No mod in " + jar.getFileName());
            file.identifyLanguage();
            file.setScanResult(file.compileContent(), null);

            ModuleLayer game = PreparedMod.class.getModule().getLayer();
            Set<ModuleLayer> below = withParents(game);
            String name = file.getModFileInfo().moduleName();
            Configuration configuration = game.configuration().resolve(JarModuleFinder.of(file.getSecureJar()), ModuleFinder.of(), Set.of(name));
            // ModuleClassLoader looks in the layers it is given, but not in their parents.
            ModuleClassLoader loader = new ModuleClassLoader("hotswap-" + name, configuration, List.copyOf(below));
            loader.setFallbackClassLoader(PreparedMod.class.getClassLoader());
            ModuleLayer.Controller controller = ModuleLayer.defineModules(configuration, List.of(game), m -> loader);
            Module module = controller.layer().findModule(name).orElseThrow();
            for (ModuleLayer layer : below) {
                for (Module other : layer.modules()) if (!other.getName().equals(name)) controller.addReads(module, other);
            }
            return new PreparedMod(file, controller.layer(), module, null);
        } catch (Throwable t) {
            file.getSecureJar().close();
            throw t;
        }
    }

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
     * An open module that declares no dependencies. As the automatic module NeoForge makes at startup,
     * Java would refuse a second version: "Module X reads another module named X".
     */
    private static final class Metadata extends LazyJarMetadata {
        final JarContents contents;
        ModFile file;

        Metadata(JarContents contents) { this.contents = contents; }

        @Override
        public String name() { return file.getModFileInfo().moduleName(); }

        @Override
        public String version() { return file.getModFileInfo().versionString(); }

        @Override
        protected ModuleDescriptor computeDescriptor() {
            return ModuleDescriptor.newOpenModule(name()).version(version())
                    .packages(contents.getPackagesExcluding("assets", "data")).build();
        }
    }
}
