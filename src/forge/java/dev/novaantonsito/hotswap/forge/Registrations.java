package dev.novaantonsito.hotswap.forge;

import com.mojang.blaze3d.platform.InputConstants;
import dev.novaantonsito.hotswap.core.Internals;
import dev.novaantonsito.hotswap.core.Transaction;
import dev.novaantonsito.hotswap.game.Keys;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.settings.KeyModifier;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.config.ConfigTracker;
import net.minecraftforge.fml.config.IConfigEvent;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLModContainer;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.loading.moddiscovery.ModFileInfo;
import net.minecraftforge.forgespi.language.IModFileInfo;
import net.minecraftforge.forgespi.language.IModInfo;
import net.minecraftforge.server.ServerLifecycleHooks;

/** The places, other than the event bus and the HUD, where a mod leaves something of its own. All on the render thread. */
final class Registrations {
    /** The modules of the mods HotSwap started; the ones of the others are in the game's own layer. */
    private static final Map<ModContainer, Module> LIVE = new ConcurrentHashMap<>();

    private Registrations() {}

    static void isLive(ModContainer container, Module module) { LIVE.put(container, module); }

    static void forget(Module module) { LIVE.values().remove(module); }

    static Module moduleOf(ModContainer container) {
        Module live = LIVE.get(container);
        return live != null ? live : Registrations.class.getModule().getLayer().findModule(container.getModInfo().getOwningFile().moduleName()).orElse(null);
    }

    /** Null for the mods that only have resources and for the game. */
    static IEventBus busOf(ModContainer container) { return container instanceof FMLModContainer mod ? mod.getEventBus() : null; }

    // --- list of mods, where the game also looks for their resources ---

    static List<ModContainer> containers() {
        List<ModContainer> containers = new ArrayList<>();
        ModList.get().forEachModInOrder(containers::add);
        return containers;
    }

    private static Map<String, ModFileInfo> filesById() throws Throwable { return Internals.get(ModList.class, ModList.get(), "fileById"); }

    private static List<ModContainer> unsorted() throws Throwable { return Internals.get(ModList.class, ModList.get(), "mods"); }

    private static void changeList(Transaction tx, Transaction.Action change) throws Throwable {
        ModList list = ModList.get();
        List<IModFileInfo> files = List.copyOf(list.getModFiles());
        List<IModInfo> infos = List.copyOf(list.getMods());
        Map<String, ModFileInfo> byId = Map.copyOf(filesById());
        List<ModContainer> containers = List.copyOf(unsorted());
        tx.step(change, () -> {
            list.getModFiles().clear();
            list.getModFiles().addAll(files);
            list.getMods().clear();
            list.getMods().addAll(infos);
            filesById().clear();
            filesById().putAll(byId);
            setContainers(containers);
        });
    }

    private static void setContainers(List<ModContainer> containers) throws Throwable {
        Internals.call(ModList.class, ModList.get(), "setLoadedMods", new ArrayList<>(containers));
        Internals.set(ModList.class, ModList.get(), "modFileScanData", null);
    }

    static void addToList(LoadedMod mod, Transaction tx) throws Throwable {
        changeList(tx, () -> {
            ModFileInfo info = (ModFileInfo) mod.file().getModFileInfo();
            ModList.get().getModFiles().add(info);
            ModList.get().getMods().add(mod.container().getModInfo());
            filesById().put(mod.id(), info);
            List<ModContainer> containers = new ArrayList<>(unsorted());
            containers.add(mod.container());
            setContainers(containers);
        });
    }

    static void removeFromList(LoadedMod mod, Transaction tx) throws Throwable {
        changeList(tx, () -> {
            ModList.get().getModFiles().remove(mod.file().getModFileInfo());
            ModList.get().getMods().remove(mod.container().getModInfo());
            filesById().remove(mod.id());
            List<ModContainer> containers = new ArrayList<>(unsorted());
            containers.remove(mod.container());
            setContainers(containers);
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
        IEventBus bus = busOf(container);
        if (bus != null) Keys.remove(options -> bus.post(new RegisterKeyMappingsEvent(options)), MODIFIERS, tx);
    }

    static void addKeys(ModContainer container, Transaction tx) throws Throwable {
        IEventBus bus = busOf(container);
        if (bus != null) Keys.add(options -> bus.post(new RegisterKeyMappingsEvent(options)), MODIFIERS, tx);
    }

    // --- configs ---

    private static Map<ModConfig.Type, Set<ModConfig>> configs() { return ConfigTracker.INSTANCE.configSets(); }

    static List<ModConfig> configsOf(String modId) {
        List<ModConfig> own = new ArrayList<>();
        for (Set<ModConfig> set : configs().values()) {
            synchronized (set) { for (ModConfig config : set) if (config.getModId().equals(modId)) own.add(config); }
        }
        return own;
    }

    static boolean belongsTo(ModConfig config, ModContainer container) {
        try {
            return Internals.get(ModConfig.class, config, "container") == container;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Null for the config of a world when none is open. */
    private static Path folderOf(ModConfig config) throws Throwable {
        if (config.getType() != ModConfig.Type.SERVER) return FMLPaths.CONFIGDIR.get();
        MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
        return server == null ? null : Internals.call(ServerLifecycleHooks.class, null, "getServerConfigPath", server);
    }

    /** Forge's own way of closing one writes it to disk first, over what the player may have just edited. */
    private static void close(ModConfig config) throws Throwable {
        if (config.getConfigData() == null) return;
        Path folder = folderOf(config);
        if (folder != null) config.getHandler().unload(folder, config);
        IConfigEvent event = IConfigEvent.unloading(config);
        if (event != null) Internals.call(ModConfig.class, config, "fireEvent", event);
        Internals.call(ModConfig.class, config, "setConfigData", (Object) null);
    }

    static void untrackConfigs(String modId) throws Throwable {
        for (ModConfig config : configsOf(modId)) {
            close(config);
            configs().get(config.getType()).remove(config);
            ConfigTracker.INSTANCE.fileMap().remove(config.getFileName(), config);
        }
        Internals.<Map<String, ?>>get(ConfigTracker.class, ConfigTracker.INSTANCE, "configsByMod").remove(modId);
    }

    static void removeConfigs(LoadedMod mod, Transaction tx) throws Throwable {
        List<ModConfig> configs = configsOf(mod.id());
        if (configs.isEmpty()) return;
        tx.step(() -> untrackConfigs(mod.id()), () -> {
            for (ModConfig config : configs) {
                if (!configsOf(mod.id()).contains(config)) Internals.call(ConfigTracker.class, ConfigTracker.INSTANCE, "trackConfig", config);
                if (config.getConfigData() == null) open(config);
            }
        });
    }

    /** Reads the files of a mod that just registered its configs, as Forge does at startup. */
    static void openConfigs(String modId) throws Throwable { for (ModConfig config : configsOf(modId)) open(config); }

    private static void open(ModConfig config) throws Throwable {
        Path folder = folderOf(config);
        if (folder == null) return; // read when a world opens
        // The file watcher keeps the context class loader; it must not be the one of a mod.
        Thread thread = Thread.currentThread();
        ClassLoader context = thread.getContextClassLoader();
        thread.setContextClassLoader(Registrations.class.getClassLoader());
        try {
            Internals.call(ConfigTracker.class, null, "openConfig", config, folder);
        } finally {
            thread.setContextClassLoader(context);
        }
    }
}
