package dev.novaantonsito.hotswap.neoforge;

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
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.neoforged.bus.api.Event;
import net.neoforged.fml.DeferredWorkQueue;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.ModLoadingContext;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.IModBusEvent;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.fml.event.lifecycle.FMLConstructModEvent;
import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.neoforged.fml.javafmlmod.FMLModContainer;
import net.neoforged.fml.loading.VersionSupportMatrix;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IModFile;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.slf4j.Logger;

/** Starts and removes mods in a running NeoForge client. */
final class NeoForgePlatform implements Platform<LoadedMod, PreparedMod> {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Set<String> PROTECTED = Set.of("minecraft", "neoforge", HotSwap.ID);

    private interface EventFactory<T extends Event & IModBusEvent> { T create(ModContainer container, DeferredWorkQueue queue); }

    /** How many game listeners each mod left after starting, to compare with later. */
    private final Map<ModContainer, Integer> expectedListeners = new WeakHashMap<>();

    @Override
    public Reason unavailable() { return GameChecks.unavailable(); }

    @Override
    public List<InstalledMod> mods() {
        return ModList.get().getSortedMods().stream().map(mod -> describe(mod.getModInfo())).toList();
    }

    private static InstalledMod describe(IModInfo info) {
        Path path = info.getOwningFile().getFile().getFilePath();
        List<Dependency> dependencies = new ArrayList<>();
        for (IModInfo.ModVersion d : info.getDependencies()) {
            if (d.getSide() == IModInfo.DependencySide.SERVER) continue;
            Dependency.Kind kind = switch (d.getType()) {
                case REQUIRED -> Dependency.Kind.REQUIRED;
                case INCOMPATIBLE -> Dependency.Kind.INCOMPATIBLE;
                case DISCOURAGED -> null;
                case OPTIONAL -> Dependency.Kind.OPTIONAL;
            };
            if (kind == null) continue;
            var range = d.getVersionRange();
            dependencies.add(new Dependency(d.getModId(), kind, range.toString(),
                    version -> !range.hasRestrictions() || VersionSupportMatrix.testVersionSupportMatrix(range, d.getModId(), "mod", // takes mods for 1.21 too
                            (id, wanted) -> wanted.containsVersion(new DefaultArtifactVersion(version)))));
        }
        return new InstalledMod(info.getModId(), info.getDisplayName(), info.getVersion().toString(),
                path.getFileSystem() == FileSystems.getDefault() && Files.isRegularFile(path) ? path : null, dependencies);
    }

    @Override
    public LoadedMod running(String id) {
        ModContainer container = ModList.get().getModContainerById(id).orElseThrow();
        ModFile file = (ModFile) container.getModInfo().getOwningFile().getFile();
        Module module = Registrations.moduleOf(container);
        return new LoadedMod(file, container, module, module != null && module.getLayer() != NeoForgePlatform.class.getModule().getLayer());
    }

    // --- checks before touching anything ---

    private static List<Reason> blockersOf(ModFile file) {
        List<Reason> reasons = new ArrayList<>();
        if (file.getType() != IModFile.Type.MOD) reasons.add(Reason.of("library"));
        if (file.getModInfos().size() > 1) reasons.add(Reason.of("several_mods"));
        if (file.getModFileInfo().requiredLanguageLoaders().stream().anyMatch(spec -> !spec.languageName().equals("javafml"))) {
            reasons.add(Reason.of("language"));
        }
        if (!file.getMixinConfigs().isEmpty()) reasons.add(Reason.of("mixins"));
        if (!file.getAccessTransformers().isEmpty()) reasons.add(Reason.of("access_transformer"));
        if (!file.getCoreMods().isEmpty()) reasons.add(Reason.of("coremod"));
        if (file.getModInfos().stream().anyMatch(info -> info.getConfig().getConfigElement("enumExtensions").isPresent())) {
            reasons.add(Reason.of("enum_extension"));
        }
        return reasons;
    }

    @Override
    public List<Reason> blockersToRemove(LoadedMod mod) {
        if (PROTECTED.contains(mod.id())) return List.of(Reason.of("protected"));
        if (!(mod.container() instanceof FMLModContainer)) return List.of(Reason.of("language"));
        List<Reason> reasons = blockersOf(mod.file());
        if (mod.file().getDiscoveryAttributes().parent() != null) reasons.add(Reason.of("nested"));
        if (GameChecks.hasContent(mod.id(), mod.module())) reasons.add(Reason.of("content"));
        try {
            for (Class<?> event : EventListeners.listenedOn(mod.container().getEventBus())) {
                Reason reason = NeoForgeRules.reasonFor(event);
                if (reason != null) reasons.add(reason);
            }
            if (Registrations.replacesLayersOfOthers(mod)) reasons.add(Reason.of("hud_layers"));
        } catch (Throwable t) {
            LOGGER.error("Could not look at {}", mod.id(), t);
            reasons.add(Reason.of("failed", t.toString()));
        }
        String thread = GameChecks.threadOf(mod.module());
        if (thread != null) reasons.add(Reason.of("thread", thread));
        return reasons;
    }

    @Override
    public PreparedMod prepare(Path copy) throws Exception { return PreparedMod.read(copy); }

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

    private static void close(ModFile file, Module module) {
        forget(module);
        try {
            // Remembers the class loader of every jar ever opened.
            Map<?, ProtectionDomain> domains = Internals.get(Class.forName("cpw.mods.cl.ProtectionDomainHelper"), null, "pdCache");
            synchronized (domains) { domains.values().removeIf(domain -> domain.getClassLoader() == module.getClassLoader()); }
            file.getSecureJar().close();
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
        Registrations.removeLayers(mod.container(), tx);
        EventListeners.remove(mod.module(), tx);
        Registrations.removeConfigs(mod, tx);
        Registrations.removeFromList(mod, tx);
    }

    @Override
    public LoadedMod start(PreparedMod prepared, Transaction tx) throws Throwable {
        IModInfo info = prepared.file.getModInfos().getFirst();
        ModLoadingContext context = ModLoadingContext.get();
        ModContainer[] made = new ModContainer[1];
        try {
            tx.step(() -> {
                made[0] = info.getLoader().loadMod(info, prepared.file.getScanResult(), prepared.layer);
                context.setActiveContainer(made[0]);
                Internals.call(FMLModContainer.class, made[0], "constructMod");
                send(made[0], FMLConstructModEvent::new);
            }, () -> {
                EventListeners.remove(prepared.module, new Transaction());
                Registrations.untrackConfigs(info.getModId());
            });
            ModContainer container = made[0];
            for (Class<?> event : EventListeners.listenedOn(container.getEventBus())) {
                Reason reason = NeoForgeRules.reasonFor(event);
                if (reason != null) throw new NeedsRestartException(reason);
            }
            LoadedMod mod = new LoadedMod(prepared.file, container, prepared.module, true);
            // Same order as when the game starts.
            Registrations.addToList(mod, tx);
            Registrations.openConfigs(mod.id());
            Registrations.addKeys(container, tx);
            Registrations.addLayers(container, tx);
            send(container, FMLCommonSetupEvent::new);
            send(container, FMLClientSetupEvent::new);
            send(container, FMLLoadCompleteEvent::new);
            expectedListeners.put(container, EventListeners.count(prepared.module));
            return mod;
        } finally {
            context.setActiveContainer(null);
        }
    }

    private static <T extends Event & IModBusEvent> void send(ModContainer container, EventFactory<T> factory) {
        DeferredWorkQueue queue = new DeferredWorkQueue("HotSwap: " + container.getModId());
        ModLoadingContext.get().setActiveContainer(container);
        container.acceptEvent(factory.create(container, queue));
        queue.runTasks();
        ModLoadingContext.get().setActiveContainer(container);
    }

    @Override
    public void refresh() throws Throwable { ResourceReload.run(null); }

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
                if (config.getLoadedConfig() == null && (config.getType() != ModConfig.Type.SERVER || inWorld)) wrong.add("config " + config.getFileName());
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
            if (ModList.get().getSortedMods().contains(mod.container())) left.add("mod list");
            int listeners = EventListeners.count(mod.module());
            if (listeners > 0) left.add("listeners " + listeners);
            if (Registrations.packs().containsKey(mod.file())) left.add("resources");
            if (Registrations.hasLayers(mod.module())) left.add("HUD");
            if (Registrations.configsOf(mod.id()).stream().anyMatch(c -> Registrations.belongsTo(c, mod.container()))) left.add("config");
        });
        return left.isEmpty() ? List.of() : List.of(Reason.of("left_behind", String.join(", ", left)));
    }

    private static void checkResources(LoadedMod mod, PackType type, ResourceManager manager, List<String> wrong) throws Exception {
        String pack = "mod/" + mod.id();
        GameChecks.resources(mod.file().getSecureJar().getRootPath(), type, id -> {
            for (Resource resource : manager.getResourceStack(id)) if (resource.sourcePackId().equals(pack)) return resource.open();
            return null;
        }, wrong);
    }
}
