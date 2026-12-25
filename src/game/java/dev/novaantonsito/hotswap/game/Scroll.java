package dev.novaantonsito.hotswap.game;

import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.util.Mth;

/**
 * The game's list, with its keyboard and narrator support, without its textures. The first row starts
 * four units below {@code y}, as in vanilla.
 */
class Scroll<E extends ContainerObjectSelectionList.Entry<E>> extends ContainerObjectSelectionList<E> {
    private final HotSwapScreen screen;

    Scroll(HotSwapScreen screen, int x, int y, int width, int height, int rowHeight) {
        super(screen.getMinecraft(), width, height, y, rowHeight);
        this.screen = screen;
        setX(x);
    }

    void show(List<E> rows) {
        double scroll = getScrollAmount();
        replaceEntries(rows);
        setScrollAmount(scroll);
    }

    /** The whole width, since vanilla looks for the clicked row around the middle. The right end belongs to the scrollbar. */
    @Override
    public int getRowWidth() { return width; }

    @Override
    public int getRowLeft() { return getX(); }

    @Override
    protected int getScrollbarPosition() { return getRight() - 5; }

    @Override
    protected void enableScissor(GuiGraphics graphics) { screen.cut(graphics, getX(), getY(), getRight(), getBottom()); }

    @Override
    protected void renderListBackground(GuiGraphics graphics) {}

    /** Over the game's scroll bar, which has textures and no way to change them. */
    @Override
    protected void renderDecorations(GuiGraphics graphics, int mouseX, int mouseY) {
        if (!scrollbarVisible()) return;
        int x = getScrollbarPosition(), tall = Mth.clamp((int) ((float) (height * height) / getMaxPosition()), 32, height - 8);
        int y = Math.max(getY(), (int) getScrollAmount() * (height - tall) / getMaxScroll() + getY());
        graphics.fill(x, getY(), x + SCROLLBAR_WIDTH, getBottom(), Look.PANEL);
        graphics.fill(x + 1, y, x + SCROLLBAR_WIDTH - 1, y + tall, Look.EDGE);
    }

    @Override
    protected void renderListSeparators(GuiGraphics graphics) {}

    /** A row that is only something to read. */
    abstract static class Line extends ContainerObjectSelectionList.Entry<Line> {
        @Override
        public List<? extends GuiEventListener> children() { return List.of(); }

        @Override
        public List<? extends NarratableEntry> narratables() { return List.of(); }
    }
}
