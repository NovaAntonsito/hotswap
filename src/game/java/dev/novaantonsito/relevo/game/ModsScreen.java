package dev.novaantonsito.relevo.game;

import dev.novaantonsito.relevo.core.ModManager;
import dev.novaantonsito.relevo.core.ModState;
import dev.novaantonsito.relevo.core.Reason;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

/** Every mod in a card, with buttons to turn it on and off and to load it again. */
public final class ModsScreen extends RelevoScreen {
    enum Filter { ALL, FREE, RESTART, OFF }

    private static final int CARD_WIDTH = 145, CARD_HEIGHT = 64;

    private final Map<Filter, FlatButton> filters = new HashMap<>();
    /** Whether each mod comes inside another one, which takes a look at every mod to know. */
    private final Map<String, Boolean> nested = new HashMap<>();
    private FlatButton libraries;
    private Scroll<Row> list;
    private List<ModManager.Entry> shown;
    private int perRow, cardWidth, free, checked, total;

    public ModsScreen(RelevoClient relevo, Screen parent) { this(relevo, new View(parent)); }

    ModsScreen(RelevoClient relevo, View view) { super(Component.translatable("relevo.title"), relevo, view, Tab.MODS); }

    @Override
    void build() {
        int x = LEFT;
        for (Filter filter : Filter.values()) {
            Component text = Component.translatable("relevo.filter." + filter.name().toLowerCase(Locale.ROOT));
            FlatButton button = addRenderableWidget(FlatButton.fitting(font, FlatButton.Kind.PLAIN, text, x, top(), BAR, () -> view.filter = filter));
            filters.put(filter, button);
            x = button.getRight();
        }
        int folderWidth = font.width(Component.translatable("relevo.button.folder")) + 14;
        button(FlatButton.Kind.PLAIN, "folder", width - LEFT - folderWidth, top(), folderWidth, BAR, () -> Util.getPlatform().openPath(relevo.folder()));
        int librariesWidth = Math.max(font.width(Component.translatable("relevo.button.hide_libraries")), font.width(Component.translatable("relevo.button.show_libraries"))) + 14;
        libraries = button(FlatButton.Kind.PLAIN, "hide_libraries", width - LEFT - folderWidth - GAP - librariesWidth, top(), librariesWidth, BAR,
                () -> view.libraries = !view.libraries);
        libraries.visible = libraries.getX() > x; // a narrow window has no room for it

        perRow = Math.max(1, (contentWidth() - 8 + GAP) / (CARD_WIDTH + GAP));
        cardWidth = (contentWidth() - 8 - (perRow - 1) * GAP) / perRow;
        int listTop = top() + BAR + GAP - 4;
        list = addRenderableWidget(new Scroll<>(this, LEFT, listTop, contentWidth(), bottom() - listTop, CARD_HEIGHT + GAP));
        shown = null;
    }

    @Override
    void searched() { list.setScrollAmount(0); }

    @Override
    void update() {
        filters.forEach((filter, button) -> button.kind = filter == view.filter ? FlatButton.Kind.STRONG : FlatButton.Kind.PLAIN);
        libraries.setMessage(Component.translatable(view.libraries ? "relevo.button.hide_libraries" : "relevo.button.show_libraries"));
        // Halfway through a change a mod may be nowhere for a moment.
        if (shown == null || !relevo.isBusy()) refresh();
        for (Row row : list.children()) row.cards.forEach(Card::update);
    }

    private void refresh() {
        List<ModManager.Entry> mods = relevo.mods();
        total = mods.size();
        free = checked = 0;
        List<ModManager.Entry> now = new ArrayList<>();
        String wanted = view.search.strip().toLowerCase(Locale.ROOT);
        for (ModManager.Entry mod : mods) {
            List<Reason> blockers = mod.state() == ModState.ACTIVE ? relevo.blockers(mod.id()) : mod.reasons();
            if (blockers != null) checked++;
            boolean live = mod.state() == ModState.OFF || (mod.state() == ModState.ACTIVE && blockers != null && blockers.isEmpty());
            if (live) free++;
            boolean fits = switch (view.filter) {
                case ALL -> true;
                case FREE -> live;
                case RESTART -> !live && blockers != null;
                case OFF -> mod.state() == ModState.OFF;
            };
            if (fits && (view.libraries || !isNested(mod)) && matches(mod, blockers, wanted)) now.add(mod);
        }
        now.sort(Comparator.comparing(ModManager.Entry::name, String.CASE_INSENSITIVE_ORDER).thenComparing(ModManager.Entry::id));
        if (now.equals(shown)) return;
        double scroll = shown == null ? view.scroll : list.getScrollAmount();
        shown = now;
        show(now);
        list.setScrollAmount(scroll);
    }

    private void show(List<ModManager.Entry> mods) {
        String focusedId = null;
        int focusedButton = 0;
        if (list.getFocused() instanceof Row row) {
            for (Card card : row.cards) {
                int index = card.buttons.indexOf(row.getFocused());
                if (index >= 0) { focusedId = card.mod.id(); focusedButton = index; }
            }
        }
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < mods.size(); i += perRow) rows.add(new Row(mods.subList(i, Math.min(mods.size(), i + perRow))));
        list.show(rows);
        for (Row row : rows) {
            for (Card card : row.cards) {
                if (!card.mod.id().equals(focusedId)) continue;
                row.setFocused(card.buttons.get(focusedButton));
                list.setFocused(row);
            }
        }
    }

    private boolean isNested(ModManager.Entry mod) { return nested.computeIfAbsent(mod.id(), id -> relevo.sourceOf(id) == null); }

    private static boolean matches(ModManager.Entry mod, List<Reason> blockers, String wanted) {
        return wanted.isEmpty() || mod.name().toLowerCase(Locale.ROOT).contains(wanted) || mod.id().contains(wanted)
                || (blockers != null && RelevoClient.kinds(blockers).toLowerCase(Locale.ROOT).contains(wanted));
    }

    @Override
    Component summary() {
        if (checked < total) return Component.translatable("relevo.summary.checking", checked, total);
        return Component.translatable("relevo.summary.mods", total, free).append("   ").append(Component.translatable("relevo.session"));
    }

    @Override
    void draw(GuiGraphics graphics, int mouseX, int mouseY) {
        if (list.children().isEmpty()) Look.text(graphics, font, Component.translatable("relevo.empty.mods"), LEFT + 4, top() + BAR + 14, Look.WHITE);
    }

    @Override
    public void removed() { view.scroll = list.getScrollAmount(); }

    private final class Row extends ContainerObjectSelectionList.Entry<Row> {
        final List<Card> cards = new ArrayList<>();
        private final List<FlatButton> buttons = new ArrayList<>();

        Row(List<ModManager.Entry> mods) {
            for (ModManager.Entry mod : mods) {
                Card card = new Card(mod);
                cards.add(card);
                buttons.addAll(card.buttons);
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

        @Override
        public boolean mouseClicked(double x, double y, int button) {
            if (super.mouseClicked(x, y, button)) return true;
            int column = (int) ((x - LEFT) / (cardWidth + GAP));
            if (button != 0 || column >= cards.size() || (x - LEFT) % (cardWidth + GAP) >= cardWidth) return false;
            cards.get(column).open();
            return true;
        }
    }

    private final class Card {
        final ModManager.Entry mod;
        final List<FlatButton> buttons;
        private final FlatButton off, reload, on, why;
        private List<Reason> blockers;

        Card(ModManager.Entry mod) {
            this.mod = mod;
            off = button(FlatButton.Kind.OUTLINE, "off", () -> confirm(up -> relevo.turnOff(mod, up)));
            reload = button(FlatButton.Kind.STRONG, "reload", () -> confirm(up -> relevo.reload(mod, up)));
            on = button(FlatButton.Kind.STRONG, "on", () -> confirm(up -> relevo.turnOn(mod, up)));
            why = button(FlatButton.Kind.PLAIN, "why", this::open);
            buttons = List.of(off, reload, on, why);
            update();
        }

        private FlatButton button(FlatButton.Kind kind, String key, Runnable press) {
            FlatButton button = FlatButton.fitting(font, kind, Component.translatable("relevo.button." + key), 0, 0, 14, press);
            button.about = mod.name();
            return button;
        }

        void open() { minecraft.setScreen(new DetailScreen(relevo, view, mod.id())); }

        void update() {
            blockers = mod.state() == ModState.ACTIVE ? relevo.blockers(mod.id()) : null;
            boolean live = blockers != null && blockers.isEmpty();
            off.visible = reload.visible = live;
            on.visible = mod.state() == ModState.OFF;
            why.visible = mod.state() == ModState.NEEDS_RESTART || (blockers != null && !live);
            off.active = reload.active = on.active = canChange();
        }

        private Component line() {
            return switch (mod.state()) {
                case OFF -> Component.translatable("relevo.card.off").withColor(Look.GREEN);
                case NEEDS_RESTART -> Component.translatable("relevo.card.waiting").withColor(Look.AMBER);
                case ACTIVE -> blockers == null ? Component.translatable("relevo.card.checking").withColor(Look.DIM)
                        : blockers.isEmpty() ? Component.translatable("relevo.card.free").withColor(Look.GREEN)
                        : Component.translatable("relevo.card.blocked", RelevoClient.kinds(blockers)).withColor(Look.TEXT);
            };
        }

        void render(GuiGraphics graphics, int x, int y, int mouseX, int mouseY, float partialTick) {
            boolean over = mouseX >= x && mouseX < x + cardWidth && mouseY >= y && mouseY < y + CARD_HEIGHT;
            Look.box(graphics, x, y, cardWidth, CARD_HEIGHT, Look.PANEL, over ? Look.EDGE : Look.LINE);
            monogram(graphics, font, mod.name(), x + 5, y + 5, 20);
            int room = cardWidth - 36;
            Look.text(graphics, font, Look.fit(font, Look.bold(mod.name()), room), x + 30, y + 6, Look.WHITE);
            Look.text(graphics, font, Look.fit(font, Component.literal(mod.id() + " " + mod.version()), room), x + 30, y + 16, Look.DIM);
            List<FormattedCharSequence> lines = font.split(line(), cardWidth - 22);
            if (lines.size() > 2) lines = List.of(lines.get(0), FormattedCharSequence.composite(lines.get(1), FormattedCharSequence.forward("...", Style.EMPTY)));
            for (int i = 0; i < lines.size(); i++) graphics.drawString(font, lines.get(i), x + 5, y + 29 + i * 8, Look.TEXT, false);
            int buttonY = y + CARD_HEIGHT - 18;
            graphics.fill(x + 5, buttonY + 6, x + 9, buttonY + 10, stateColor(mod.state()));
            Look.text(graphics, font, stateText(mod.state()), x + 12, buttonY + 4, Look.TEXT);
            int right = x + cardWidth - 4;
            for (FlatButton button : List.of(why, on, reload, off)) {
                if (!button.visible) continue;
                right -= button.getWidth();
                button.setPosition(right, buttonY);
                button.render(graphics, mouseX, mouseY, partialTick);
                right -= 3;
            }
        }
    }

    static int stateColor(ModState state) {
        return switch (state) { case ACTIVE -> Look.GREEN; case OFF -> Look.DIM; case NEEDS_RESTART -> Look.AMBER; };
    }

    static Component stateText(ModState state) { return Component.translatable("relevo.state." + state.name().toLowerCase(Locale.ROOT)); }

    /** Two letters in a square: the pictures of mods come in every size and many have none. */
    static void monogram(GuiGraphics graphics, Font font, String name, int x, int y, int size) {
        graphics.fill(x, y, x + size, y + size, Look.BOX);
        String[] words = name.strip().split("[^\\p{L}\\p{N}]+");
        StringBuilder letters = new StringBuilder();
        for (String word : words) if (!word.isEmpty() && letters.length() < 2) letters.appendCodePoint(word.codePointAt(0));
        if (letters.length() == 1 && words[words.length - 1].length() > 1) letters.append(words[words.length - 1].charAt(1));
        Component text = Look.bold(letters.toString().toUpperCase(Locale.ROOT));
        Look.text(graphics, font, text, x + (size - font.width(text)) / 2, y + (size - 7) / 2, Look.TEXT);
    }
}
