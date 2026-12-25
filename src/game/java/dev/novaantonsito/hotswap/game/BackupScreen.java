package dev.novaantonsito.hotswap.game;

import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Offers a copy of the world before a change, and says when the world is going to close. */
final class BackupScreen extends HotSwapScreen {
    private static final int WIDTH = 260;

    private final Screen before;
    private final Component text;
    private final Consumer<Boolean> change;

    /** {@code last} is the world to copy when none is open, or null. */
    BackupScreen(HotSwapClient hotswap, View view, Screen before, boolean closesWorld, String last, Consumer<Boolean> change) {
        super(Component.translatable("hotswap.backup.title"), hotswap, view, null);
        this.before = before;
        this.change = change;
        text = last != null ? Component.translatable("hotswap.backup.last", last) : Component.translatable(closesWorld ? "hotswap.backup.closes_world" : "hotswap.backup.text");
    }

    private int textHeight() { return font.wordWrapHeight(text, WIDTH - 20); }

    private int boxHeight() { return 106 + textHeight(); }

    @Override
    void build() {
        int x = (width - WIDTH) / 2 + 10, y = (height - boxHeight()) / 2 + 34 + textHeight();
        button(FlatButton.Kind.STRONG, "backup", x, y, WIDTH - 20, 18, () -> go(true));
        button(FlatButton.Kind.OUTLINE, "no_backup", x, y + 22, WIDTH - 20, 18, () -> go(false));
        button(FlatButton.Kind.PLAIN, "cancel", x, y + 44, WIDTH - 20, 18, this::onClose);
    }

    private void go(boolean backUp) {
        minecraft.setScreen(before);
        change.accept(backUp);
    }

    @Override
    Component summary() { return Component.empty(); }

    @Override
    void searched() {}

    @Override
    void draw(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = (width - WIDTH) / 2, y = (height - boxHeight()) / 2;
        Look.box(graphics, x, y, WIDTH, boxHeight(), Look.PANEL, Look.LINE);
        Look.text(graphics, font, Look.bold(title), x + 10, y + 10, Look.AMBER);
        graphics.drawWordWrap(font, text, x + 10, y + 24, WIDTH - 20, Look.TEXT);
    }

    @Override
    public void onClose() { minecraft.setScreen(before); }
}
