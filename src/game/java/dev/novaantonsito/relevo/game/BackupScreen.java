package dev.novaantonsito.relevo.game;

import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineLabel;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Offers a copy of the open world before a change. */
final class BackupScreen extends Screen {
    private final Screen parent;
    private final Consumer<Boolean> change;
    private MultiLineLabel text = MultiLineLabel.EMPTY;

    BackupScreen(Screen parent, Consumer<Boolean> change) {
        super(Component.translatable("relevo.backup.title"));
        this.parent = parent;
        this.change = change;
    }

    @Override
    protected void init() {
        text = MultiLineLabel.create(font, Component.translatable("relevo.backup.text"), Math.min(width - 40, 360));
        int x = width / 2 - 110;
        int y = height / 2;
        addRenderableWidget(Button.builder(Component.translatable("relevo.backup.yes"), b -> go(true)).bounds(x, y, 220, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("relevo.backup.no"), b -> go(false)).bounds(x, y + 24, 220, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose()).bounds(x, y + 48, 220, 20).build());
    }

    private void go(boolean backUp) {
        minecraft.setScreen(parent);
        change.accept(backUp);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, height / 2 - 60, 0xFFFFFF);
        text.renderCentered(graphics, width / 2, height / 2 - 42);
    }

    @Override
    public void onClose() { minecraft.setScreen(parent); }
}
