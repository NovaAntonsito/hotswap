package dev.novaantonsito.hotswap.game;

import com.mojang.blaze3d.platform.Window;
import dev.novaantonsito.hotswap.core.Reason;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/**
 * Search box and tabs above, one line of text below, and whatever each screen puts between them.
 * Everything is laid out in units of its own size: at the game's interface scale a card would be
 * sixteen letters wide.
 */
abstract class HotSwapScreen extends Screen {
    /** What stays when moving between the screens. */
    static final class View {
        final Screen parent;
        String search = "";
        ModsScreen.Filter filter = ModsScreen.Filter.ALL;
        boolean libraries = true;
        double scroll;

        View(Screen parent) { this.parent = parent; }
    }

    enum Tab { MODS, NEW, FIND, LOG }

    static final int LEFT = 14, GAP = 5, BAR = 16, FOOT = 14;

    final HotSwapClient hotswap;
    final View view;
    private final Tab tab;
    /** How many of the game's interface units fit in one of ours. */
    private double unit = 1;
    private EditBox search;
    private int searchWidth;
    private FlatButton newTab, modsTab, close;

    HotSwapScreen(Component title, HotSwapClient hotswap, View view, Tab tab) {
        super(title);
        this.hotswap = hotswap;
        this.view = view;
        this.tab = tab;
    }

    /** Where the content starts and ends, between the bars. */
    int top() { return 10 + BAR + GAP; }

    int bottom() { return height - 10 - FOOT - GAP; }

    int contentWidth() { return width - LEFT * 2; }

    abstract void build();

    /** The line at the bottom when nothing happened yet. */
    abstract Component summary();

    /** The text in the search box changed. */
    abstract void searched();

    void update() {}

    @Override
    protected final void init() {
        Window window = minecraft.getWindow();
        int pixels = Mth.clamp(Math.min(window.getWidth() / 640, window.getHeight() / 360), 2, 6);
        unit = pixels / window.getGuiScale();
        width = Mth.ceil((double) window.getWidth() / pixels);
        height = Mth.ceil((double) window.getHeight() / pixels);
        font = Look.font(hotswap.fonts(), pixels);
        if (tab != null) bar();
        build();
        tick();
    }

    private void bar() {
        searchWidth = Math.min(150, width / 4);
        // The last one is kept so that its text, cursor and focus survive a new layout.
        search = addRenderableWidget(new EditBox(font, LEFT + 13, 14, searchWidth - 17, 10, search, Component.translatable("hotswap.search")));
        search.setBordered(false);
        search.setMaxLength(100);
        search.setTextColor(Look.WHITE);
        search.setHint(Component.translatable(tab == Tab.FIND ? "hotswap.search.find" : "hotswap.search").withColor(Look.DIM));
        search.setValue(view.search);
        search.setResponder(text -> {
            if (text.equals(view.search)) return;
            view.search = text;
            searched();
        });
        int x = LEFT + searchWidth + GAP;
        x = (modsTab = tab(Tab.MODS, x, () -> new ModsScreen(hotswap, view))).getRight();
        x = (newTab = tab(Tab.NEW, x, () -> new NewJarsScreen(hotswap, view))).getRight();
        if (hotswap.downloads() != null) x = tab(Tab.FIND, x, () -> new DownloadsScreen(hotswap, view)).getRight();
        tab(Tab.LOG, x, () -> new LogScreen(hotswap, view));
        Component back = Component.translatable("hotswap.button.close");
        close = addRenderableWidget(FlatButton.fitting(font, FlatButton.Kind.PLAIN, back, 0, 10, BAR, this::leave));
        close.setX(width - LEFT - close.getWidth());
    }

    private FlatButton tab(Tab which, int x, java.util.function.Supplier<Screen> screen) {
        FlatButton button = FlatButton.fitting(font, which == tab ? FlatButton.Kind.STRONG : FlatButton.Kind.PLAIN, tabText(which), x, 10, BAR,
                () -> minecraft.setScreen(screen.get()));
        return addRenderableWidget(button);
    }

    private Component tabText(Tab which) {
        return switch (which) {
            case MODS -> Component.translatable("hotswap.tab.mods", hotswap.mods().size());
            case NEW -> Component.translatable("hotswap.tab.new", hotswap.pending().size());
            case FIND -> Component.translatable("hotswap.tab.find");
            case LOG -> Component.translatable("hotswap.tab.log");
        };
    }

    @Override
    public final void tick() {
        if (tab != null) {
            modsTab.setMessage(tabText(Tab.MODS));
            newTab.setMessage(tabText(Tab.NEW));
            close.active = !hotswap.isBusy();
        }
        update();
    }

    FlatButton button(FlatButton.Kind kind, String key, int x, int y, int width, int height, Runnable press) {
        return addRenderableWidget(new FlatButton(font, kind, Component.translatable("hotswap.button." + key), x, y, width, height, press));
    }

    /**
     * Asks about a copy of the world first, when one is open. A mod that closes the world can also stop the
     * game later, so for those the world played last counts too.
     */
    void confirm(String id, Consumer<Boolean> change) {
        boolean closesWorld = hotswap.closesWorld(id);
        String last = minecraft.level == null && closesWorld ? WorldBackup.last() : null;
        if (minecraft.level == null && last == null) change.accept(false);
        else minecraft.setScreen(new BackupScreen(hotswap, view, this, closesWorld, last, change));
    }

    boolean canChange() { return !hotswap.isBusy() && hotswap.unavailable() == null; }

    @Override
    public final void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.pose().pushPose();
        graphics.pose().scale((float) unit, (float) unit, 1);
        renderBackground(graphics, mouseX, mouseY, partialTick);
        int x = (int) (mouseX / unit), y = (int) (mouseY / unit);
        if (tab != null) {
            Look.box(graphics, LEFT, 10, searchWidth, BAR, Look.DARK, search.isFocused() ? Look.WHITE : Look.AMBER);
            graphics.drawString(font, ">", LEFT + 5, 14, Look.AMBER, false);
            int footY = height - 10 - FOOT;
            Look.box(graphics, LEFT, footY, contentWidth(), FOOT, Look.DARK, Look.LINE);
            Look.text(graphics, font, Look.fit(font, footer(), contentWidth() - 12), LEFT + 6, footY + 4, Look.DIM);
        }
        draw(graphics, x, y);
        for (var part : renderables) part.render(graphics, x, y, partialTick);
        graphics.pose().popPose();
    }

    private Component footer() {
        Reason unavailable = hotswap.unavailable();
        if (unavailable != null) return HotSwapClient.text(unavailable).copy().withColor(Look.AMBER);
        return message().getString().isEmpty() ? summary() : message();
    }

    /** What happened last, or is happening now. */
    Component message() { return hotswap.message(); }

    /** What goes under the buttons. */
    void draw(GuiGraphics graphics, int mouseX, int mouseY) {}

    /** The game cuts in its own units, whatever the pose says. */
    void cut(GuiGraphics graphics, int left, int top, int right, int bottom) {
        graphics.enableScissor(Mth.floor(left * unit), Mth.floor(top * unit), Mth.ceil(right * unit), Mth.ceil(bottom * unit));
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) { return super.mouseClicked(x / unit, y / unit, button); }

    @Override
    public boolean mouseReleased(double x, double y, int button) { return super.mouseReleased(x / unit, y / unit, button); }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) { return super.mouseDragged(x / unit, y / unit, button, dx / unit, dy / unit); }

    @Override
    public boolean mouseScrolled(double x, double y, double dx, double dy) { return super.mouseScrolled(x / unit, y / unit, dx, dy); }

    @Override
    public void mouseMoved(double x, double y) { super.mouseMoved(x / unit, y / unit); }

    @Override
    public boolean shouldCloseOnEsc() { return !hotswap.isBusy(); }

    @Override
    public void onClose() { leave(); }

    final void leave() { minecraft.setScreen(view.parent); }
}
