package dev.novaantonsito.hotswap.game;

import dev.novaantonsito.hotswap.core.ModManager;
import dev.novaantonsito.hotswap.core.ModState;
import dev.novaantonsito.hotswap.core.Reason;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** One mod: what it is, and every check that decides if it can be changed now. */
final class DetailScreen extends HotSwapScreen {
    /** What is looked for in every mod that has a jar of its own. */
    private static final List<String> CHECKS = List.of("mixins", "access_transformer", "coremod", "content", "network", "startup_event",
            "nested_jars", "services", "world_data", "permanent_call", "thread", "plugin", "used_by");
    /** The experimental mode deals with the others. */
    private static final List<String> CHECKS_WITH_MIXINS = List.of("coremod", "content", "startup_event", "world_data", "permanent_call", "thread", "plugin", "used_by");
    /** With one of these the rest was not looked at, so nothing can be said about it. */
    private static final Set<String> CUT_SHORT = Set.of("protected", "language", "no_jar", "nested", "library", "unreadable", "failed", "not_a_mod", "not_running");

    private final String id;
    private ModManager.Entry mod;
    private Path source;
    private List<Reason> shown;
    private Scroll<Scroll.Line> checks;
    private FlatButton on, off, reload;
    private int side;

    DetailScreen(HotSwapClient hotswap, View view, String id) {
        super(Component.translatable("hotswap.title"), hotswap, view, Tab.MODS);
        this.id = id;
        find();
    }

    private void find() {
        hotswap.mods().stream().filter(m -> m.id().equals(id)).findFirst().ifPresent(m -> {
            mod = m;
            source = hotswap.sourceOf(id);
        });
    }

    @Override
    void build() {
        side = Math.min(190, contentWidth() / 3);
        int half = (side - 18 - 4) / 2, y = bottom() - 9 - BAR;
        button(FlatButton.Kind.OUTLINE, "list", LEFT + 9, y, side - 18, BAR, this::back);
        off = button(FlatButton.Kind.OUTLINE, "off", LEFT + 9, y - BAR - 4, half, BAR, () -> confirm(id, up -> hotswap.turnOff(mod, up)));
        reload = button(FlatButton.Kind.STRONG, "reload", LEFT + 9 + half + 4, y - BAR - 4, half, BAR, () -> confirm(id, up -> hotswap.reload(mod, up)));
        on = button(FlatButton.Kind.STRONG, "on", LEFT + 9, y - BAR - 4, side - 18, BAR, () -> confirm(id, up -> hotswap.turnOn(mod, up)));
        int x = LEFT + side + GAP;
        checks = addRenderableWidget(new Scroll<>(this, x + 11, top() + 22, width - LEFT - x - 14, bottom() - top() - 26, TextLine.HEIGHT));
        shown = null;
    }

    private void back() { minecraft.setScreen(new ModsScreen(hotswap, view)); }

    @Override
    void searched() { back(); }

    @Override
    void update() {
        if (!hotswap.isBusy()) find();
        if (mod == null) { back(); return; }
        List<Reason> blockers = blockers();
        boolean live = blockers != null && blockers.isEmpty() && mod.state() == ModState.ACTIVE;
        on.visible = mod.state() == ModState.OFF;
        off.visible = reload.visible = !on.visible;
        off.active = reload.active = live && canChange();
        on.active = canChange();
        if (blockers == null || blockers.equals(shown)) return;
        shown = blockers;
        checks.show(lines(blockers));
    }

    /** Null until the mod is checked. */
    private List<Reason> blockers() {
        return switch (mod.state()) {
            case ACTIVE -> hotswap.blockers(id);
            case NEEDS_RESTART -> mod.reasons();
            case OFF -> List.of();
        };
    }

    private List<Scroll.Line> lines(List<Reason> blockers) {
        List<Scroll.Line> lines = new ArrayList<>();
        int room = checks.getWidth();
        if (mod.state() == ModState.OFF) {
            lines.addAll(TextLine.row(font, room, List.of(), Component.translatable("hotswap.detail.off"), Look.TEXT));
            return lines;
        }
        Set<String> found = blockers.stream().map(HotSwapClient::kind).collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        for (String kind : found) {
            List<Reason> same = blockers.stream().filter(r -> HotSwapClient.kind(r).equals(kind)).toList();
            lines.addAll(row(room, false, kind, HotSwapClient.text(same)));
        }
        if (mod.state() == ModState.ACTIVE && found.stream().noneMatch(CUT_SHORT::contains)) {
            for (String kind : hotswap.closesWorld(id) ? CHECKS_WITH_MIXINS : CHECKS) if (!found.contains(kind)) lines.addAll(row(room, true, kind, Component.translatable("hotswap.check.none")));
        }
        Component end = Component.translatable(mod.state() == ModState.NEEDS_RESTART ? "hotswap.detail.waiting" : blockers.isEmpty() ? hotswap.closesWorld(id) ? "hotswap.detail.closes_world" : "hotswap.detail.free" : "hotswap.detail.blocked");
        lines.addAll(TextLine.row(font, room, List.of(), Component.empty(), Look.TEXT));
        lines.addAll(TextLine.row(font, room, List.of(), end, Look.TEXT));
        return lines;
    }

    private List<TextLine> row(int room, boolean fine, String kind, Component text) {
        return TextLine.row(font, room, List.of(
                new TextLine.Cell(Look.bold(Component.translatable(fine ? "hotswap.check.ok" : "hotswap.check.stop")), 32, fine ? Look.GREEN : Look.RED),
                new TextLine.Cell(Component.literal(HotSwapClient.label(kind)), 118, Look.WHITE)), text, Look.TEXT);
    }

    @Override
    Component summary() { return Component.translatable("hotswap.summary.detail"); }

    @Override
    void draw(GuiGraphics graphics, int mouseX, int mouseY) {
        if (mod == null) return;
        int y = top(), tall = bottom() - top();
        Look.box(graphics, LEFT, y, side, tall, Look.PANEL, Look.LINE);
        ModsScreen.monogram(graphics, font, mod.name(), LEFT + 9, y + 9, 26);
        Look.text(graphics, font, Look.fit(font, Component.literal(mod.name()).withStyle(Look.TITLE), side - 52), LEFT + 42, y + 11, Look.WHITE);
        Look.text(graphics, font, Look.fit(font, Component.literal(id + " " + mod.version()), side - 52), LEFT + 42, y + 26, Look.DIM);
        List<Reason> blockers = blockers();
        y = fact(graphics, y + 46, "state", ModsScreen.stateText(mod.state()), ModsScreen.stateColor(mod.state()));
        y = blockers == null ? fact(graphics, y, "live", Component.translatable("hotswap.card.checking"), Look.DIM)
                : blockers.isEmpty() ? fact(graphics, y, "live", Component.translatable("hotswap.fact.yes"), Look.GREEN)
                : fact(graphics, y, "live", Component.translatable("hotswap.fact.restart"), Look.AMBER);
        y = fact(graphics, y, "jar", source == null ? Component.translatable("hotswap.fact.no_jar") : Component.literal(source.getFileName().toString()), Look.TEXT);
        List<String> users = hotswap.usersOf(id);
        fact(graphics, y, "users", users.isEmpty() ? Component.translatable("hotswap.fact.nobody") : Component.literal(String.join(", ", users)), Look.TEXT);

        int x = LEFT + side + GAP;
        Look.box(graphics, x, top(), width - LEFT - x, tall, Look.DARK, Look.LINE);
        Look.text(graphics, font, Look.bold(Component.translatable("hotswap.detail.title")), x + 11, top() + 9, Look.AMBER);
        if (blockers == null) Look.text(graphics, font, Component.translatable("hotswap.card.checking"), x + 11, top() + 27, Look.DIM);
    }

    private int fact(GuiGraphics graphics, int y, String key, Component value, int color) {
        Look.text(graphics, font, Component.translatable("hotswap.fact." + key), LEFT + 9, y, Look.DIM);
        List<FormattedCharSequence> lines = font.split(value, side - 18 - 64);
        for (int i = 0; i < Math.min(3, lines.size()); i++, y += 10) graphics.drawString(font, lines.get(i), LEFT + 9 + 64, y, color, false);
        return y + 2;
    }

    @Override
    public void onClose() { back(); }
}
