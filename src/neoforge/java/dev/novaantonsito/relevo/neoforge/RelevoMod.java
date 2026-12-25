package dev.novaantonsito.relevo.neoforge;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import dev.novaantonsito.relevo.core.JarCopies;
import dev.novaantonsito.relevo.core.JarInspector;
import dev.novaantonsito.relevo.core.ModManager;
import dev.novaantonsito.relevo.core.download.Downloads;
import dev.novaantonsito.relevo.core.download.Modrinth;
import dev.novaantonsito.relevo.game.DownloadsClient;
import dev.novaantonsito.relevo.game.DownloadsScreen;
import dev.novaantonsito.relevo.game.ModsScreen;
import dev.novaantonsito.relevo.game.RelevoClient;
import dev.novaantonsito.relevo.game.WorldBackup;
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

/** Client only: on a dedicated server Relevo does nothing at all. */
@Mod(value = RelevoMod.ID, dist = Dist.CLIENT)
public final class RelevoMod {
    static final String ID = "relevo";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final KeyMapping OPEN = new KeyMapping("key.relevo.open", InputConstants.KEY_F7, "key.categories.relevo");
    private static RelevoClient client;
    private static ModManager<LoadedMod, PreparedMod> manager;

    public RelevoMod(IEventBus modBus) {
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(OPEN));
        modBus.addListener((FMLLoadCompleteEvent event) -> event.enqueueWork(RelevoMod::start));
    }

    private static void start() {
        try {
            Path gameFolder = FMLPaths.GAMEDIR.get();
            NeoForgePlatform platform = new NeoForgePlatform();
            manager = new ModManager<>(platform, new JarInspector(new NeoForgeRules()), new JarCopies(gameFolder.resolve(".relevo")), LOGGER::error);
            client = new RelevoClient(manager, platform::unavailable, () -> {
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
            LOGGER.error("Relevo cannot use its folder, so it stays off", e);
            return;
        }
        client.watchFolder();
        try {
            String version = ModList.get().getModContainerById(ID).orElseThrow().getModInfo().getVersion().toString();
            Modrinth modrinth = new Modrinth(Modrinth.API, Modrinth.FILES, "Relevo/" + version + " (Minecraft mod)", "neoforge", SharedConstants.getCurrentVersion().getName());
            client.downloads(new DownloadsClient(client, new Downloads(modrinth, manager, client.folder(), FMLPaths.GAMEDIR.get().resolve(".relevo"),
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
            event.addListener(Button.builder(Component.translatable("relevo.title"), b -> open(screen)).bounds(4, 4, 80, 20).build());
            if (client.downloads() == null) return;
            event.addListener(Button.builder(Component.translatable("relevo.download.open"), b -> Minecraft.getInstance().setScreen(new DownloadsScreen(client, screen)))
                    .bounds(4, 28, 80, 20).build());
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

    public static RelevoClient client() { return client; }

    public static ModManager<?, ?> manager() { return manager; }
}
