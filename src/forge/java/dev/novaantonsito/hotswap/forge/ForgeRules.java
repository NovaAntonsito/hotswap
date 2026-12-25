package dev.novaantonsito.hotswap.forge;

import dev.novaantonsito.hotswap.core.JarRules;
import dev.novaantonsito.hotswap.core.Reason;
import dev.novaantonsito.hotswap.game.PermanentCalls;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.event.IModBusEvent;

/** What Forge 1.21.1 only accepts while it starts. */
final class ForgeRules implements JarRules {
    /** Events of a mod's own bus that HotSwap sends to a mod started live, or that never matter in a client. */
    private static final Set<String> SENT = Set.of(
            "net.minecraftforge.fml.event.lifecycle.FMLConstructModEvent",
            "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent",
            "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent",
            "net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent",
            "net.minecraftforge.fml.event.lifecycle.FMLDedicatedServerSetupEvent",
            "net.minecraftforge.fml.event.lifecycle.ParallelDispatchEvent",
            "net.minecraftforge.fml.event.config.ModConfigEvent",
            "net.minecraftforge.fml.event.config.ModConfigEvent$Loading",
            "net.minecraftforge.fml.event.config.ModConfigEvent$Reloading",
            "net.minecraftforge.fml.event.config.ModConfigEvent$Unloading",
            "net.minecraftforge.client.event.RegisterKeyMappingsEvent",
            "net.minecraftforge.client.event.AddGuiOverlayLayersEvent",
            "net.minecraftforge.data.event.GatherDataEvent",
            "net.minecraftforge.event.RegisterGameTestsEvent");

    /** Capabilities count too: what they add to a player or a chest stays there after the mod is gone. */
    private static final Set<String> CONTENT = Set.of(
            "net.minecraftforge.registries.DeferredRegister",
            "net.minecraftforge.registries.RegisterEvent",
            "net.minecraftforge.registries.NewRegistryEvent",
            "net.minecraftforge.registries.DataPackRegistryEvent$NewRegistry",
            "net.minecraftforge.common.capabilities.CapabilityToken",
            "net.minecraftforge.common.capabilities.RegisterCapabilitiesEvent",
            "net.minecraftforge.event.AttachCapabilitiesEvent");

    private static final Set<String> NETWORK = Set.of("net.minecraftforge.network.ChannelBuilder");

    private final Set<String> worldDataFolders = Stream.concat(RegistryDataLoader.WORLDGEN_REGISTRIES.stream(), RegistryDataLoader.DIMENSION_REGISTRIES.stream())
            .map(data -> Registries.elementsDirPath(data.key())).collect(Collectors.toUnmodifiableSet());

    @Override
    public String metadataPath() { return "META-INF/mods.toml"; }

    @Override
    public List<StartupFile> startupFiles() {
        return List.of(
                new StartupFile("META-INF/jarjar/", Reason.of("nested_jars")),
                new StartupFile("META-INF/services/", Reason.of("services")),
                new StartupFile("META-INF/accesstransformer.cfg", Reason.of("access_transformer")),
                new StartupFile("META-INF/coremods.json", Reason.of("coremod")));
    }

    @Override
    public Set<String> worldDataFolders() { return worldDataFolders; }

    @Override
    public Set<String> permanentCalls() { return CALLS; }

    private static final Set<String> CALLS = Stream.concat(PermanentCalls.OF_THE_GAME.stream(), Stream.of(
            "net/minecraftforge/common/brewing/BrewingRecipeRegistry.addRecipe",
            "net/minecraftforge/client/gui/overlay/ForgeLayeredDraw.addConditionTo")).collect(Collectors.toUnmodifiableSet());

    @Override
    public Reason forbiddenType(String className) {
        if (CONTENT.contains(className)) return Reason.of("content");
        if (NETWORK.contains(className)) return Reason.of("network");
        if (!className.startsWith("net.minecraftforge.") || SENT.contains(className)) return null;
        try {
            return reasonFor(Class.forName(className, false, ForgeRules.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return null; // starting the mod will tell
        }
    }

    @Override
    public Reason annotation(String className) {
        try {
            String module = Class.forName(className, false, ForgeRules.class.getClassLoader()).getModule().getName();
            for (var file : ModList.get().getModFiles()) {
                String id = file.getMods().isEmpty() ? "forge" : file.getMods().getFirst().getModId();
                if (file.moduleName().equals(module) && !id.equals("minecraft") && !id.equals("forge")) {
                    return Reason.of("plugin", file.getMods().getFirst().getDisplayName());
                }
            }
        } catch (ClassNotFoundException | LinkageError e) {
            // The mod that would look for it is not here.
        }
        return null;
    }

    /** Null when this is not an event, or a mod can listen to it without having been there at startup. */
    static Reason reasonFor(Class<?> event) {
        if (CONTENT.contains(event.getName())) return Reason.of("content");
        // An abstract one is only the parent of the event the mod really uses.
        if (!IModBusEvent.class.isAssignableFrom(event) || Modifier.isAbstract(event.getModifiers()) || SENT.contains(event.getName())) return null;
        return Reason.of("startup_event", event.getName().substring(event.getPackageName().length() + 1).replace('$', '.'));
    }
}
