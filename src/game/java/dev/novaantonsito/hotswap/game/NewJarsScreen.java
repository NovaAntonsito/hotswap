package dev.novaantonsito.hotswap.game;

import dev.novaantonsito.hotswap.core.Dependency;
import dev.novaantonsito.hotswap.core.InstalledMod;
import dev.novaantonsito.hotswap.core.ModManager;
import dev.novaantonsito.hotswap.core.ModState;
import dev.novaantonsito.hotswap.core.Reason;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/** Jars that appeared or changed, one at a time, next to what is running now. */
final class NewJarsScreen extends HotSwapScreen {
    private static final int LABEL = 80;

    private Path jar;
    private HotSwapClient.Preview preview;
    private FlatButton previous, next, copy, load, later, restart;
    private int side;
    /** The world played last, to copy it before a mod that could stop the game. */
    private String last;

    NewJarsScreen(HotSwapClient hotswap, View view) { super(Component.translatable("hotswap.title"), hotswap, view, Tab.NEW); }

    @Override
    void build() {
        last = WorldBackup.last();
        side = Math.min(210, contentWidth() / 3);
        int x = width - LEFT - side + 9, y = top() + 60, wide = side - 18;
        copy = button(FlatButton.Kind.STRONG, "backup_load", x, y, wide, 20, () -> hotswap.load(jar, true));
        load = button(FlatButton.Kind.OUTLINE, "load_only", x, y + 24, wide, 20, () -> hotswap.load(jar, false));
        restart = button(FlatButton.Kind.STRONG, "leave", x, y, wide, 20, () -> hotswap.load(jar, false));
        later = button(FlatButton.Kind.PLAIN, "ignore", x, y + 48, wide, 20, () -> hotswap.ignore(jar));
        int right = width - LEFT - side - GAP - 9;
        next = button(FlatButton.Kind.PLAIN, "next", right - 18, top() + 7, 18, BAR, () -> move(1));
        previous = button(FlatButton.Kind.PLAIN, "previous", right - 40, top() + 7, 18, BAR, () -> move(-1));
    }

    private List<Path> jars() {
        String wanted = view.search.strip().toLowerCase(Locale.ROOT);
        return hotswap.pending().stream().filter(jar -> jar.getFileName().toString().toLowerCase(Locale.ROOT).contains(wanted)).toList();
    }

    private void move(int by) {
        List<Path> jars = jars();
        if (!jars.isEmpty()) jar = jars.get(Math.floorMod(jars.indexOf(jar) + by, jars.size()));
    }

    @Override
    void searched() {}

    @Override
    void update() {
        List<Path> jars = jars();
        if (!jars.contains(jar)) jar = jars.isEmpty() ? null : jars.getFirst();
        preview = jar == null ? null : hotswap.preview(jar);
        boolean readable = preview != null && preview.mod() != null;
        boolean live = readable && preview.reasons().isEmpty();
        boolean closes = live && preview.closesWorld();
        boolean world = minecraft.level != null || (closes && last != null);
        previous.visible = next.visible = jars.size() > 1;
        copy.visible = live && world;
        restart.visible = readable && !live;
        load.visible = live;
        int text = jar == null ? 0 : font.wordWrapHeight(Component.translatable("hotswap.new." + question() + ".text"), side - 18);
        copy.setY(top() + Math.max(60, 29 + text));
        restart.setY(copy.getY());
        load.setY(copy.getY() + (world ? 24 : 0));
        load.kind = world ? FlatButton.Kind.OUTLINE : FlatButton.Kind.STRONG;
        load.setMessage(Component.translatable(world ? "hotswap.button.load_only" : "hotswap.button.load"));
        later.visible = jar != null;
        later.setY(load.visible ? load.getY() + 24 : restart.visible ? restart.getY() + 24 : copy.getY());
        copy.active = load.active = restart.active = canChange();
        later.active = !hotswap.isBusy();
    }

    @Override
    Component summary() { return Component.translatable("hotswap.summary.new", hotswap.pending().size()); }

    @Override
    void draw(GuiGraphics graphics, int mouseX, int mouseY) {
        int tall = bottom() - top(), left = contentWidth() - side - GAP, x = LEFT + 11, y = top() + 9;
        Look.box(graphics, LEFT, top(), left, tall, Look.DARK, Look.LINE);
        if (jar == null) {
            Look.text(graphics, font, Component.translatable("hotswap.empty.new"), x, y + 4, Look.WHITE);
            graphics.drawWordWrap(font, Component.translatable("hotswap.empty.new.text"), x, y + 18, left - 22, Look.DIM);
        } else {
            jar(graphics, x, y, left - 22);
        }
        int right = LEFT + left + GAP;
        Look.box(graphics, right, top(), side, tall, Look.PANEL, Look.LINE);
        if (jar == null) return;
        String key = "hotswap.new." + question();
        Look.text(graphics, font, Look.bold(Component.translatable(key)), right + 9, top() + 9, Look.AMBER);
        graphics.drawWordWrap(font, Component.translatable(key + ".text"), right + 9, top() + 23, side - 18, Look.TEXT);
    }

    /** What the panel of the right asks. */
    private String question() {
        boolean closes = load.visible && preview.closesWorld();
        return closes ? minecraft.level != null ? "closes_world" : "mixins" : restart.visible ? "restart" : preview != null && preview.mod() == null ? "unreadable" : minecraft.level != null ? "world" : "no_world";
    }

    private void jar(GuiGraphics graphics, int x, int y, int room) {
        Look.text(graphics, font, Look.fit(font, Component.literal(jar.getFileName().toString()).withStyle(Look.TITLE), room - (next.visible ? 44 : 0)), x, y, Look.WHITE);
        Look.text(graphics, font, Look.fit(font, Component.translatable("hotswap.new.found"), room), x, y + 16, Look.DIM);
        y += 34;
        if (preview == null) {
            Look.text(graphics, font, Component.translatable("hotswap.card.checking"), x, y, Look.DIM);
            return;
        }
        InstalledMod mod = preview.mod();
        if (mod != null) {
            ModManager.Entry now = hotswap.mods().stream().filter(m -> m.id().equals(mod.id()) && m.state() != ModState.OFF).findFirst().orElse(null);
            y = line(graphics, x, y, room, Component.empty(), Component.translatable("hotswap.new.now"), Component.translatable("hotswap.new.jar"), Look.AMBER);
            Component none = Component.translatable("hotswap.new.not_there");
            y = line(graphics, x, y, room, Component.translatable("hotswap.new.name"), now == null ? none : Component.literal(now.name()), Component.literal(mod.name()), Look.WHITE);
            y = line(graphics, x, y, room, Component.literal("id"), now == null ? none : Component.literal(now.id()), Component.literal(mod.id()), Look.WHITE);
            boolean same = now != null && Objects.equals(now.version(), mod.version());
            y = line(graphics, x, y, room, Component.translatable("hotswap.new.version"), now == null ? none : Component.literal(now.version()), Component.literal(mod.version()), same ? Look.WHITE : Look.AMBER);
            String needs = mod.dependencies().stream().filter(d -> d.kind() == Dependency.Kind.REQUIRED).map(Dependency::modId)
                    .filter(id -> !id.equals("minecraft") && !id.equals("neoforge") && !id.equals("forge")).collect(Collectors.joining(", "));
            y = line(graphics, x, y, room, Component.translatable("hotswap.new.needs"), Component.empty(), needs.isEmpty() ? Component.translatable("hotswap.new.nothing") : Component.literal(needs), Look.WHITE);
            y += 6;
        }
        List<Reason> reasons = preview.reasons();
        Component text = reasons.isEmpty() ? Component.translatable("hotswap.new.free") : HotSwapClient.text(reasons);
        graphics.drawWordWrap(font, text, x, y, room, reasons.isEmpty() ? Look.GREEN : Look.AMBER);
    }

    private int line(GuiGraphics graphics, int x, int y, int room, Component label, Component now, Component jar, int color) {
        int column = (room - LABEL) / 2;
        Look.text(graphics, font, label, x, y, Look.DIM);
        Look.text(graphics, font, Look.fit(font, now, column - 6), x + LABEL, y, Look.TEXT);
        Look.text(graphics, font, Look.fit(font, jar, column - 6), x + LABEL + column, y, color);
        graphics.fill(x, y + 10, x + room, y + 11, Look.BOX);
        return y + 14;
    }
}
