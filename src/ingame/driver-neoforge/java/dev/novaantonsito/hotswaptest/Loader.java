package dev.novaantonsito.hotswaptest;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.neoforged.bus.EventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;

/** What the tests ask NeoForge directly, without going through HotSwap. */
final class Loader {
    static final String ID = "neoforge", METADATA = "META-INF/neoforge.mods.toml";
    static final String HEADER = "modLoader=\"javafml\"\nloaderVersion=\"[4,)\"\nlicense=\"x\"\n";

    static final Path SERVER_CONFIGS = Path.of("config");

    private Loader() {}

    static Map<Object, List<?>> gameListeners() throws Throwable { return Driver.read(EventBus.class, NeoForge.EVENT_BUS, "listeners"); }

    static boolean isLoaded(String id) { return ModList.get().isLoaded(id); }

    static List<String> modIds() { return ModList.get().getMods().stream().map(m -> m.getModId()).sorted().toList(); }

    static String versionOf(String id) { return ModList.get().getModFileById(id).versionString(); }

    static ClassLoader classLoaderOf(String id) throws Throwable {
        Object container = ModList.get().getModContainerById(id).orElseThrow();
        return Driver.<Module>read(container.getClass(), container, "layer").getClassLoader();
    }

    static String dependency(String mod, String on, String type, String range) {
        return "[[dependencies.%s]]\nmodId=\"%s\"\ntype=\"%s\"\nversionRange=\"%s\"\nordering=\"NONE\"\nside=\"BOTH\"\n".formatted(mod, on, type, range);
    }

    /** Jars only this loader can refuse, or that say the same in another way. */
    static List<Driver.Jar> jars() {
        return List.of(
                new Driver.Jar("mixed", "[[mixins]]\nconfig=\"mixed.mixins.json\"\n", Map.of(), "mixins"),
                new Driver.Jar("enums", "enumExtensions=\"x.json\"\n", Map.of(), "enum_extension"),
                new Driver.Jar("rival", dependency("rival", "base", "incompatible", "[1,)"), Map.of(), "incompatible"));
    }
}
