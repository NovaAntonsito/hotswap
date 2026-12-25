package dev.novaantonsito.hotswap.game;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** A button without textures. */
final class FlatButton extends Button {
    enum Kind { PLAIN, OUTLINE, STRONG }

    private final Font font;
    Kind kind;
    /** What the narrator adds when several buttons say the same. */
    String about;

    FlatButton(Font font, Kind kind, Component text, int x, int y, int width, int height, Runnable press) {
        super(x, y, width, height, text, b -> press.run(), DEFAULT_NARRATION);
        this.font = font;
        this.kind = kind;
    }

    /** As wide as its text needs. */
    static FlatButton fitting(Font font, Kind kind, Component text, int x, int y, int height, Runnable press) {
        return new FlatButton(font, kind, text, x, y, font.width(Look.bold(text)) + 14, height, press);
    }

    @Override
    protected MutableComponent createNarrationMessage() {
        return wrapDefaultNarrationMessage(about == null ? getMessage() : getMessage().copy().append(" ").append(about));
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Vanilla compares with the scissor, which is in units of another size here.
        isHovered = clicked(mouseX, mouseY);
        int fill = !active ? Look.PANEL : kind == Kind.STRONG ? Look.AMBER : isHovered ? Look.BOX : Look.PANEL;
        int ink = !active ? Look.OFF : switch (kind) { case STRONG -> Look.INK; case OUTLINE -> Look.AMBER; case PLAIN -> Look.TEXT; };
        int border = isFocused() || (isHovered && kind == Kind.STRONG) ? Look.WHITE : !active || kind == Kind.PLAIN ? Look.LINE : Look.AMBER;
        Look.box(graphics, getX(), getY(), width, height, fill, border);
        Component text = Look.fit(font, kind == Kind.STRONG ? Look.bold(getMessage()) : getMessage(), width - 6);
        Look.text(graphics, font, text, getX() + (width - font.width(text)) / 2, getY() + (height - 8) / 2, ink);
    }
}
