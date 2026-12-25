package dev.novaantonsito.hotswap.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * The switch of the experimental mode, which also changes mods with mixins. Off unless the player turns it on,
 * and only read when the game starts, because part of it has to run before the first class of the game.
 */
public final class Experiment {
    /** {@code UNSUPPORTED}: this loader has none. {@code FAILED}: asked for, but this Java did not allow it. */
    public enum State { UNSUPPORTED, OFF, ON, FAILED }

    private static final String KEY = "experimental-mixins";
    private static volatile State state = State.UNSUPPORTED;
    private static Path file;

    private Experiment() {}

    /** Called once, by a loader that has the mode. */
    public static void starting(Path settings) {
        file = settings;
        state = State.OFF;
    }

    public static void started(boolean worked) { state = worked ? State.ON : State.FAILED; }

    /** How it is in this session, whatever was asked for the next one. */
    public static State state() { return state; }

    public static boolean isOn() { return state == State.ON; }

    /** What the next start will do. A file that cannot be read counts as off. */
    public static boolean wanted() {
        if (file == null || !Files.isRegularFile(file)) return false;
        try (var in = Files.newBufferedReader(file)) {
            Properties settings = new Properties();
            settings.load(in);
            return Boolean.parseBoolean(settings.getProperty(KEY));
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    public static void want(boolean on) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "# Also changes mods with mixins without a restart. Read when the game starts.\n" + KEY + "=" + on + "\n");
    }
}
