package dev.novaantonsito.hotswap.game;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** One line of a table. */
final class TextLine extends Scroll.Line {
    static final int HEIGHT = 12;

    record Cell(Component text, int width, int color) {}

    private final Font font;
    private final List<Cell> cells;
    private final FormattedCharSequence last;
    private final int lastColor;
    private final boolean end;

    private TextLine(Font font, List<Cell> cells, FormattedCharSequence last, int lastColor, boolean end) {
        this.font = font;
        this.cells = cells;
        this.last = last;
        this.lastColor = lastColor;
        this.end = end;
    }

    /** A row whose last column goes on in the lines below when it is long. */
    static List<TextLine> row(Font font, int width, List<Cell> cells, Component last, int lastColor) {
        int room = width - 8 - cells.stream().mapToInt(Cell::width).sum();
        List<FormattedCharSequence> parts = font.split(last, Math.max(40, room));
        if (parts.isEmpty()) parts = List.of(FormattedCharSequence.EMPTY);
        List<TextLine> lines = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            List<Cell> now = i == 0 ? cells : cells.stream().map(c -> new Cell(Component.empty(), c.width, c.color)).toList();
            lines.add(new TextLine(font, now, parts.get(i), lastColor, !cells.isEmpty() && i == parts.size() - 1));
        }
        return lines;
    }

    @Override
    public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
        int x = left;
        for (Cell cell : cells) {
            Look.text(graphics, font, Look.fit(font, cell.text, cell.width - 4), x, top + 1, cell.color);
            x += cell.width;
        }
        graphics.drawString(font, last, x, top + 1, lastColor, false);
        if (end) graphics.fill(left, top + HEIGHT - 2, left + width - 8, top + HEIGHT - 1, Look.BOX);
    }
}
