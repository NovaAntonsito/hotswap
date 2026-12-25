package dev.novaantonsito.relevo.game;

import dev.novaantonsito.relevo.core.ModManager;
import dev.novaantonsito.relevo.core.ModState;
import dev.novaantonsito.relevo.core.Reason;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** The list of mods, with buttons to turn them on and off and to load them again. */
public final class ModsScreen extends Screen {
    private static final int ROW = 24;
    private static final int DETAIL_LINES = 4;

    /** Either a mod or a jar nobody decided about yet. */
    private record Row(ModManager.Entry mod, Path jar) {
        Object key() { return mod == null ? jar : mod.id(); }
    }

    private final RelevoClient relevo;
    private final Screen parent;
    private List<Row> rows = List.of();
    /** The selected mod or jar, also while the list is made again. */
    private Object selectedKey;
    private ModList list;
    private EditBox search;
    /** Show only what can be changed without a restart, which in a big pack is hard to find. */
    private boolean onlyFree;
    private Button on, off, reload, done;

    public ModsScreen(RelevoClient relevo, Screen parent) {
        super(Component.translatable("relevo.title"));
        this.relevo = relevo;
        this.parent = parent;
    }

    @Override
    protected void init() {
        int detailTop = height - 58 - DETAIL_LINES * font.lineHeight;
        list = addRenderableWidget(new ModList(minecraft, width, detailTop - 60, 56));
        int filterWidth = Math.min(160, width / 2 - 24);
        addRenderableWidget(CycleButton.booleanBuilder(Component.translatable("relevo.filter.free"), Component.translatable("relevo.filter.all"))
                .withInitialValue(onlyFree).displayOnlyValue()
                .create(width / 2 + 2, 32, filterWidth, 20, Component.translatable("relevo.filter"), (button, value) -> onlyFree = value));
        search = addRenderableWidget(new EditBox(font, width / 2 - filterWidth - 2, 33, filterWidth, 18, search, Component.translatable("relevo.search")));
        search.setHint(Component.translatable("relevo.search").withStyle(ChatFormatting.DARK_GRAY));
        int buttonWidth = Math.min(100, (width - 32) / 5);
        int x = (width - buttonWidth * 5 - 16) / 2;
        int y = height - 26;
        on = addRenderableWidget(button("on", x, y, buttonWidth, b -> pressOn()));
        off = addRenderableWidget(button("off", x += buttonWidth + 4, y, buttonWidth, b -> pressOff()));
        reload = addRenderableWidget(button("reload", x += buttonWidth + 4, y, buttonWidth, b -> confirm(up -> relevo.reload(selected().mod, up))));
        addRenderableWidget(button("folder", x += buttonWidth + 4, y, buttonWidth, b -> Util.getPlatform().openPath(relevo.folder())));
        done = addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).bounds(x + buttonWidth + 4, y, buttonWidth, 20).build());
        rows = List.of();
        refresh();
    }

    private static Button button(String key, int x, int y, int width, Button.OnPress press) {
        return Button.builder(Component.translatable("relevo.button." + key), press).bounds(x, y, width, 20).build();
    }

    private Row selected() { return list.getSelected() == null ? null : list.getSelected().row; }

    private void pressOn() {
        Row row = selected();
        if (row.mod == null) confirm(up -> relevo.load(row.jar, up));
        else confirm(up -> relevo.turnOn(row.mod, up));
    }

    private void pressOff() {
        Row row = selected();
        if (row.mod == null) relevo.ignore(row.jar);
        else confirm(up -> relevo.turnOff(row.mod, up));
    }

    private void confirm(Consumer<Boolean> change) {
        if (minecraft.level == null) change.accept(false);
        else minecraft.setScreen(new BackupScreen(this, change));
    }

    @Override
    public void tick() { refresh(); }

    private void refresh() {
        if (selected() != null) selectedKey = selected().key();
        // Halfway through a change a mod may be nowhere for a moment.
        if (rows.isEmpty() || !relevo.isBusy()) refreshRows();
        Row row = selected();
        boolean pendingJar = row != null && row.mod == null;
        on.setMessage(Component.translatable(pendingJar ? "relevo.button.load" : "relevo.button.on"));
        off.setMessage(Component.translatable(pendingJar ? "relevo.button.ignore" : "relevo.button.off"));
        boolean ready = row != null && !relevo.isBusy() && relevo.unavailable() == null;
        // Only offered once the mod was checked and nothing stands in the way.
        List<Reason> blockers = ready && isRunning(row) ? relevo.blockers(row.mod.id()) : null;
        boolean free = ready && blockers != null && blockers.isEmpty();
        on.active = ready && (pendingJar || row.mod.state() == ModState.OFF);
        off.active = (pendingJar && !relevo.isBusy()) || free;
        reload.active = free;
        done.active = !relevo.isBusy();
    }

    private void refreshRows() {
        List<Row> now = new ArrayList<>();
        String wanted = search.getValue().strip().toLowerCase(Locale.ROOT);
        for (Path jar : relevo.pending()) now.add(new Row(null, jar)); // always shown: they are waiting for an answer
        relevo.mods().stream()
                .filter(mod -> mod.name().toLowerCase(Locale.ROOT).contains(wanted) || mod.id().contains(wanted))
                .filter(mod -> !onlyFree || mod.state() != ModState.ACTIVE || isFree(mod))
                .sorted(Comparator.comparing(ModManager.Entry::name, String.CASE_INSENSITIVE_ORDER)).forEach(mod -> now.add(new Row(mod, null)));
        if (now.equals(rows)) return;
        rows = now;
        list.show(now, selectedKey);
    }

    private boolean isFree(ModManager.Entry mod) {
        List<Reason> blockers = relevo.blockers(mod.id());
        return blockers != null && blockers.isEmpty();
    }

    private static boolean isRunning(Row row) { return row.mod != null && row.mod.state() != ModState.OFF; }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 8, 0xFFFFFF);
        graphics.drawCenteredString(font, Component.translatable("relevo.session").withStyle(ChatFormatting.GRAY), width / 2, 20, 0xFFFFFF);
        int y = height - 54 - DETAIL_LINES * font.lineHeight;
        List<FormattedCharSequence> lines = new ArrayList<>(font.split(relevo.message(), width - 20));
        lines.addAll(font.split(detail(), width - 20));
        for (int i = 0; i < Math.min(lines.size(), DETAIL_LINES + 2); i++, y += font.lineHeight) graphics.drawString(font, lines.get(i), 10, y, 0xFFFFFF);
    }

    private Component detail() {
        Reason unavailable = relevo.unavailable();
        if (unavailable != null) return RelevoClient.text(unavailable).copy().withStyle(ChatFormatting.GOLD);
        Row row = selected();
        if (row == null) return Component.translatable("relevo.detail.select").withStyle(ChatFormatting.GRAY);
        if (row.mod == null) return Component.translatable("relevo.detail.pending", row.jar.getFileName().toString());
        if (row.mod.state() == ModState.NEEDS_RESTART) {
            return Component.translatable("relevo.detail.waiting", row.mod.name(), RelevoClient.text(row.mod.reasons())).withStyle(ChatFormatting.GOLD);
        }
        if (row.mod.state() == ModState.OFF) return Component.translatable("relevo.detail.off", row.mod.name());
        List<Reason> blockers = relevo.blockers(row.mod.id());
        if (blockers == null) return Component.translatable("relevo.detail.checking", row.mod.name()).withStyle(ChatFormatting.GRAY);
        if (blockers.isEmpty()) return Component.translatable("relevo.detail.free", row.mod.name());
        return Component.translatable("relevo.detail.blocked", row.mod.name(), RelevoClient.text(blockers)).withStyle(ChatFormatting.GOLD);
    }

    @Override
    public boolean shouldCloseOnEsc() { return !relevo.isBusy(); }

    @Override
    public void onClose() { minecraft.setScreen(parent); }

    private final class ModList extends ObjectSelectionList<ModList.Line> {
        ModList(Minecraft minecraft, int width, int height, int y) { super(minecraft, width, height, y, ROW); }

        void show(List<Row> rows, Object selected) {
            double scroll = getScrollAmount();
            clearEntries();
            setSelected(null);
            for (Row row : rows) {
                Line line = new Line(row);
                addEntry(line);
                if (row.key().equals(selected)) setSelected(line);
            }
            setScrollAmount(scroll);
            if (getSelected() != null) ensureVisible(getSelected());
        }

        @Override
        public int getRowWidth() { return Math.min(400, width - 40); }

        @Override
        protected int getScrollbarPosition() { return getRowRight() + 8; }

        final class Line extends ObjectSelectionList.Entry<Line> {
            final Row row;

            Line(Row row) { this.row = row; }

            private Component name() { return Component.literal(row.mod == null ? row.jar.getFileName().toString() : row.mod.name()); }

            private Component state() {
                if (row.mod == null) return Component.translatable("relevo.state.new").withStyle(ChatFormatting.AQUA);
                return switch (row.mod.state()) {
                    case ACTIVE -> Component.translatable("relevo.state.active").withStyle(ChatFormatting.GREEN);
                    case OFF -> Component.translatable("relevo.state.off").withStyle(ChatFormatting.GRAY);
                    case NEEDS_RESTART -> Component.translatable("relevo.state.needs_restart").withStyle(ChatFormatting.GOLD);
                };
            }

            @Override
            public Component getNarration() { return Component.translatable("narrator.select", Component.empty().append(name()).append(", ").append(state())); }

            @Override
            public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
                Component state = state();
                int stateWidth = font.width(state);
                graphics.drawString(font, state, left + width - stateWidth - 8, top + (row.mod != null && row.mod.state() == ModState.ACTIVE ? 1 : 6), 0xFFFFFF);
                int room = width - stateWidth - 20;
                graphics.drawString(font, font.plainSubstrByWidth(name().getString(), room), left + 4, top + 1, 0xFFFFFF);
                if (row.mod == null) return;
                if (row.mod.state() == ModState.ACTIVE) {
                    List<Reason> blockers = relevo.blockers(row.mod.id());
                    Component live = Component.translatable(blockers == null ? "relevo.live.checking" : blockers.isEmpty() ? "relevo.live.yes" : "relevo.live.no");
                    int liveWidth = font.width(live);
                    graphics.drawString(font, live, left + width - liveWidth - 8, top + 11, blockers != null && blockers.isEmpty() ? 0x55FF55 : 0x808080);
                    room = width - liveWidth - 20;
                }
                graphics.drawString(font, font.plainSubstrByWidth(row.mod.version(), room), left + 4, top + 11, 0x808080);
            }
        }
    }
}
