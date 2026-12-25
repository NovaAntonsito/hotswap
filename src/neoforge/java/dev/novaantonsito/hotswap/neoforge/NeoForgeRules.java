package dev.novaantonsito.hotswap.neoforge;

import dev.novaantonsito.hotswap.core.JarRules;
import dev.novaantonsito.hotswap.core.Reason;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.registries.Registries;
import net.neoforged.fml.ModList;
import net.neoforged.fml.event.IModBusEvent;
import net.neoforged.neoforge.registries.DataPackRegistriesHooks;

/** What NeoForge 1.21.1 only accepts while it starts. */
final class NeoForgeRules implements JarRules {
    /** Events of a mod's own bus that HotSwap sends to a mod started live, or that never matter in a client. */
    private static final Set<String> SENT = Set.of(
            "net.neoforged.fml.event.lifecycle.FMLConstructModEvent",
            "net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent",
            "net.neoforged.fml.event.lifecycle.FMLClientSetupEvent",
            "net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent",
            "net.neoforged.fml.event.lifecycle.FMLDedicatedServerSetupEvent",
            "net.neoforged.fml.event.lifecycle.ParallelDispatchEvent",
            "net.neoforged.fml.event.config.ModConfigEvent",
            "net.neoforged.fml.event.config.ModConfigEvent$Loading",
            "net.neoforged.fml.event.config.ModConfigEvent$Reloading",
            "net.neoforged.fml.event.config.ModConfigEvent$Unloading",
            "net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent",
            "net.neoforged.neoforge.client.event.RegisterGuiLayersEvent",
            "net.neoforged.neoforge.data.event.GatherDataEvent",
            "net.neoforged.neoforge.event.RegisterGameTestsEvent");

    private static final Set<String> CONTENT = Set.of(
            "net.neoforged.neoforge.registries.DeferredRegister",
            "net.neoforged.neoforge.registries.DeferredRegister$Items",
            "net.neoforged.neoforge.registries.DeferredRegister$Blocks",
            "net.neoforged.neoforge.registries.DeferredRegister$DataComponents",
            "net.neoforged.neoforge.registries.RegisterEvent",
            "net.neoforged.neoforge.registries.NewRegistryEvent",
            "net.neoforged.neoforge.registries.DataPackRegistryEvent$NewRegistry");

    private static final Set<String> NETWORK = Set.of(
            "net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent",
            "net.neoforged.neoforge.network.event.RegisterConfigurationTasksEvent");

    private final Set<String> worldDataFolders = DataPackRegistriesHooks.getDataPackRegistriesWithDimensions()
            .map(data -> Registries.elementsDirPath(data.key())).collect(Collectors.toUnmodifiableSet());

    @Override
    public String metadataPath() { return "META-INF/neoforge.mods.toml"; }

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
    public Set<String> permanentCalls() {
        return Set.of(
                "net/minecraft/core/Registry.register",
                "net/minecraft/core/Registry.registerForHolder",
                "net/minecraft/client/renderer/item/ItemProperties.register",
                "net/minecraft/client/renderer/item/ItemProperties.registerGeneric",
                "net/minecraft/client/renderer/entity/EntityRenderers.register",
                "net/minecraft/client/renderer/blockentity/BlockEntityRenderers.register",
                "net/minecraft/client/renderer/ItemBlockRenderTypes.setRenderLayer",
                "net/minecraft/client/gui/screens/MenuScreens.register",
                "net/minecraft/world/level/block/DispenserBlock.registerBehavior",
                "net/minecraft/world/level/block/DispenserBlock.registerProjectileBehavior",
                "net/minecraft/network/syncher/EntityDataSerializers.registerSerializer",
                "net/minecraft/world/level/GameRules.register",
                "net/minecraft/stats/Stats.makeCustomStat",
                "net/neoforged/neoforge/client/event/RegisterGuiLayersEvent.wrapLayer",
                "net/neoforged/neoforge/client/event/RegisterGuiLayersEvent.replaceLayer",
                // Work that would go on by itself after the mod is gone.
                "java/util/Timer.<init>",
                "java/lang/Runtime.addShutdownHook",
                "java/util/concurrent/Executors.newCachedThreadPool",
                "java/util/concurrent/Executors.newFixedThreadPool",
                "java/util/concurrent/Executors.newScheduledThreadPool",
                "java/util/concurrent/Executors.newSingleThreadExecutor",
                "java/util/concurrent/Executors.newSingleThreadScheduledExecutor",
                "java/util/concurrent/Executors.newThreadPerTaskExecutor",
                "java/util/concurrent/Executors.newVirtualThreadPerTaskExecutor",
                "java/util/concurrent/Executors.newWorkStealingPool");
    }

    @Override
    public Reason forbiddenType(String className) {
        if (CONTENT.contains(className)) return Reason.of("content");
        if (!className.startsWith("net.neoforged.") || SENT.contains(className)) return null;
        try {
            return reasonFor(Class.forName(className, false, NeoForgeRules.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError e) {
            return null; // starting the mod will tell
        }
    }

    @Override
    public Reason annotation(String className) {
        try {
            String module = Class.forName(className, false, NeoForgeRules.class.getClassLoader()).getModule().getName();
            for (var file : ModList.get().getModFiles()) {
                String id = file.getMods().isEmpty() ? "neoforge" : file.getMods().getFirst().getModId();
                if (file.moduleName().equals(module) && !id.equals("minecraft") && !id.equals("neoforge")) {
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
        if (NETWORK.contains(event.getName())) return Reason.of("network");
        // An abstract one is only the parent of the event the mod really uses.
        if (!IModBusEvent.class.isAssignableFrom(event) || Modifier.isAbstract(event.getModifiers()) || SENT.contains(event.getName())) return null;
        return Reason.of("startup_event", event.getSimpleName());
    }
}
