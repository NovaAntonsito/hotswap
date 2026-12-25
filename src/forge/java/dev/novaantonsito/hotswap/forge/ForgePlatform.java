package dev.novaantonsito.hotswap.forge;

import com.mojang.logging.LogUtils;
import dev.novaantonsito.hotswap.core.Dependency;
import dev.novaantonsito.hotswap.core.InstalledMod;
import dev.novaantonsito.hotswap.core.Internals;
import dev.novaantonsito.hotswap.core.NeedsRestartException;
import dev.novaantonsito.hotswap.core.Platform;
import dev.novaantonsito.hotswap.core.Reason;
import dev.novaantonsito.hotswap.core.Transaction;
import dev.novaantonsito.hotswap.game.GameChecks;
import dev.novaantonsito.hotswap.game.GamePause;
import dev.novaantonsito.hotswap.game.HotSwap;
import dev.novaantonsito.hotswap.game.ResourceReload;
import java.io.InputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.DeferredWorkQueue;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.ModLoadingStage;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.IModBusEvent;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLConstructModEvent;
import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.minecraftforge.fml.loading.VersionSupportMatrix;
import net.minecraftforge.fml.loading.moddiscovery.ModFile;
import net.minecraftforge.forgespi.language.IModInfo;
import net.minecraftforge.forgespi.locating.IModFile;
import net.minecraftforge.registries.RegistryManager;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.slf4j.Logger;

/** Starts and removes mods in a running Forge client. */
@SuppressWarnings("removal") // Forge marks what it uses itself while loading
final class ForgePlatform implements Platform<LoadedMod, PreparedMod> {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Set<String> PROTECTED = Set.of("minecraft", "forge", HotSwap.ID);
    /** Mods with code, and mods that only have resources and data. */
    private static final Set<String> LANGUAGES = Set.of("javafml", "lowcodefml");
    private static final String PACK = "mod:";

    private interface EventFactory<T extends Event & IModBusEvent> { T create(ModContainer container, ModLoadingStage stage); }

    /** How many game listeners each mod left after starting, to compare with later. */
    private final Map<ModContainer, Integer> expectedListeners = new WeakHashMap<>();
    /** The bus of a mod that did not finish starting, to be cleaned with it. */
    private final Map<Module, IEventBus> buses = new WeakHashMap<>();

    ForgePlatform() throws Throwable { for (IEventBus bus : EventListeners.buses(null)) LiveListeners.install(bus); }

    @Override
    public Reason unavailable() { return GameChecks.unavailable(); }

    @Override
    public List<InstalledMod> mods() { return Registrations.containers().stream().map(mod -> describe(mod.getModInfo())).toList(); }

    private static InstalledMod describe(IModInfo info) {
        Path path = info.getOwningFile().getFile().getFilePath();
        List<Dependency> dependencies = new ArrayList<>();
        for (IModInfo.ModVersion d : info.getDependencies()) {
            if (d.getSide() == IModInfo.DependencySide.SERVER) continue;
            var range = d.getVersionRange();
            dependencies.add(new Dependency(d.getModId(), d.isMandatory() ? Dependency.Kind.REQUIRED : Dependency.Kind.OPTIONAL, range.toString(),
                    version -> !range.hasRestrictions() || range.containsVersion(new DefaultArtifactVersion(version))
                            || VersionSupportMatrix.testVersionSupportMatrix(range, d.getModId(), "mod"))); // Forge takes mods for 1.21 too
        }
        return new InstalledMod(info.getModId(), info.getDisplayName(), info.getVersion().toString(), isOwnJar(path) ? path : null, dependencies);
    }

    /** Not inside another jar, nor a folder of a development project. */
    private static boolean isOwnJar(Path path) { return path.getFileSystem() == FileSystems.getDefault() && Files.isRegularFile(path); }

    @Override
    public LoadedMod running(String id) {
        ModContainer container = ModList.get().getModContainerById(id).orElseThrow();
        Module module = Registrations.moduleOf(container);
        return new LoadedMod((ModFile) container.getModInfo().getOwningFile().getFile(), container, module, module != null && PreparedMod.isLive(module));
    }

    // --- checks before touching anything ---

    private static List<Reason> blockersOf(ModFile file) {
        List<Reason> reasons = new ArrayList<>();
        if (file.getType() != IModFile.Type.MOD) reasons.add(Reason.of("library"));
        if (file.getModInfos().size() > 1) reasons.add(Reason.of("several_mods"));
        if (file.getModFileInfo().requiredLanguageLoaders().stream().anyMatch(spec -> !LANGUAGES.contains(spec.languageName()))) {
            reasons.add(Reason.of("language"));
        }
        if (file.getSecureJar().moduleDataProvider().getManifest().getMainAttributes().getValue("MixinConfigs") != null) reasons.add(Reason.of("mixins"));
        if (!file.getAccessTransformers().isEmpty()) reasons.add(Reason.of("access_transformer"));
        if (!file.getCoreMods().isEmpty()) reasons.add(Reason.of("coremod"));
        return reasons;
    }

    @Override
    public List<Reason> blockersToRemove(LoadedMod mod) {
        if (PROTECTED.contains(mod.id())) return List.of(Reason.of("protected"));
        if (mod.module() == null) return List.of(Reason.of("language"));
        List<Reason> reasons = blockersOf(mod.file());
        if (mod.file().getFilePath().getFileSystem() != FileSystems.getDefault()) reasons.add(Reason.of("nested"));
        if (GameChecks.hasContent(mod.id(), mod.module()) || hasForgeContent(mod)) reasons.add(Reason.of("content"));
        try {
            reasons.addAll(blockersOfEvents(mod.container(), mod.module()));
            if (HudLayers.changesOthers(mod)) reasons.add(Reason.of("hud_layers"));
        } catch (Throwable t) {
            LOGGER.error("Could not look at {}", mod.id(), t);
            reasons.add(Reason.of("failed", t.toString()));
        }
        String thread = GameChecks.threadOf(mod.module());
        if (thread != null) reasons.add(Reason.of("thread", thread));
        return reasons;
    }

    /** Forge has registries that the game does not know about. */
    private static boolean hasForgeContent(LoadedMod mod) {
        for (var registry : RegistryManager.ACTIVE.getRegistries().entrySet()) {
            if (registry.getKey().getNamespace().equals(mod.id())) return true;
            if (registry.getValue().getKeys().stream().anyMatch(id -> id.getNamespace().equals(mod.id()))) return true;
        }
        return false;
    }

    private static List<Reason> blockersOfEvents(ModContainer container, Module module) throws Throwable {
        List<Class<?>> events = new ArrayList<>(EventListeners.listenedOn(MinecraftForge.EVENT_BUS, module));
        IEventBus bus = Registrations.busOf(container);
        if (bus != null) events.addAll(EventListeners.listenedOn(bus, null));
        List<Reason> reasons = new ArrayList<>();
        for (Class<?> event : events) {
            Reason reason = ForgeRules.reasonFor(event);
            if (reason != null) reasons.add(reason);
        }
        return reasons;
    }

    @Override
    public PreparedMod prepare(Path copy, List<Reason> found) throws Exception { return PreparedMod.read(copy); }

    @Override
    public InstalledMod describe(PreparedMod prepared) { return describe(prepared.file.getModInfos().getFirst()); }

    @Override
    public List<Reason> blockersToStart(PreparedMod prepared) {
        List<Reason> reasons = blockersOf(prepared.file);
        if (PROTECTED.contains(prepared.file.getModInfos().getFirst().getModId())) reasons.add(Reason.of("protected"));
        return reasons;
    }

    @Override
    public void discard(PreparedMod prepared) { close(prepared.file, prepared.module); }

    @Override
    public void release(LoadedMod mod) {
        if (mod.live()) {
            close(mod.file(), mod.module());
        } else {
            forget(mod.module()); // the game itself keeps the jars it opened at startup
        }
    }

    private static void forget(Module module) {
        try {
            EventListeners.forget(module);
        } catch (Throwable t) {
            LOGGER.warn("Could not free the memory of {}", module, t);
        }
    }

    private void close(ModFile file, Module module) {
        try {
            IEventBus bus = buses.remove(module);
            if (bus != null) EventListeners.forgetBus(bus);
            forget(module);
            Registrations.forget(module);
            PreparedMod.close(file.getSecureJar());
        } catch (Throwable t) {
            LOGGER.warn("Could not free the memory of {}", module, t);
        }
    }

    // --- changes ---

    @Override
    public void whilePaused(Transaction.Action action) throws Throwable { GamePause.run(action); }

    @Override
    public void remove(LoadedMod mod, Transaction tx) throws Throwable {
        Registrations.removeKeys(mod.container(), tx);
        HudLayers.remove(mod.module(), tx);
        EventListeners.remove(mod.module(), tx);
        Registrations.removeConfigs(mod, tx);
        Registrations.removeFromList(mod, tx);
    }

    @Override
    public LoadedMod start(PreparedMod prepared, Transaction tx) throws Throwable {
        IModInfo info = prepared.file.getModInfos().getFirst();
        var scan = prepared.file.getScanResult();
        var target = scan.getTargets().get(info.getModId());
        if (target == null) throw new IllegalArgumentException("No class marked with @Mod(\"" + info.getModId() + "\")");
        ModLoadingContext context = ModLoadingContext.get();
        ModContainer[] made = new ModContainer[1];
        try {
            tx.step(() -> {
                ModContainer container = made[0] = target.loadMod(info, scan, prepared.layer);
                Registrations.isLive(container, prepared.module);
                IEventBus bus = Registrations.busOf(container);
                if (bus != null) {
                    buses.put(prepared.module, bus);
                    LiveListeners.install(bus);
                }
                context.setActiveContainer(container);
                Runnable construct = Internals.<Map<ModLoadingStage, Runnable>>get(ModContainer.class, container, "activityMap").get(ModLoadingStage.CONSTRUCT);
                if (construct != null) construct.run();
                send(container, ModLoadingStage.CONSTRUCT, FMLConstructModEvent::new);
            }, () -> {
                EventListeners.remove(prepared.module, new Transaction());
                Registrations.untrackConfigs(info.getModId());
            });
            ModContainer container = made[0];
            for (Reason reason : blockersOfEvents(container, prepared.module)) throw new NeedsRestartException(reason);
            LoadedMod mod = new LoadedMod(prepared.file, container, prepared.module, true);
            // Same order as when the game starts.
            Registrations.addToList(mod, tx);
            Registrations.openConfigs(mod.id());
            Registrations.addKeys(container, tx);
            if (Registrations.busOf(container) != null) HudLayers.add(Registrations.busOf(container), tx);
            send(container, ModLoadingStage.COMMON_SETUP, FMLCommonSetupEvent::new);
            send(container, ModLoadingStage.SIDED_SETUP, FMLClientSetupEvent::new);
            send(container, ModLoadingStage.COMPLETE, FMLLoadCompleteEvent::new);
            Internals.set(ModContainer.class, container, "modLoadingStage", ModLoadingStage.DONE);
            expectedListeners.put(container, EventListeners.count(prepared.module));
            return mod;
        } finally {
            context.setActiveContainer(null);
        }
    }

    /** Sends an event of the start of the game and does the work the mod leaves for after it, in a queue of its own. */
    private static <T extends Event & IModBusEvent> void send(ModContainer container, ModLoadingStage stage, EventFactory<T> factory) throws Throwable {
        IEventBus bus = Registrations.busOf(container);
        if (bus == null) return;
        Map<ModLoadingStage, DeferredWorkQueue> queues = Internals.get(DeferredWorkQueue.class, null, "workQueues");
        DeferredWorkQueue before = queues.get(stage);
        DeferredWorkQueue queue = new DeferredWorkQueue(stage); // puts itself in the map
        ModLoadingContext.get().setActiveContainer(container);
        try {
            bus.post(factory.create(container, stage));
            queue.runTasks();
        } catch (RuntimeException e) {
            // The queue wraps what went wrong in an exception that says nothing.
            throw e.getSuppressed().length > 0 && e.getMessage() == null ? e.getSuppressed()[0] : e;
        } finally {
            queues.put(stage, before);
            ModLoadingContext.get().setActiveContainer(container);
        }
    }

    @Override
    public void refresh() throws Throwable { ResourceReload.run(PACK); }

    // --- checks after a change ---

    @Override
    public List<Reason> verifyRunning(LoadedMod mod) throws Throwable {
        List<String> wrong = new ArrayList<>();
        GamePause.run(() -> {
            if (ModList.get().getModContainerById(mod.id()).orElse(null) != mod.container()) wrong.add("mod list");
            Integer expected = expectedListeners.get(mod.container());
            int listeners = EventListeners.count(mod.module());
            if (expected != null && listeners != expected) wrong.add("listeners " + listeners + "/" + expected);
            for (ModConfig config : Registrations.configsOf(mod.id())) {
                boolean inWorld = Minecraft.getInstance().getSingleplayerServer() != null;
                if (config.getConfigData() == null && (config.getType() != ModConfig.Type.SERVER || inWorld)) wrong.add("config " + config.getFileName());
            }
            checkResources(mod, PackType.CLIENT_RESOURCES, Minecraft.getInstance().getResourceManager(), wrong);
            MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
            if (server != null) checkResources(mod, PackType.SERVER_DATA, server.getResourceManager(), wrong);
        });
        return wrong.isEmpty() ? List.of() : List.of(Reason.of("not_verified", String.join(", ", wrong)));
    }

    @Override
    public List<Reason> verifyGone(LoadedMod mod) throws Throwable {
        List<String> left = new ArrayList<>();
        GamePause.run(() -> {
            if (Registrations.containers().contains(mod.container())) left.add("mod list");
            int listeners = EventListeners.count(mod.module());
            if (listeners > 0) left.add("listeners " + listeners);
            Path root = mod.file().getSecureJar().getRootPath();
            if (Files.isDirectory(root.resolve("assets")) && packOf(mod.id(), Minecraft.getInstance().getResourceManager()) != null && !ModList.get().isLoaded(mod.id())) left.add("resources");
            if (HudLayers.has(mod.module())) left.add("HUD");
            if (Registrations.configsOf(mod.id()).stream().anyMatch(c -> Registrations.belongsTo(c, mod.container()))) left.add("config");
        });
        return left.isEmpty() ? List.of() : List.of(Reason.of("left_behind", String.join(", ", left)));
    }

    /** Forge puts the resources of most mods together inside one pack. */
    private static Stream<PackResources> withChildren(PackResources pack) {
        var children = pack.getChildren();
        return children == null ? Stream.of(pack) : Stream.concat(Stream.of(pack), children.stream().flatMap(ForgePlatform::withChildren));
    }

    private static PackResources packOf(String modId, ResourceManager manager) {
        return manager.listPacks().flatMap(ForgePlatform::withChildren).filter(pack -> pack.packId().equals(PACK + modId)).findFirst().orElse(null);
    }

    private static void checkResources(LoadedMod mod, PackType type, ResourceManager manager, List<String> wrong) throws Exception {
        PackResources pack = packOf(mod.id(), manager);
        GameChecks.resources(mod.file().getSecureJar().getRootPath(), type, id -> {
            IoSupplier<InputStream> file = pack == null ? null : pack.getResource(type, id);
            return file == null ? null : file.get();
        }, wrong);
    }
}
