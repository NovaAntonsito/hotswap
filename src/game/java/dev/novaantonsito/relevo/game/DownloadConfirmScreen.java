package dev.novaantonsito.relevo.game;

import dev.novaantonsito.relevo.core.download.Downloads;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Shows everything that would be downloaded, before downloading anything. */
final class DownloadConfirmScreen extends Screen {
    private final Screen parent;
    private final Downloads.Plan plan;
    private final Consumer<Boolean> install;
    private Checkbox backUp;

    DownloadConfirmScreen(Screen parent, Downloads.Plan plan, Consumer<Boolean> install) {
        super(Component.translatable("relevo.download.confirm", plan.items().getLast().project().title()));
        this.parent = parent;
        this.plan = plan;
        this.install = install;
    }

    @Override
    protected void init() {
        if (minecraft.level != null) {
            Component text = Component.translatable("relevo.download.confirm.backup");
            backUp = addRenderableWidget(Checkbox.builder(text, font).pos((width - font.width(text) - 24) / 2, height - 54).selected(backUp == null || backUp.selected()).build());
        }
        addRenderableWidget(Button.builder(Component.translatable("relevo.download.confirm.yes"), b -> {
            minecraft.setScreen(parent);
            install.accept(backUp != null && backUp.selected());
        }).bounds(width / 2 - 154, height - 28, 150, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose()).bounds(width / 2 + 4, height - 28, 150, 20).build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 16, 0xFFFFFF);
        String size = String.format(Locale.ROOT, "%.1f", Math.max(0.1, plan.size() / 1e6));
        int y = 32;
        for (var line : font.split(Component.translatable("relevo.download.confirm.text", size), Math.min(width - 40, 400))) {
            graphics.drawCenteredString(font, line, width / 2, y, 0xAAAAAA);
            y += font.lineHeight;
        }
        y += 8;
        List<Downloads.Item> items = plan.items().reversed(); // the one that was asked for first
        int room = Math.max(1, (height - 64 - y) / 12);
        int count = items.size() <= room ? items.size() : room - 1;
        for (Downloads.Item item : items.subList(0, count)) {
            graphics.drawCenteredString(font, Component.translatable("relevo.download.confirm.item", item.project().title(), item.version().number()), width / 2, y, 0xFFFFFF);
            y += 12;
        }
        if (count < items.size()) graphics.drawCenteredString(font, Component.translatable("relevo.download.confirm.more", items.size() - count), width / 2, y, 0xFFFFFF);
    }

    @Override
    public void onClose() { minecraft.setScreen(parent); }
}
