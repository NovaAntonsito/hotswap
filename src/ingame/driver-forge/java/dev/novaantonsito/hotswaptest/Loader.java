package dev.novaantonsito.hotswaptest;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.fml.ModList;

/** What the tests ask Forge directly, without going through HotSwap. */
final class Loader {
    static final String ID = "forge", METADATA = "META-INF/mods.toml";
    /** The jars the tests make have no code, which in Forge is another language. */
    static final String HEADER = "modLoader=\"lowcodefml\"\nloaderVersion=\"[1,)\"\nlicense=\"x\"\n";

    /** Forge keeps a copy in each world; the tests play in this one. */
    static final Path SERVER_CONFIGS = Path.of("saves/lab/serverconfig");

    private Loader() {}

    static Map<Object, List<?>> gameListeners() throws Throwable { return Driver.read(EventBus.class, MinecraftForge.EVENT_BUS, "listeners"); }

    static boolean isLoaded(String id) { return ModList.get().isLoaded(id); }

    static List<String> modIds() { return ModList.get().getMods().stream().map(m -> m.getModId()).sorted().toList(); }

    static String versionOf(String id) { return ModList.get().getModFileById(id).versionString(); }

    static ClassLoader classLoaderOf(String id) throws Throwable { return ModList.get().getModContainerById(id).orElseThrow().getMod().getClass().getClassLoader(); }

    static String dependency(String mod, String on, String type, String range) {
        return "[[dependencies.%s]]\nmodId=\"%s\"\nmandatory=%s\nversionRange=\"%s\"\nordering=\"NONE\"\nside=\"BOTH\"\n".formatted(mod, on, type.equals("required"), range);
    }

    /** Jars only this loader can refuse, or that say the same in another way. */
    static List<Driver.Jar> jars() {
        return List.of(new Driver.Jar("mixed", "", Map.of("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\nMixinConfigs: mixed.mixins.json\n"), "mixins"));
    }
}
