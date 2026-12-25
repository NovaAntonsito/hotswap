package dev.novaantonsito.hotswap.game;

import com.mojang.logging.LogUtils;
import dev.novaantonsito.hotswap.core.Experiment;
import java.io.IOException;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

/** Says what the experimental mode does and turns it on or off for the next start. */
final class ExperimentScreen extends HotSwapScreen {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int WIDTH = 300;

    private final Screen before;
    private boolean wanted = Experiment.wanted();

    ExperimentScreen(HotSwapClient hotswap, View view, Screen before) {
        super(Component.translatable("hotswap.experiment.title"), hotswap, view, null);
        this.before = before;
    }

    private static Component text() { return Component.translatable("hotswap.experiment.text"); }

    private Component state() {
        if (Experiment.state() == Experiment.State.FAILED && wanted) return Component.translatable("hotswap.experiment.failed").withColor(Look.RED);
        if (Experiment.isOn() != wanted) return Component.translatable(wanted ? "hotswap.experiment.on_next" : "hotswap.experiment.off_next").withColor(Look.AMBER);
        return Component.translatable(wanted ? "hotswap.experiment.on" : "hotswap.experiment.off").withColor(wanted ? Look.GREEN : Look.TEXT);
    }

    private int height(Component text) { return font.wordWrapHeight(text, WIDTH - 20); }

    private int boxHeight() { return 84 + height(text()) + height(state()); }

    private int boxTop() { return (height - boxHeight()) / 2; }

    @Override
    void build() {
        int x = (width - WIDTH) / 2 + 10, y = boxTop() + boxHeight() - 50;
        button(wanted ? FlatButton.Kind.OUTLINE : FlatButton.Kind.STRONG, wanted ? "experiment_off" : "experiment_on", x, y, WIDTH - 20, 18, this::change);
        button(FlatButton.Kind.PLAIN, "list", x, y + 22, WIDTH - 20, 18, this::onClose);
    }

    private void change() {
        try {
            Experiment.want(!wanted);
            wanted = !wanted;
        } catch (IOException e) {
            LOGGER.error("The setting could not be saved", e);
        }
        rebuildWidgets();
    }

    @Override
    Component summary() { return Component.empty(); }

    @Override
    void searched() {}

    @Override
    void draw(GuiGraphics graphics, int mouseX, int mouseY) {
        int x = (width - WIDTH) / 2, y = boxTop();
        Look.box(graphics, x, y, WIDTH, boxHeight(), Look.PANEL, Look.LINE);
        Look.text(graphics, font, Look.bold(title), x + 10, y + 10, Look.AMBER);
        graphics.drawWordWrap(font, text(), x + 10, y + 24, WIDTH - 20, Look.TEXT);
        graphics.drawWordWrap(font, state(), x + 10, y + 30 + height(text()), WIDTH - 20, Look.TEXT);
    }

    @Override
    public void onClose() { minecraft.setScreen(before); }
}
