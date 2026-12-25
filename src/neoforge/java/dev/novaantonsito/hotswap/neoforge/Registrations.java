package dev.novaantonsito.hotswap.neoforge;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import dev.novaantonsito.hotswap.core.Internals;
import dev.novaantonsito.hotswap.core.Transaction;
import dev.novaantonsito.hotswap.game.Keys;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.ConfigTracker;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.javafmlmod.FMLModContainer;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.GuiLayerManager;
import net.neoforged.neoforge.client.settings.KeyModifier;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.resource.ResourcePackLoader;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IModFile;
import org.slf4j.Logger;

/** The places, other than the event bus, where a mod leaves something of its own. All on the render thread. */
final class Registrations {
    private static final Logger LOGGER = LogUtils.getLogger();

    private Registrations() {}

    static Module moduleOf(ModContainer container) {
        if (!(container instanceof FMLModContainer)) return null;
        try {
            return Internals.get(FMLModContainer.class, container, "layer");
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    // --- list of mods and their resources ---

    static Map<IModFile, Pack.ResourcesSupplier> packs() throws Throwable {
        return Internals.get(ResourcePackLoader.class, null, "modResourcePacks");
    }

    private static void changeList(Transaction tx, Transaction.Action change) throws Throwable {
        ModList list = ModList.get();
        List<IModFileInfo> files = List.copyOf(list.getModFiles());
        List<IModInfo> infos = List.copyOf(list.getMods());
        Map<String, ModFileInfo> byId = Internals.get(ModList.class, list, "fileById");
        Map<String, ModFileInfo> byIdBefore = Map.copyOf(byId);
        List<ModContainer> containers = List.copyOf(Internals.<List<ModContainer>>get(ModList.class, list, "mods"));
        Map<IModFile, Pack.ResourcesSupplier> packsBefore = new LinkedHashMap<>(packs());
        tx.step(change, () -> {
            list.getModFiles().clear();
            list.getModFiles().addAll(files);
            list.getMods().clear();
            list.getMods().addAll(infos);
            byId.clear();
            byId.putAll(byIdBefore);
            setContainers(containers);
            packs().clear();
            packs().putAll(packsBefore);
        });
    }

    private static void setContainers(List<ModContainer> containers) throws Throwable {
        Internals.call(ModList.class, ModList.get(), "setLoadedMods", new ArrayList<>(containers));
        Internals.set(ModList.class, ModList.get(), "modFileScanData", null);
    }

    static void addToList(LoadedMod mod, Transaction tx) throws Throwable {
        changeList(tx, () -> {
            ModList list = ModList.get();
            ModFileInfo info = (ModFileInfo) mod.file().getModFileInfo();
            list.getModFiles().add(info);
            list.getMods().add(mod.container().getModInfo());
            Internals.<Map<String, ModFileInfo>>get(ModList.class, list, "fileById").put(mod.id(), info);
            List<ModContainer> containers = new ArrayList<>(Internals.<List<ModContainer>>get(ModList.class, list, "mods"));
            containers.add(mod.container());
            setContainers(containers);
            packs().put(mod.file(), ResourcePackLoader.createPackForMod(info));
        });
    }

    static void removeFromList(LoadedMod mod, Transaction tx) throws Throwable {
        changeList(tx, () -> {
            ModList list = ModList.get();
            list.getModFiles().remove(mod.file().getModFileInfo());
            list.getMods().remove(mod.container().getModInfo());
            Internals.<Map<String, ModFileInfo>>get(ModList.class, list, "fileById").remove(mod.id());
            List<ModContainer> containers = new ArrayList<>(Internals.<List<ModContainer>>get(ModList.class, list, "mods"));
            containers.remove(mod.container());
            setContainers(containers);
            packs().remove(mod.file());
        });
    }

    // --- keys ---

    private static final Keys.Modifiers MODIFIERS = new Keys.Modifiers() {
        @Override
        public String of(KeyMapping key) { return key.getKeyModifier().name(); }

        @Override
        public void set(KeyMapping key, String modifier, InputConstants.Key code) { key.setKeyModifierAndCode(KeyModifier.valueFromString(modifier), code); }
    };

    static void removeKeys(ModContainer container, Transaction tx) throws Throwable {
        Keys.remove(options -> container.getEventBus().post(new RegisterKeyMappingsEvent(options)), MODIFIERS, tx);
    }

    static void addKeys(ModContainer container, Transaction tx) throws Throwable {
        Keys.add(options -> container.getEventBus().post(new RegisterKeyMappingsEvent(options)), MODIFIERS, tx);
    }

    // --- layers of the HUD ---

    private static List<GuiLayerManager.NamedLayer> layers() throws Throwable {
        GuiLayerManager manager = Internals.get(Gui.class, Minecraft.getInstance().gui, "layerManager");
        return Internals.get(GuiLayerManager.class, manager, "layers");
    }

    private static void changeLayers(Transaction tx, Transaction.Action change) throws Throwable {
        List<GuiLayerManager.NamedLayer> before = List.copyOf(layers());
        tx.step(change, () -> {
            layers().clear();
            layers().addAll(before);
        });
    }

    static boolean replacesLayersOfOthers(LoadedMod mod) throws Throwable {
        return layers().stream().anyMatch(l -> l.layer().getClass().getModule() == mod.module() && !l.name().getNamespace().equals(mod.id()));
    }

    static boolean hasLayers(Module module) throws Throwable {
        return layers().stream().anyMatch(l -> l.layer().getClass().getModule() == module);
    }

    static void removeLayers(ModContainer container, Transaction tx) throws Throwable {
        Module module = moduleOf(container);
        List<GuiLayerManager.NamedLayer> own = layers().stream().filter(l -> l.layer().getClass().getModule() == module).toList();
        if (!own.isEmpty()) changeLayers(tx, () -> layers().removeAll(own));
    }

    static void addLayers(ModContainer container, Transaction tx) throws Throwable {
        changeLayers(tx, () -> {
            List<GuiLayerManager.NamedLayer> before = List.copyOf(layers());
            container.getEventBus().post(new RegisterGuiLayersEvent(layers()));
            if (!layers().containsAll(before)) throw new UnsupportedOperationException("wraps the HUD layers of others");
        });
    }

    // --- network messages and reload listeners, only in the experimental mode ---

    private static Map<ConnectionProtocol, Map<ResourceLocation, Object>> messages() throws Throwable {
        return Internals.get(NetworkRegistry.class, null, "PAYLOAD_REGISTRATIONS");
    }

    /** With no world open there is no connection, and the next one asks the registry what it may send. */
    static void addMessages(ModContainer container, RunningGraft graft, Transaction tx) throws Throwable {
        Map<ConnectionProtocol, Set<ResourceLocation>> before = new HashMap<>();
        messages().forEach((protocol, known) -> before.put(protocol, Set.copyOf(known.keySet())));
        tx.step(() -> {
            Internals.set(NetworkRegistry.class, null, "setup", false);
            try {
                container.acceptEvent(new RegisterPayloadHandlersEvent());
            } finally {
                Internals.set(NetworkRegistry.class, null, "setup", true);
            }
            messages().forEach((protocol, now) -> now.forEach((id, message) -> {
                if (!before.getOrDefault(protocol, Set.of()).contains(id)) graft.messages.computeIfAbsent(protocol, p -> new HashMap<>()).put(id, message);
            }));
        }, () -> messages().forEach((protocol, now) -> now.keySet().retainAll(before.getOrDefault(protocol, Set.of()))));
    }

    static void removeMessages(RunningGraft graft, Transaction tx) throws Throwable {
        tx.step(() -> {
            for (var own : graft.messages.entrySet()) messages().get(own.getKey()).keySet().removeAll(own.getValue().keySet());
        }, () -> {
            for (var own : graft.messages.entrySet()) messages().get(own.getKey()).putAll(own.getValue());
        });
    }

    /** A new version registers the same names, so what counts is whose each one is. */
    static boolean hasMessages(RunningGraft graft) throws Throwable {
        for (var own : graft.messages.entrySet()) {
            Map<ResourceLocation, Object> now = messages().get(own.getKey());
            for (var message : own.getValue().entrySet()) if (now.get(message.getKey()) == message.getValue()) return true;
        }
        return false;
    }

    private static List<PreparableReloadListener> reloadListeners() throws Throwable {
        return Internals.get(ReloadableResourceManager.class, Minecraft.getInstance().getResourceManager(), "listeners");
    }

    static void addReloadListeners(ModContainer container, RunningGraft graft, Transaction tx) throws Throwable {
        List<PreparableReloadListener> before = List.copyOf(reloadListeners());
        tx.step(() -> {
            container.acceptEvent(new RegisterClientReloadListenersEvent((ReloadableResourceManager) Minecraft.getInstance().getResourceManager()));
            List<PreparableReloadListener> now = reloadListeners();
            graft.reloadListeners.addAll(now.subList(before.size(), now.size()));
        }, () -> {
            reloadListeners().clear();
            reloadListeners().addAll(before);
        });
    }

    static void removeReloadListeners(RunningGraft graft, Transaction tx) throws Throwable {
        List<PreparableReloadListener> before = List.copyOf(reloadListeners());
        tx.step(() -> reloadListeners().removeAll(graft.reloadListeners), () -> {
            reloadListeners().clear();
            reloadListeners().addAll(before);
        });
    }

    static boolean hasReloadListeners(RunningGraft graft) throws Throwable { return !Collections.disjoint(reloadListeners(), graft.reloadListeners); }

    // --- configs ---

    private static final LevelResource SERVER_CONFIGS = new LevelResource("serverconfig");

    static List<ModConfig> configsOf(String modId) throws Throwable {
        Map<String, List<ModConfig>> byMod = Internals.get(ConfigTracker.class, ConfigTracker.INSTANCE, "configsByMod");
        return List.copyOf(byMod.getOrDefault(modId, List.of()));
    }

    static boolean belongsTo(ModConfig config, ModContainer container) {
        try {
            return Internals.get(ModConfig.class, config, "container") == container;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private static void untrack(ModConfig config) throws Throwable {
        try {
            Internals.call(ConfigTracker.class, null, "unloadConfig", config);
        } catch (Throwable t) {
            // The file is already closed when the mod is told, and a mod that leaves has no say in it.
            LOGGER.warn("{} did not expect to lose its config", config.getModId(), t);
        }
        Internals.<Map<ModConfig.Type, Set<ModConfig>>>get(ConfigTracker.class, ConfigTracker.INSTANCE, "configSets").get(config.getType()).remove(config);
        Internals.<Map<String, ModConfig>>get(ConfigTracker.class, ConfigTracker.INSTANCE, "fileMap").remove(config.getFileName(), config);
        Map<String, List<ModConfig>> byMod = Internals.get(ConfigTracker.class, ConfigTracker.INSTANCE, "configsByMod");
        List<ModConfig> own = byMod.get(config.getModId());
        if (own != null) {
            own.remove(config);
            if (own.isEmpty()) byMod.remove(config.getModId());
        }
    }

    static void untrackConfigs(String modId) throws Throwable {
        for (ModConfig config : configsOf(modId)) untrack(config);
    }

    static void removeConfigs(LoadedMod mod, Transaction tx) throws Throwable {
        List<ModConfig> configs = configsOf(mod.id());
        if (configs.isEmpty()) return;
        tx.step(() -> untrackConfigs(mod.id()), () -> {
            for (ModConfig config : configs) {
                if (!configsOf(mod.id()).contains(config)) Internals.call(ConfigTracker.class, ConfigTracker.INSTANCE, "trackConfig", config);
                if (config.getLoadedConfig() == null) open(config);
            }
        });
    }

    /** Reads the files of a mod that just registered its configs, as NeoForge does at startup. */
    static void openConfigs(String modId) throws Throwable {
        for (ModConfig config : configsOf(modId)) if (config.getType() != ModConfig.Type.STARTUP) open(config);
    }

    private static void open(ModConfig config) throws Throwable {
        Path folder = FMLPaths.CONFIGDIR.get();
        Path override = null;
        if (config.getType() == ModConfig.Type.SERVER) {
            MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
            if (server == null) return; // read when a world opens
            override = server.getWorldPath(SERVER_CONFIGS);
        }
        // The file watcher keeps the context class loader; it must not be the one of a mod.
        Thread thread = Thread.currentThread();
        ClassLoader context = thread.getContextClassLoader();
        thread.setContextClassLoader(Registrations.class.getClassLoader());
        try {
            Internals.call(ConfigTracker.class, null, "openConfig", config, folder, override);
        } finally {
            thread.setContextClassLoader(context);
        }
    }
}
