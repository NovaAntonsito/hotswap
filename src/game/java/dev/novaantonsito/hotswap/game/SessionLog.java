package dev.novaantonsito.hotswap.game;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.chat.Component;

/** Every step of every change since the game started, for the player to read. Written from several threads. */
public final class SessionLog {
    private static final int MOST = 500;

    /** {@code step} is the end of a translation key. */
    public record Line(LocalTime time, String step, String name, Component text) {}

    private final List<Line> lines = new ArrayList<>();

    synchronized void add(String step, String name, Component text) {
        if (lines.size() == MOST) lines.removeFirst();
        lines.add(new Line(LocalTime.now(), step, name, text));
    }

    void add(String step, String name) { add(step, name, Component.translatable("hotswap.log." + step + ".text")); }

    public synchronized List<Line> lines() { return List.copyOf(lines); }

    synchronized long count(String step) { return lines.stream().filter(line -> line.step.equals(step)).count(); }
}
