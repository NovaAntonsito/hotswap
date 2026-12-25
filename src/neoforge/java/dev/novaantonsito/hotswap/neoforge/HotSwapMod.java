package dev.novaantonsito.hotswap.neoforge;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import dev.novaantonsito.hotswap.core.JarCopies;
import dev.novaantonsito.hotswap.core.JarInspector;
import dev.novaantonsito.hotswap.core.ModManager;
import dev.novaantonsito.hotswap.core.download.Downloads;
import dev.novaantonsito.hotswap.core.download.Modrinth;
import dev.novaantonsito.hotswap.game.DownloadsClient;
import dev.novaantonsito.hotswap.game.ModsScreen;
import dev.novaantonsito.hotswap.game.HotSwapClient;
import dev.novaantonsito.hotswap.game.WorldBackup;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Function;
import net.minecraft.SharedConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import org.slf4j.Logger;

/** Client only: on a dedicated server HotSwap does nothing at all. */
@Mod(value = HotSwapMod.ID, dist = Dist.CLIENT)
public final class HotSwapMod {
    static final String ID = "hotswap";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final KeyMapping OPEN = new KeyMapping("key.hotswap.open", InputConstants.KEY_F7, "key.categories.hotswap");
    private static HotSwapClient client;
    private static ModManager<LoadedMod, PreparedMod> manager;

    public HotSwapMod(IEventBus modBus) {
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(OPEN));
        modBus.addListener((FMLLoadCompleteEvent event) -> event.enqueueWork(HotSwapMod::start));
    }

    private static void start() {
        try {
            Path gameFolder = FMLPaths.GAMEDIR.get();
            NeoForgePlatform platform = new NeoForgePlatform();
            manager = new ModManager<>(platform, new JarInspector(new NeoForgeRules()), new JarCopies(gameFolder.resolve(".hotswap")), LOGGER::error);
            client = new HotSwapClient(manager, platform::unavailable, () -> {
                MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
                try {
                    return WorldBackup.make(Internals.get(MinecraftServer.class, server, "storageSource"));
                } catch (Exception | Error e) {
                    throw e;
                } catch (Throwable t) {
                    throw new IllegalStateException(t);
                }
            }, FMLPaths.MODSDIR.get(), fonts());
        } catch (IOException e) {
            LOGGER.error("HotSwap cannot use its folder, so it stays off", e);
            return;
        }
        client.watchFolder();
        try {
            String version = ModList.get().getModContainerById(ID).orElseThrow().getModInfo().getVersion().toString();
            Modrinth modrinth = new Modrinth(Modrinth.API, Modrinth.FILES, "HotSwap/" + version + " (Minecraft mod)", "neoforge", SharedConstants.getCurrentVersion().getName());
            client.downloads(new DownloadsClient(client, new Downloads(modrinth, manager, client.folder(), FMLPaths.GAMEDIR.get().resolve(".hotswap"),
                    new NeoForgeRules().metadataPath(), client::arrived, LOGGER::warn), DownloadsClient.CURSEFORGE_NEOFORGE));
        } catch (IOException e) {
            LOGGER.error("Mods cannot be downloaded", e);
        }
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> {
            while (OPEN.consumeClick()) open(null);
        });
        NeoForge.EVENT_BUS.addListener((ScreenEvent.Init.Post event) -> {
            Screen screen = event.getScreen();
            if (!(screen instanceof TitleScreen) && !(screen instanceof PauseScreen pause && pause.showsPauseMenu())) return;
            event.addListener(Button.builder(Component.translatable("hotswap.title"), b -> open(screen)).bounds(4, 4, 80, 20).build());
        });
        NeoForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> {
            try {
                Registrations.saveKeysOfModsLeftOff();
            } catch (IOException e) {
                LOGGER.warn("The keys of the mods left off go back to their defaults", e);
            }
        });
    }

    /** The screens use letters of their own, and the game only hands out the ones already in use. */
    private static Function<ResourceLocation, FontSet> fonts() {
        try {
            return Internals.get(Font.class, Minecraft.getInstance().font, "fonts");
        } catch (Throwable t) {
            LOGGER.warn("The screens will use the game's letters", t);
            return null;
        }
    }

    private static void open(Screen parent) { Minecraft.getInstance().setScreen(new ModsScreen(client, parent)); }

    public static HotSwapClient client() { return client; }

    public static ModManager<?, ?> manager() { return manager; }
}
