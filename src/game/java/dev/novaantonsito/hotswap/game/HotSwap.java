package dev.novaantonsito.hotswap.game;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import dev.novaantonsito.hotswap.core.Internals;
import dev.novaantonsito.hotswap.core.JarCopies;
import dev.novaantonsito.hotswap.core.JarInspector;
import dev.novaantonsito.hotswap.core.JarRules;
import dev.novaantonsito.hotswap.core.ModManager;
import dev.novaantonsito.hotswap.core.Platform;
import dev.novaantonsito.hotswap.core.download.Downloads;
import dev.novaantonsito.hotswap.core.download.Modrinth;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.SharedConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.SpriteIconButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;

/** HotSwap itself, once a loader gives it a platform. */
public final class HotSwap {
    public static final String ID = "hotswap";
    public static final KeyMapping OPEN = new KeyMapping("key.hotswap.open", InputConstants.KEY_F7, "key.categories.hotswap");
    private static final int SIZE = 20, GAP = 4;
    private static final Logger LOGGER = LogUtils.getLogger();
    private static HotSwapClient client;
    private static ModManager<?, ?> manager;

    /** How download sites call this loader. */
    public record Loader(String modrinth, int curseForge) {}

    private HotSwap() {}

    /** False when HotSwap cannot work at all, so it should add nothing to the game. */
    public static <R, P> boolean start(Platform<R, P> platform, JarRules rules, Path modsFolder, String version, Loader loader) {
        Path gameFolder = Minecraft.getInstance().gameDirectory.toPath().toAbsolutePath().normalize();
        try {
            manager = new ModManager<>(platform, new JarInspector(rules), new JarCopies(gameFolder.resolve(".hotswap")), LOGGER::error);
            client = new HotSwapClient(manager, platform::unavailable, HotSwap::copyWorld, modsFolder, fonts());
        } catch (IOException e) {
            LOGGER.error("HotSwap cannot use its folder, so it stays off", e);
            return false;
        }
        client.watchFolder();
        try {
            Modrinth modrinth = new Modrinth(Modrinth.API, Modrinth.FILES, "HotSwap/" + version + " (Minecraft mod)", loader.modrinth, SharedConstants.getCurrentVersion().getName());
            client.downloads(new DownloadsClient(client, new Downloads(modrinth, manager, client.folder(), gameFolder.resolve(".hotswap"),
                    rules.metadataPath(), client::arrived, LOGGER::warn), loader.curseForge));
        } catch (IOException e) {
            LOGGER.error("Mods cannot be downloaded", e);
        }
        return true;
    }

    private static Path copyWorld() throws Exception {
        if (Minecraft.getInstance().getSingleplayerServer() == null) return WorldBackup.makeOfLast();
        try {
            return WorldBackup.make(Internals.get(MinecraftServer.class, Minecraft.getInstance().getSingleplayerServer(), "storageSource"));
        } catch (Exception | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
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

    public static void onTick() {
        while (OPEN.consumeClick()) open(null);
    }

    public static void onScreen(Screen screen, Consumer<Button> add) {
        if (!(screen instanceof TitleScreen) && !(screen instanceof PauseScreen pause && pause.showsPauseMenu())) return;
        Component title = Component.translatable("hotswap.title");
        Button button = SpriteIconButton.builder(title, b -> open(screen), true).width(SIZE).sprite(ResourceLocation.fromNamespaceAndPath(ID, "open"), 16, 16).build();
        button.setTooltip(Tooltip.create(title));
        place(screen, button);
        add.accept(button);
    }

    /** To the right of the loader's Mods button, after whatever is already in its row. In a corner if a mod took that button away. */
    private static void place(Screen screen, Button button) {
        List<AbstractWidget> widgets = screen.children().stream().filter(AbstractWidget.class::isInstance).map(AbstractWidget.class::cast).filter(w -> w.visible).toList();
        AbstractWidget mods = widgets.stream().filter(w -> w.getMessage().getContents() instanceof TranslatableContents text && text.getKey().equals("fml.menu.mods"))
                .findFirst().orElse(null);
        button.setPosition(GAP, GAP);
        if (mods == null) return;
        int x = mods.getRight() + GAP;
        for (AbstractWidget w : widgets.stream().sorted(Comparator.comparingInt(AbstractWidget::getX)).toList()) {
            boolean sameRow = w.getY() < mods.getY() + SIZE && w.getBottom() > mods.getY();
            if (sameRow && w.getX() < x + SIZE && w.getRight() > x - GAP) x = w.getRight() + GAP;
        }
        if (x + SIZE <= screen.width) button.setPosition(x, mods.getY());
    }

    public static void onClose() {
        try {
            Keys.saveOfModsLeftOff();
        } catch (IOException e) {
            LOGGER.warn("The keys of the mods left off go back to their defaults", e);
        }
    }

    static void open(Screen parent) { Minecraft.getInstance().setScreen(new ModsScreen(client, parent)); }

    public static HotSwapClient client() { return client; }

    public static ModManager<?, ?> manager() { return manager; }
}
