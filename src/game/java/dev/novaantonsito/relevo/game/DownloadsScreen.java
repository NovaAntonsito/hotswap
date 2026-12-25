package dev.novaantonsito.relevo.game;

import dev.novaantonsito.relevo.core.Reason;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Finds mods on Modrinth, installs and updates them, and opens CurseForge in the browser. */
public final class DownloadsScreen extends Screen {
    private static final int ROW = 36;
    private static final int DETAIL_LINES = 4;
    /** Ticks without typing before asking Modrinth. */
    private static final int PATIENCE = 10;

    private final RelevoClient relevo;
    private final DownloadsClient downloads;
    private final Screen parent;
    private List<DownloadsClient.Row> shown = List.of();
    private ModList list;
    private EditBox search;
    private Button install, page, updates;
    private String asked;
    private int wait;
    private boolean showUpdates;

    public DownloadsScreen(RelevoClient relevo, Screen parent) {
        super(Component.translatable("relevo.download.title"));
        this.relevo = relevo;
        this.downloads = relevo.downloads();
        this.parent = parent;
    }

    @Override
    protected void init() {
        int detailTop = height - 34 - DETAIL_LINES * font.lineHeight;
        list = addRenderableWidget(new ModList(minecraft, width, detailTop - 50, 46));
        int searchWidth = Math.min(300, width - 40);
        search = addRenderableWidget(new EditBox(font, (width - searchWidth) / 2, 23, searchWidth, 18, search, Component.translatable("relevo.download.search")));
        search.setHint(Component.translatable("relevo.download.search").withStyle(ChatFormatting.DARK_GRAY));
        search.setMaxLength(100);
        search.setResponder(text -> wait = PATIENCE);
        search.visible = !showUpdates;
        int buttonWidth = Math.min(100, (width - 32) / 5);
        int x = (width - buttonWidth * 5 - 16) / 2;
        int y = height - 26;
        install = addRenderableWidget(button("install", x, y, buttonWidth, b -> pressInstall()));
        page = addRenderableWidget(button("page", x += buttonWidth + 4, y, buttonWidth,
                b -> ConfirmLinkScreen.confirmLinkNow(this, "https://modrinth.com/mod/" + selected().project().slug())));
        addRenderableWidget(button("curseforge", x += buttonWidth + 4, y, buttonWidth,
                b -> ConfirmLinkScreen.confirmLinkNow(this, downloads.curseForgePage(curseForgeText()))));
        updates = addRenderableWidget(button(showUpdates ? "back" : "news", x += buttonWidth + 4, y, buttonWidth, b -> toggleUpdates()));
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).bounds(x + buttonWidth + 4, y, buttonWidth, 20).build());
        shown = List.of();
        if (asked == null) ask();
        if (!showUpdates) setInitialFocus(search);
        refresh();
    }

    private static Button button(String key, int x, int y, int width, Button.OnPress press) {
        return Button.builder(Component.translatable("relevo.download." + key), press).bounds(x, y, width, 20).build();
    }

    private DownloadsClient.Row selected() { return list.getSelected() == null ? null : list.getSelected().row; }

    /** What the player typed or, with nothing typed, the chosen mod. */
    private String curseForgeText() {
        String text = search.getValue().strip();
        return !text.isEmpty() || selected() == null ? text : selected().project().title();
    }

    private void ask() {
        asked = search.getValue().strip();
        wait = 0;
        if (showUpdates) downloads.searchUpdates();
        else downloads.search(asked);
    }

    private void toggleUpdates() {
        showUpdates = !showUpdates;
        downloads.clearMessage();
        asked = null;
        rebuildWidgets();
    }

    private void pressInstall() {
        downloads.plan(selected().project(), plan -> {
            if (minecraft.screen == this) minecraft.setScreen(new DownloadConfirmScreen(this, plan, backUp -> downloads.install(plan, backUp)));
        });
    }

    @Override
    public void tick() {
        if (wait > 0 && --wait == 0 && !showUpdates && !search.getValue().strip().equals(asked)) ask();
        refresh();
        if (!showUpdates && list.isAtEnd()) downloads.searchMore(asked);
    }

    private void refresh() {
        List<DownloadsClient.Row> now = downloads.rows();
        if (now != shown) {
            shown = now;
            list.show(now);
        }
        DownloadsClient.Row row = selected();
        boolean update = row != null && row.update() != null;
        install.setMessage(Component.translatable(update ? "relevo.download.update" : "relevo.download.install"));
        install.active = row != null && (update || !downloads.isInstalled(row.project())) && !downloads.isBusy() && !relevo.isBusy() && relevo.unavailable() == null;
        page.active = row != null;
        updates.active = !downloads.isBusy();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, showUpdates ? Component.translatable("relevo.download.updates") : title, width / 2, 8, 0xFFFFFF);
        if (shown.isEmpty()) {
            Component text = Component.translatable(downloads.isSearching() ? "relevo.download.searching" : showUpdates ? "relevo.download.up_to_date" : "relevo.download.none");
            graphics.drawCenteredString(font, text, width / 2, 60, 0xAAAAAA);
        }
        int y = height - 30 - DETAIL_LINES * font.lineHeight;
        List<FormattedCharSequence> lines = font.split(detail(), width - 20);
        for (int i = 0; i < Math.min(lines.size(), DETAIL_LINES); i++, y += font.lineHeight) graphics.drawString(font, lines.get(i), 10, y, 0xFFFFFF);
    }

    private Component detail() {
        Reason unavailable = relevo.unavailable();
        if (unavailable != null) return RelevoClient.text(unavailable).copy().withStyle(ChatFormatting.GOLD);
        if (!downloads.message().getString().isEmpty()) return downloads.message();
        return Component.translatable("relevo.download.select").withStyle(ChatFormatting.GRAY);
    }

    @Override
    public void onClose() { minecraft.setScreen(parent); }

    private final class ModList extends ObjectSelectionList<ModList.Line> {
        ModList(Minecraft minecraft, int width, int height, int y) { super(minecraft, width, height, y, ROW); }

        void show(List<DownloadsClient.Row> rows) {
            double scroll = getScrollAmount();
            String chosen = getSelected() == null ? null : getSelected().row.project().id();
            clearEntries();
            setSelected(null);
            for (DownloadsClient.Row row : rows) {
                Line line = new Line(row);
                addEntry(line);
                if (row.project().id().equals(chosen)) setSelected(line);
            }
            setScrollAmount(scroll);
        }

        boolean isAtEnd() { return getItemCount() > 0 && getScrollAmount() >= getMaxScroll(); }

        @Override
        public int getRowWidth() { return Math.min(400, width - 40); }

        @Override
        protected int getScrollbarPosition() { return getRowRight() + 8; }

        final class Line extends ObjectSelectionList.Entry<Line> {
            final DownloadsClient.Row row;

            Line(DownloadsClient.Row row) { this.row = row; }

            @Override
            public Component getNarration() { return Component.translatable("narrator.select", row.project().title()); }

            private Component under() {
                if (row.update() == null) return Component.translatable("relevo.download.by", row.project().author(), String.format(Locale.ROOT, "%,d", row.project().downloads()).replace(',', '.'));
                return Component.translatable("relevo.download.change", row.update().installed().version().number(), row.update().version().number());
            }

            @Override
            public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
                int room = width - 12;
                if (row.update() == null && downloads.isInstalled(row.project())) {
                    Component state = Component.translatable("relevo.download.installed").withStyle(ChatFormatting.GREEN);
                    graphics.drawString(font, state, left + width - font.width(state) - 8, top + 1, 0xFFFFFF);
                    room -= font.width(state) + 8;
                }
                graphics.drawString(font, font.plainSubstrByWidth(row.project().title(), room), left + 4, top + 1, 0xFFFFFF);
                graphics.drawString(font, font.plainSubstrByWidth(under().getString(), width - 12), left + 4, top + 11, 0x55FFFF);
                graphics.drawString(font, font.plainSubstrByWidth(row.project().description(), width - 12), left + 4, top + 21, 0x808080);
            }
        }
    }
}
