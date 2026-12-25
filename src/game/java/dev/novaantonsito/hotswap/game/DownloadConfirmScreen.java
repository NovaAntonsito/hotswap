package dev.novaantonsito.hotswap.game;

import dev.novaantonsito.hotswap.core.Experiment;
import dev.novaantonsito.hotswap.core.download.Downloads;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Shows everything that would be downloaded, before downloading anything. */
final class DownloadConfirmScreen extends HotSwapScreen {
    private static final int WIDTH = 300, MOST = 12;

    private final Screen before;
    private final Downloads.Plan plan;
    private final Consumer<Boolean> install;

    DownloadConfirmScreen(HotSwapClient hotswap, View view, Screen before, Downloads.Plan plan, Consumer<Boolean> install) {
        super(Component.translatable("hotswap.download.confirm", plan.items().getLast().project().title()), hotswap, view, null);
        this.before = before;
        this.plan = plan;
        this.install = install;
    }

    /** In the experimental mode the world may have to close, and nobody knows until the jar is here. */
    private boolean mayCloseWorld() { return Experiment.isOn() && minecraft.hasSingleplayerServer(); }

    private Component text() {
        String size = String.format(Locale.ROOT, "%.1f", Math.max(0.1, plan.size() / 1e6));
        Component text = Component.translatable("hotswap.download.confirm.text", size);
        return mayCloseWorld() ? text.copy().append(" ").append(Component.translatable("hotswap.download.confirm.closes_world")) : text;
    }

    private int textHeight() { return Math.max(18, font.wordWrapHeight(text(), WIDTH - 20)); }

    private int lines() { return Math.min(plan.items().size(), MOST); }

    private int buttons() { return minecraft.hasSingleplayerServer() ? 3 : 2; }

    private int boxHeight() { return 40 + textHeight() + lines() * 10 + buttons() * 22; }

    private int left() { return (width - WIDTH) / 2; }

    private int boxTop() { return (height - boxHeight()) / 2; }

    @Override
    void build() {
        int x = left() + 10, y = boxTop() + 36 + textHeight() + lines() * 10;
        if (!minecraft.hasSingleplayerServer()) {
            choice(FlatButton.Kind.STRONG, "confirm.yes", x, y, () -> go(false));
        } else {
            choice(FlatButton.Kind.STRONG, "yes_backup", x, y, () -> go(true));
            choice(FlatButton.Kind.OUTLINE, "no_backup", x, y += 22, () -> go(false));
        }
        button(FlatButton.Kind.PLAIN, "cancel", x, y + 22, WIDTH - 20, 18, this::onClose);
    }

    private void choice(FlatButton.Kind kind, String key, int x, int y, Runnable press) {
        addRenderableWidget(new FlatButton(font, kind, Component.translatable("hotswap.download." + key), x, y, WIDTH - 20, 18, press));
    }

    private void go(boolean backUp) {
        minecraft.setScreen(before);
        install.accept(backUp);
    }

    @Override
    Component summary() { return Component.empty(); }

    @Override
    void searched() {}

    @Override
    void draw(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = left() + 10, y = boxTop();
        Look.box(graphics, left(), y, WIDTH, boxHeight(), Look.PANEL, Look.LINE);
        Look.text(graphics, font, Look.fit(font, Look.bold(title), WIDTH - 20), x, y + 10, Look.AMBER);
        graphics.drawWordWrap(font, text(), x, y + 24, WIDTH - 20, Look.TEXT);
        List<Downloads.Item> items = plan.items().reversed(); // the one that was asked for first
        int count = items.size() <= MOST ? items.size() : MOST - 1;
        y += 30 + textHeight();
        for (Downloads.Item item : items.subList(0, count)) {
            Component version = Component.literal(item.version().number());
            int versionWidth = Math.min(font.width(version), 110);
            Look.text(graphics, font, Look.fit(font, version, 110), x + WIDTH - 20 - versionWidth, y, Look.DIM);
            Look.text(graphics, font, Look.fit(font, Look.bold(item.project().title()), WIDTH - 30 - versionWidth), x, y, Look.WHITE);
            y += 10;
        }
        if (count < items.size()) Look.text(graphics, font, Component.translatable("hotswap.download.confirm.more", items.size() - count), x, y, Look.DIM);
    }

    @Override
    public void onClose() { minecraft.setScreen(before); }
}
