package dev.novaantonsito.hotswap.neoforge;

import com.mojang.logging.LogUtils;
import dev.novaantonsito.hotswap.core.Dependency;
import dev.novaantonsito.hotswap.core.DependencyCheck;
import dev.novaantonsito.hotswap.core.Experiment;
import dev.novaantonsito.hotswap.core.InstalledMod;
import dev.novaantonsito.hotswap.core.Internals;
import dev.novaantonsito.hotswap.core.JarInspector;
import dev.novaantonsito.hotswap.core.JarRules;
import dev.novaantonsito.hotswap.core.NeedsRestartException;
import dev.novaantonsito.hotswap.core.Platform;
import dev.novaantonsito.hotswap.core.Reason;
import dev.novaantonsito.hotswap.core.Transaction;
import dev.novaantonsito.hotswap.game.GameChecks;
import dev.novaantonsito.hotswap.game.GamePause;
import dev.novaantonsito.hotswap.game.HotSwap;
import dev.novaantonsito.hotswap.game.ResourceReload;
import dev.novaantonsito.hotswap.game.WorldExit;
import dev.novaantonsito.hotswap.neoforge.graft.Graft;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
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

    private final JarInspector inspector;
    /** Mods of the experimental mode, with the ones that came inside them. */
    private final Map<String, LoadedMod> grafts = new ConcurrentHashMap<>();
    /** How many game listeners each mod left after starting, to compare with later. */
    private final Map<ModContainer, Integer> expectedListeners = new WeakHashMap<>();

    NeoForgePlatform(JarRules rules) { inspector = new JarInspector(rules); }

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
        LoadedMod graft = grafts.get(id);
        if (graft != null && graft.container() == container) return graft;
        ModFile file = (ModFile) container.getModInfo().getOwningFile().getFile();
        Module module = Registrations.moduleOf(container);
        return new LoadedMod(file, container, module, module != null && module.getLayer() != NeoForgePlatform.class.getModule().getLayer(), null);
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
        if (mod.graft() != null) return blockersToRemoveGraft(mod);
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
        // A mod that was here at startup got its mixins the usual way, and those cannot be told apart anymore.
        if (Experiment.isOn() && reasons.remove(Reason.of("mixins"))) reasons.add(Reason.of("mixins_at_startup"));
        return reasons;
    }

    private static List<Reason> blockersToRemoveGraft(LoadedMod mod) {
        if (mod.insideAnother()) return List.of(Reason.of("nested"));
        List<Reason> reasons = new ArrayList<>();
        List<String> ids = mod.graft().mods.stream().map(LoadedMod::id).toList();
        try {
            for (LoadedMod each : mod.graft().mods) {
                if (GameChecks.hasContent(each.id(), each.module())) reasons.add(Reason.of("content"));
                for (Class<?> event : EventListeners.listenedOn(each.container().getEventBus())) {
                    Reason reason = NeoForgeRules.reasonForGraft(event);
                    if (reason != null) reasons.add(reason);
                }
                if (Registrations.replacesLayersOfOthers(each)) reasons.add(Reason.of("hud_layers"));
                if (each.insideAnother()) {
                    List<InstalledMod> others = ModList.get().getSortedMods().stream().filter(m -> !ids.contains(m.getModId()) || m == each.container()).map(m -> describe(m.getModInfo())).toList();
                    for (InstalledMod user : DependencyCheck.usersOf(each.id(), others)) reasons.add(Reason.of("used_by", user.name()));
                }
            }
        } catch (Throwable t) {
            LOGGER.error("Could not look at {}", mod.id(), t);
            reasons.add(Reason.of("failed", t.toString()));
        }
        for (Module module : mod.graft().modules()) {
            String thread = GameChecks.threadOf(module);
            if (thread != null) reasons.add(Reason.of("thread", thread));
        }
        return reasons.stream().distinct().toList();
    }

    /** Only a mod that needs the experimental mode gets it, so the others work as always. */
    @Override
    public PreparedMod prepare(Path copy, List<Reason> found) throws Exception {
        PreparedMod plain = PreparedMod.read(copy);
        if (!Experiment.isOn() || (found.isEmpty() && blockersOf(plain.file).isEmpty())) return plain;
        discard(plain);
        return PreparedMod.readWithMixins(copy);
    }

    @Override
    public List<Reason> stillStopping(PreparedMod prepared, List<Reason> found) {
        return prepared.graft == null ? found : NeoForgeRules.withoutLifted(found);
    }

    @Override
    public List<Reason> stillStoppingRemoval(LoadedMod mod, List<Reason> found) {
        return mod.graft() == null ? found : NeoForgeRules.withoutLifted(found);
    }

    @Override
    public boolean closesWorldToStart(PreparedMod prepared) { return prepared.graft != null; }

    @Override
    public boolean closesWorldToRemove(LoadedMod mod) { return mod.graft() != null; }

    @Override
    public void closeWorld() throws Throwable { WorldExit.run(); }

    @Override
    public InstalledMod describe(PreparedMod prepared) { return describe(prepared.file.getModInfos().getFirst()); }

    @Override
    public List<Reason> blockersToStart(PreparedMod prepared) {
        List<Reason> reasons = prepared.graft == null ? blockersOf(prepared.file) : blockersOfGraft(prepared.graft);
        if (PROTECTED.contains(prepared.file.getModInfos().getFirst().getModId())) reasons.add(Reason.of("protected"));
        return reasons;
    }

    private List<Reason> blockersOfGraft(Graft graft) {
        List<Reason> reasons = new ArrayList<>();
        for (ModFile file : graft.files()) {
            List<Reason> own = blockersOf(file);
            if (file != graft.files().getFirst()) own.remove(Reason.of("library"));
            reasons.addAll(NeoForgeRules.withoutLifted(own));
        }
        for (Path jar : graft.inside()) {
            try {
                List<Reason> found = new ArrayList<>(inspector.inspect(jar));
                found.remove(Reason.of("not_a_mod")); // a library without an entry of its own
                reasons.addAll(NeoForgeRules.withoutLifted(found));
            } catch (IOException e) {
                LOGGER.error("Cannot read {}", jar, e);
                reasons.add(Reason.of("unreadable", jar.getFileName().toString()));
            }
        }
        return reasons;
    }

    @Override
    public void discard(PreparedMod prepared) {
        if (prepared.graft != null) close(prepared.graft);
        else close(prepared.file, prepared.module);
    }

    @Override
    public void release(LoadedMod mod) {
        if (mod.graft() != null) {
            close(mod.graft().code);
        } else if (mod.live()) {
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
            forgetDomains(module.getClassLoader());
            file.getSecureJar().close();
        } catch (Throwable t) {
            LOGGER.warn("Could not free the memory of {}", module, t);
        }
    }

    private static void close(Graft graft) {
        graft.modules().forEach(NeoForgePlatform::forget);
        try {
            forgetDomains(graft.loader());
        } catch (Throwable t) {
            LOGGER.warn("Could not free the memory of {}", graft.files(), t);
        }
        graft.close();
    }

    /** The loader remembers the class loader of every jar ever opened. */
    private static void forgetDomains(ClassLoader loader) throws Throwable {
        Map<?, ProtectionDomain> domains = Internals.get(Class.forName("cpw.mods.cl.ProtectionDomainHelper"), null, "pdCache");
        synchronized (domains) { domains.values().removeIf(domain -> domain.getClassLoader() == loader); }
    }

    // --- changes ---

    @Override
    public void whilePaused(Transaction.Action action) throws Throwable { GamePause.run(action); }

    @Override
    public void remove(LoadedMod mod, Transaction tx) throws Throwable {
        if (mod.graft() != null) {
            removeGraft(mod.graft(), tx);
            return;
        }
        Registrations.removeKeys(mod.container(), tx);
        Registrations.removeLayers(mod.container(), tx);
        EventListeners.remove(mod.module(), tx);
        Registrations.removeConfigs(mod, tx);
        Registrations.removeFromList(mod, tx);
    }

    private void removeGraft(RunningGraft graft, Transaction tx) throws Throwable {
        for (LoadedMod mod : graft.mods.reversed()) {
            Registrations.removeKeys(mod.container(), tx);
            Registrations.removeLayers(mod.container(), tx);
        }
        for (Module module : graft.modules()) EventListeners.remove(module, tx);
        Registrations.removeReloadListeners(graft, tx);
        Registrations.removeMessages(graft, tx);
        for (LoadedMod mod : graft.mods.reversed()) {
            Registrations.removeConfigs(mod, tx);
            Registrations.removeFromList(mod, tx);
        }
        tx.step(graft.code::undo, graft.code::apply);
        tx.step(() -> graft.mods.forEach(mod -> grafts.remove(mod.id(), mod)), () -> graft.mods.forEach(mod -> grafts.put(mod.id(), mod)));
    }

    /** The mixins go first and everything happens before the game moves again, so no tick sees half a mod. */
    private LoadedMod startGraft(Graft code, Transaction tx) throws Throwable {
        RunningGraft graft = new RunningGraft(code);
        ModLoadingContext context = ModLoadingContext.get();
        Thread thread = Thread.currentThread();
        ClassLoader loader = thread.getContextClassLoader();
        tx.step(code::apply, code::undo);
        try {
            thread.setContextClassLoader(code.loader());
            for (ModFile file : code.files()) {
                if (file.getType() != IModFile.Type.MOD) continue;
                IModInfo info = file.getModInfos().getFirst();
                Module module = code.layer().findModule(file.getModFileInfo().moduleName()).orElseThrow();
                ModContainer container = info.getLoader().loadMod(info, file.getScanResult(), code.layer());
                LoadedMod mod = new LoadedMod(file, container, module, true, graft);
                tx.step(() -> {
                    graft.mods.add(mod);
                    grafts.put(mod.id(), mod);
                }, () -> grafts.remove(mod.id(), mod));
                // As when the game starts, a mod finds itself in the list from its constructor.
                Registrations.addToList(mod, tx);
                tx.step(() -> {
                    context.setActiveContainer(container);
                    Internals.call(FMLModContainer.class, container, "constructMod");
                    send(container, FMLConstructModEvent::new);
                }, () -> {
                    for (Module each : graft.modules()) EventListeners.remove(each, new Transaction());
                    Registrations.untrackConfigs(mod.id());
                });
            }
            for (LoadedMod mod : graft.mods) {
                for (Class<?> event : EventListeners.listenedOn(mod.container().getEventBus())) {
                    Reason reason = NeoForgeRules.reasonForGraft(event);
                    if (reason != null) throw new NeedsRestartException(reason);
                }
                if (GameChecks.hasContent(mod.id(), mod.module())) throw new NeedsRestartException(Reason.of("content"));
            }
            for (LoadedMod mod : graft.mods) {
                ModContainer container = mod.container();
                context.setActiveContainer(container);
                Registrations.openConfigs(mod.id());
                Registrations.addMessages(container, graft, tx);
                Registrations.addKeys(container, tx);
                Registrations.addLayers(container, tx);
                Registrations.addReloadListeners(container, graft, tx);
                send(container, FMLCommonSetupEvent::new);
                send(container, FMLClientSetupEvent::new);
                send(container, FMLLoadCompleteEvent::new);
            }
            expectedListeners.put(graft.main().container(), listeners(graft));
            return graft.main();
        } finally {
            context.setActiveContainer(null);
            thread.setContextClassLoader(loader);
        }
    }

    private static int listeners(RunningGraft graft) throws Throwable {
        int count = 0;
        for (Module module : graft.modules()) count += EventListeners.count(module);
        return count;
    }

    private static int listeners(LoadedMod mod) throws Throwable { return mod.graft() == null ? EventListeners.count(mod.module()) : listeners(mod.graft()); }

    @Override
    public LoadedMod start(PreparedMod prepared, Transaction tx) throws Throwable {
        if (prepared.graft != null) return startGraft(prepared.graft, tx);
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
            LoadedMod mod = new LoadedMod(prepared.file, container, prepared.module, true, null);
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
            int listeners = listeners(mod);
            if (expected != null && listeners != expected) wrong.add("listeners " + listeners + "/" + expected);
            for (LoadedMod each : mod.graft() == null ? List.of(mod) : mod.graft().mods) checkFiles(each, wrong);
            if (mod.graft() != null) mod.graft().code.wrong(true).forEach(type -> wrong.add("mixins of " + type));
        });
        return wrong.isEmpty() ? List.of() : List.of(Reason.of("not_verified", String.join(", ", wrong)));
    }

    @Override
    public List<Reason> verifyGone(LoadedMod mod) throws Throwable {
        List<String> left = new ArrayList<>();
        GamePause.run(() -> {
            if (ModList.get().getSortedMods().contains(mod.container())) left.add("mod list");
            int listeners = listeners(mod);
            if (listeners > 0) left.add("listeners " + listeners);
            for (LoadedMod each : mod.graft() == null ? List.of(mod) : mod.graft().mods) {
                if (Registrations.packs().containsKey(each.file())) left.add("resources");
                if (Registrations.hasLayers(each.module())) left.add("HUD");
                if (Registrations.configsOf(each.id()).stream().anyMatch(c -> Registrations.belongsTo(c, each.container()))) left.add("config");
            }
            if (mod.graft() == null) return;
            if (Registrations.hasMessages(mod.graft())) left.add("network");
            if (Registrations.hasReloadListeners(mod.graft())) left.add("reload listeners");
            mod.graft().code.wrong(false).forEach(type -> left.add("mixins of " + type));
        });
        return left.isEmpty() ? List.of() : List.of(Reason.of("left_behind", String.join(", ", left)));
    }

    private static void checkFiles(LoadedMod mod, List<String> wrong) throws Throwable {
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        for (ModConfig config : Registrations.configsOf(mod.id())) {
            if (config.getLoadedConfig() == null && (config.getType() != ModConfig.Type.SERVER || server != null)) wrong.add("config " + config.getFileName());
        }
        checkResources(mod, PackType.CLIENT_RESOURCES, Minecraft.getInstance().getResourceManager(), wrong);
        if (server != null) checkResources(mod, PackType.SERVER_DATA, server.getResourceManager(), wrong);
    }

    private static void checkResources(LoadedMod mod, PackType type, ResourceManager manager, List<String> wrong) throws Exception {
        String pack = "mod/" + mod.id();
        GameChecks.resources(mod.file().getSecureJar().getRootPath(), type, id -> {
            for (Resource resource : manager.getResourceStack(id)) if (resource.sourcePackId().equals(pack)) return resource.open();
            return null;
        }, wrong);
    }
}
