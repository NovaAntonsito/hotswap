package dev.novaantonsito.hotswap.game;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

/** The mods of Modrinth in cards, to install and update them, and a way to CurseForge in the browser. */
public final class DownloadsScreen extends HotSwapScreen {
    private static final int CARD_WIDTH = 190, CARD_HEIGHT = 64;
    /** Ticks without typing before asking Modrinth. */
    private static final int PATIENCE = 10;

    private final DownloadsClient downloads;
    private FlatButton all, news;
    private Scroll<Row> list;
    private List<DownloadsClient.Row> shown;
    private String asked;
    private int wait, perRow, cardWidth;
    private boolean updates;

    public DownloadsScreen(HotSwapClient hotswap, Screen parent) { this(hotswap, new View(parent)); }

    DownloadsScreen(HotSwapClient hotswap, View view) {
        super(Component.translatable("hotswap.tab.find"), hotswap, view, Tab.FIND);
        downloads = hotswap.downloads();
    }

    @Override
    void build() {
        all = choice("popular", LEFT, false);
        news = choice("news", all.getRight(), true);
        FlatButton curseForge = addRenderableWidget(FlatButton.fitting(font, FlatButton.Kind.PLAIN, Component.translatable("hotswap.download.curseforge"), 0, top(), BAR,
                () -> ConfirmLinkScreen.confirmLinkNow(this, downloads.curseForgePage(view.search.strip()))));
        curseForge.setX(width - LEFT - curseForge.getWidth());
        perRow = Math.max(1, (contentWidth() - 8 + GAP) / (CARD_WIDTH + GAP));
        cardWidth = (contentWidth() - 8 - (perRow - 1) * GAP) / perRow;
        int listTop = top() + BAR + GAP - 4;
        list = addRenderableWidget(new Scroll<>(this, LEFT, listTop, contentWidth(), bottom() - listTop, CARD_HEIGHT + GAP));
        shown = null;
        if (asked == null) ask();
    }

    private FlatButton choice(String key, int x, boolean wanted) {
        return addRenderableWidget(FlatButton.fitting(font, FlatButton.Kind.PLAIN, Component.translatable("hotswap.download." + key), x, top(), BAR, () -> {
            if (updates == wanted) return;
            updates = wanted;
            downloads.clearMessage();
            ask();
        }));
    }

    private void ask() {
        asked = view.search.strip();
        wait = 0;
        list.setScrollAmount(0);
        if (updates) downloads.searchUpdates();
        else downloads.search(asked);
    }

    @Override
    void searched() {
        wait = PATIENCE;
        updates = false; // typing looks for mods, wherever it starts
        downloads.clearMessage();
    }

    @Override
    void update() {
        if (wait > 0 && --wait == 0) ask();
        all.kind = updates ? FlatButton.Kind.PLAIN : FlatButton.Kind.STRONG;
        news.kind = updates ? FlatButton.Kind.STRONG : FlatButton.Kind.PLAIN;
        List<DownloadsClient.Row> now = downloads.rows();
        if (now != shown) {
            shown = now;
            List<Row> rows = new ArrayList<>();
            for (int i = 0; i < now.size(); i += perRow) rows.add(new Row(now.subList(i, Math.min(now.size(), i + perRow))));
            list.show(rows);
        }
        for (Row row : list.children()) row.cards.forEach(Card::update);
        if (!updates && wait == 0 && !now.isEmpty() && list.getScrollAmount() >= list.getMaxScroll()) downloads.searchMore(asked);
    }

    @Override
    Component message() { return downloads.message(); }

    @Override
    Component summary() { return Component.translatable(updates ? "hotswap.download.summary.updates" : "hotswap.download.summary", downloads.rows().size()); }

    @Override
    void draw(GuiGraphics graphics, int mouseX, int mouseY) {
        if (!list.children().isEmpty()) return;
        String key = downloads.isSearching() || wait > 0 ? "searching" : updates ? "up_to_date" : "none";
        Look.text(graphics, font, Component.translatable("hotswap.download." + key), LEFT + 4, top() + BAR + 14, Look.WHITE);
    }

    private void install(DownloadsClient.Row row) {
        downloads.plan(row.project(), plan -> {
            if (minecraft.screen == this) minecraft.setScreen(new DownloadConfirmScreen(hotswap, view, this, plan, backUp -> downloads.install(plan, backUp)));
        });
    }

    private final class Row extends ContainerObjectSelectionList.Entry<Row> {
        final List<Card> cards = new ArrayList<>();
        private final List<FlatButton> buttons = new ArrayList<>();

        Row(List<DownloadsClient.Row> mods) {
            for (DownloadsClient.Row mod : mods) {
                Card card = new Card(mod);
                cards.add(card);
                buttons.addAll(List.of(card.page, card.install));
            }
        }

        @Override
        public List<FlatButton> children() { return buttons; }

        @Override
        public List<FlatButton> narratables() { return buttons; }

        @Override
        public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
            for (int i = 0; i < cards.size(); i++) cards.get(i).render(graphics, left + i * (cardWidth + GAP), top, mouseX, mouseY, partialTick);
        }
    }

    private final class Card {
        final FlatButton page, install;
        private final DownloadsClient.Row row;
        private final List<FormattedCharSequence> description;

        Card(DownloadsClient.Row row) {
            this.row = row;
            page = button(FlatButton.Kind.PLAIN, "page", () -> ConfirmLinkScreen.confirmLinkNow(DownloadsScreen.this, "https://modrinth.com/mod/" + row.project().slug()));
            install = button(FlatButton.Kind.STRONG, row.update() == null ? "install" : "update", () -> install(row));
            List<FormattedCharSequence> lines = font.split(Component.literal(row.project().description()), cardWidth - 22);
            description = lines.size() <= 2 ? lines : List.of(lines.get(0), FormattedCharSequence.composite(lines.get(1), FormattedCharSequence.forward("...", Style.EMPTY)));
            update();
        }

        private FlatButton button(FlatButton.Kind kind, String key, Runnable press) {
            FlatButton button = FlatButton.fitting(font, kind, Component.translatable("hotswap.download." + key), 0, 0, 14, press);
            button.about = row.project().title();
            return button;
        }

        private boolean installed() { return row.update() == null && downloads.isInstalled(row.project()); }

        void update() {
            install.visible = !installed();
            install.active = canChange() && !downloads.isBusy();
        }

        private Component under() {
            if (row.update() != null) return Component.translatable("hotswap.download.change", row.update().installed().version().number(), row.update().version().number());
            return Component.translatable("hotswap.download.by", row.project().author(), String.format(Locale.ROOT, "%,d", row.project().downloads()).replace(',', '.'));
        }

        void render(GuiGraphics graphics, int x, int y, int mouseX, int mouseY, float partialTick) {
            boolean over = mouseX >= x && mouseX < x + cardWidth && mouseY >= y && mouseY < y + CARD_HEIGHT;
            Look.box(graphics, x, y, cardWidth, CARD_HEIGHT, Look.PANEL, over ? Look.EDGE : Look.LINE);
            ModsScreen.monogram(graphics, font, row.project().title(), x + 5, y + 5, 20);
            int room = cardWidth - 36;
            Look.text(graphics, font, Look.fit(font, Look.bold(row.project().title()), room), x + 30, y + 6, Look.WHITE);
            Look.text(graphics, font, Look.fit(font, under(), room), x + 30, y + 16, row.update() == null ? Look.DIM : Look.GREEN);
            for (int i = 0; i < description.size(); i++) graphics.drawString(font, description.get(i), x + 5, y + 29 + i * 8, Look.TEXT, false);
            int buttonY = y + CARD_HEIGHT - 18;
            if (installed()) {
                graphics.fill(x + 5, buttonY + 6, x + 9, buttonY + 10, Look.GREEN);
                Look.text(graphics, font, Component.translatable("hotswap.download.installed"), x + 12, buttonY + 4, Look.TEXT);
            }
            int right = x + cardWidth - 4;
            for (FlatButton button : List.of(install, page)) {
                if (!button.visible) continue;
                right -= button.getWidth();
                button.setPosition(right, buttonY);
                button.render(graphics, mouseX, mouseY, partialTick);
                right -= 3;
            }
        }
    }
}
