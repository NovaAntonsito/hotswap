package dev.novaantonsito.relevo.game;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/** What Relevo did since the game started. */
final class LogScreen extends RelevoScreen {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private Scroll<Scroll.Line> list;
    private List<SessionLog.Line> shown;

    LogScreen(RelevoClient relevo, View view) { super(Component.translatable("relevo.title"), relevo, view, Tab.LOG); }

    @Override
    void build() {
        list = addRenderableWidget(new Scroll<>(this, LEFT + 11, top() + 22, contentWidth() - 14, bottom() - top() - 26, TextLine.HEIGHT));
        shown = null;
    }

    @Override
    void searched() { shown = null; }

    @Override
    void update() {
        List<SessionLog.Line> now = relevo.log().lines();
        if (now.equals(shown)) return;
        boolean atEnd = shown == null || list.getScrollAmount() >= list.getMaxScroll();
        shown = now;
        String wanted = view.search.strip().toLowerCase(Locale.ROOT);
        List<Scroll.Line> lines = new ArrayList<>();
        for (SessionLog.Line line : now) {
            Component step = Component.translatable("relevo.log." + line.step());
            if (!(step.getString() + " " + line.name() + " " + line.text().getString()).toLowerCase(Locale.ROOT).contains(wanted)) continue;
            int color = switch (line.step()) {
                case "done" -> Look.GREEN;
                case "refused", "back" -> Look.AMBER;
                case "failed", "broken" -> Look.RED;
                default -> Look.TEXT;
            };
            lines.addAll(TextLine.row(font, list.getWidth(), List.of(
                    new TextLine.Cell(Component.literal(line.time().format(TIME)), 48, Look.DIM),
                    new TextLine.Cell(Look.bold(step), 50, color),
                    new TextLine.Cell(Component.literal(line.name()), 120, Look.WHITE)), line.text(), color));
        }
        list.show(lines);
        if (atEnd) list.setScrollAmount(list.getMaxScroll());
    }

    @Override
    Component summary() {
        SessionLog log = relevo.log();
        return Component.translatable("relevo.summary.log", log.count("done"), log.count("failed"), log.count("refused"));
    }

    @Override
    void draw(GuiGraphics graphics, int mouseX, int mouseY) {
        Look.box(graphics, LEFT, top(), contentWidth(), bottom() - top(), Look.DARK, Look.LINE);
        Look.text(graphics, font, Look.bold(Component.translatable("relevo.log.title")), LEFT + 11, top() + 9, Look.AMBER);
        if (list.children().isEmpty()) Look.text(graphics, font, Component.translatable("relevo.empty.log"), LEFT + 11, top() + 27, Look.DIM);
    }
}
