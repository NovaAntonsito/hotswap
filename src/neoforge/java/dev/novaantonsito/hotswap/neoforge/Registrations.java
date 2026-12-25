package dev.novaantonsito.hotswap.neoforge;

import com.mojang.blaze3d.platform.InputConstants;
import dev.novaantonsito.hotswap.core.Transaction;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.Gui;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.config.ConfigTracker;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.javafmlmod.FMLModContainer;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.GuiLayerManager;
import net.neoforged.neoforge.client.settings.KeyModifier;
import net.neoforged.neoforge.resource.ResourcePackLoader;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IModFile;

/** The places, other than the event bus, where a mod leaves something of its own. All on the render thread. */
final class Registrations {
    /** Keys chosen by the player, kept while their mod is off. */
    private static final Map<String, String> CHOSEN_KEYS = new HashMap<>();

    private static final Path OPTIONS = FMLPaths.GAMEDIR.get().resolve("options.txt");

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

    private static Map<String, KeyMapping> allKeys() throws Throwable { return Internals.get(KeyMapping.class, null, "ALL"); }

    /**
     * Asks the mod again which keys it adds, since nothing says who a key belongs to. The mod may
     * answer with new objects and keep those, so the answer is what must go back if the change is undone.
     */
    private static Map<String, KeyMapping> askForKeys(ModContainer container) throws Throwable {
        Options options = Minecraft.getInstance().options;
        KeyMapping[] before = options.keyMappings;
        Map<String, KeyMapping> all = new HashMap<>(allKeys());
        try {
            options.keyMappings = new KeyMapping[0];
            container.getEventBus().post(new RegisterKeyMappingsEvent(options));
            Map<String, KeyMapping> keys = new HashMap<>();
            for (KeyMapping key : options.keyMappings) keys.put(key.getName(), key);
            return keys;
        } finally {
            options.keyMappings = before;
            setAllKeys(all);
        }
    }

    private static void setAllKeys(Map<String, KeyMapping> keys) throws Throwable {
        allKeys().clear();
        allKeys().putAll(keys);
        KeyMapping.resetMapping();
    }

    static void removeKeys(ModContainer container, Transaction tx) throws Throwable {
        Map<String, KeyMapping> own = askForKeys(container);
        if (own.isEmpty()) return;
        Options options = Minecraft.getInstance().options;
        KeyMapping[] before = options.keyMappings.clone();
        for (int i = 0; i < before.length; i++) {
            KeyMapping current = own.get(before[i].getName());
            if (current == null) continue;
            CHOSEN_KEYS.put(current.getName(), before[i].saveString() + ":" + before[i].getKeyModifier());
            if (current != before[i]) current.setKeyModifierAndCode(before[i].getKeyModifier(), before[i].getKey());
            before[i] = current;
        }
        Map<String, KeyMapping> all = new HashMap<>(allKeys());
        all.putAll(own);
        tx.step(() -> {
            options.keyMappings = Arrays.stream(before).filter(key -> !own.containsKey(key.getName())).toArray(KeyMapping[]::new);
            allKeys().keySet().removeAll(own.keySet());
            KeyMapping.resetMapping();
        }, () -> {
            options.keyMappings = before;
            setAllKeys(all);
            CHOSEN_KEYS.keySet().removeAll(own.keySet());
        });
    }

    static void addKeys(ModContainer container, Transaction tx) throws Throwable {
        Options options = Minecraft.getInstance().options;
        KeyMapping[] before = options.keyMappings;
        Map<String, KeyMapping> all = new HashMap<>(allKeys());
        Map<String, String> chosen = Map.copyOf(CHOSEN_KEYS);
        tx.step(() -> {
            container.getEventBus().post(new RegisterKeyMappingsEvent(options));
            if (options.keyMappings.length == before.length) return;
            Map<String, String> saved = savedKeys();
            for (int i = before.length; i < options.keyMappings.length; i++) {
                KeyMapping key = options.keyMappings[i];
                String fromThisSession = CHOSEN_KEYS.remove(key.getName());
                String choice = fromThisSession != null ? fromThisSession : saved.get(key.getName());
                if (choice == null) continue;
                String[] parts = choice.split(":");
                key.setKeyModifierAndCode(parts.length > 1 ? KeyModifier.valueFromString(parts[1]) : KeyModifier.NONE, InputConstants.getKey(parts[0]));
            }
            KeyMapping.resetMapping();
        }, () -> {
            options.keyMappings = before;
            setAllKeys(all);
            CHOSEN_KEYS.clear();
            CHOSEN_KEYS.putAll(chosen);
        });
    }

    /** The game saves only the keys of running mods, so the ones of mods left off are added when it closes. */
    static void saveKeysOfModsLeftOff() throws IOException {
        Map<String, String> saved = savedKeys();
        StringBuilder lines = new StringBuilder();
        CHOSEN_KEYS.forEach((name, key) -> {
            if (!saved.containsKey(name)) lines.append("key_").append(name).append(':').append(key).append(System.lineSeparator());
        });
        if (!lines.isEmpty()) Files.writeString(OPTIONS, lines, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static Map<String, String> savedKeys() throws IOException {
        Map<String, String> keys = new HashMap<>();
        if (!Files.exists(OPTIONS)) return keys;
        for (String line : Files.readAllLines(OPTIONS)) {
            int split = line.indexOf(':');
            if (line.startsWith("key_") && split > 0) keys.put(line.substring(4, split), line.substring(split + 1));
        }
        return keys;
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
        Internals.call(ConfigTracker.class, null, "unloadConfig", config);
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
                if (configsOf(mod.id()).contains(config)) continue;
                Internals.call(ConfigTracker.class, ConfigTracker.INSTANCE, "trackConfig", config);
                open(config);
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
