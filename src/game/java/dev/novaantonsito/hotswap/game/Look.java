package dev.novaantonsito.hotswap.game;

import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix4f;

/** Colours, letters and boxes shared by every screen. */
final class Look {
    static final int DARK = 0xFF0B0F13, PANEL = 0xFF12171D, BOX = 0xFF232C36, LINE = 0xFF2F3944, EDGE = 0xFF4A5663;
    static final int AMBER = 0xFFFFB82E, INK = 0xFF14100A;
    static final int WHITE = 0xFFF1F4F7, TEXT = 0xFFC3CCD6, DIM = 0xFF9AA7B4, OFF = 0xFF66717D;
    static final int GREEN = 0xFF7EE2A0, RED = 0xFFFF9D7A;

    /** Styles for {@link #font}: plain text is the regular weight. */
    static final Style BOLD = Style.EMPTY.withFont(id("bold")), TITLE = Style.EMPTY.withFont(id("title"));

    private Look() {}

    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("hotswap", path); }

    /** The monospaced letters, made for {@code pixels} screen pixels in each unit so they stay sharp. */
    static Font font(Function<ResourceLocation, FontSet> fonts, int pixels) {
        if (fonts == null) return Minecraft.getInstance().font;
        ResourceLocation regular = id("regular_" + pixels), bold = id("bold_" + pixels), title = id("title_" + pixels);
        return new Font(name -> fonts.apply(name.equals(BOLD.getFont()) ? bold : name.equals(TITLE.getFont()) ? title
                : name.equals(Style.DEFAULT_FONT) ? regular : name), false) {
            // Vanilla widgets ask for a shadow, which blurs letters this small.
            @Override
            public int drawInBatch(String text, float x, float y, int color, boolean shadow, Matrix4f matrix, MultiBufferSource buffer, DisplayMode mode, int background, int light, boolean bidirectional) {
                return super.drawInBatch(text, x, y, color, false, matrix, buffer, mode, background, light, bidirectional);
            }

            @Override
            public int drawInBatch(FormattedCharSequence text, float x, float y, int color, boolean shadow, Matrix4f matrix, MultiBufferSource buffer, DisplayMode mode, int background, int light) {
                return super.drawInBatch(text, x, y, color, false, matrix, buffer, mode, background, light);
            }
        };
    }

    static Component bold(String text) { return Component.literal(text).withStyle(BOLD); }

    static Component bold(Component text) { return text.copy().withStyle(BOLD); }

    static void box(GuiGraphics graphics, int x, int y, int width, int height, int fill, int border) {
        graphics.fill(x, y, x + width, y + height, fill);
        graphics.renderOutline(x, y, width, height, border);
    }

    static void text(GuiGraphics graphics, Font font, Component text, int x, int y, int color) { graphics.drawString(font, text, x, y, color, false); }

    /** One line, ending in dots when it does not fit. */
    static Component fit(Font font, Component text, int width) {
        if (font.width(text) <= width) return text;
        String dots = "...";
        return Component.literal(font.substrByWidth(text, width - font.width(dots)).getString() + dots).withStyle(text.getStyle());
    }
}
