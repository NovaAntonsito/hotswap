package dev.novaantonsito.hotswap.game;

import com.mojang.blaze3d.platform.InputConstants;
import dev.novaantonsito.hotswap.core.Internals;
import dev.novaantonsito.hotswap.core.Transaction;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;

/** Takes out and puts back the keys of a mod, keeping what the player chose. All on the render thread. */
public final class Keys {
    /** Keys with a modifier, such as Ctrl, are an addition of the loader. */
    public interface Modifiers {
        String of(KeyMapping key);

        void set(KeyMapping key, String modifier, InputConstants.Key code);
    }

    /** Makes one mod add its keys to the options. */
    public interface Mod { void addKeys(Options options); }

    /** Keys chosen by the player, kept while their mod is off. */
    private static final Map<String, String> CHOSEN = new HashMap<>();

    private Keys() {}

    private static Map<String, KeyMapping> all() throws Throwable { return Internals.get(KeyMapping.class, null, "ALL"); }

    /**
     * Asks the mod again which keys it adds, since nothing says who a key belongs to. The mod may
     * answer with new objects and keep those, so the answer is what must go back if the change is undone.
     */
    private static Map<String, KeyMapping> ask(Mod mod) throws Throwable {
        Options options = Minecraft.getInstance().options;
        KeyMapping[] before = options.keyMappings;
        Map<String, KeyMapping> all = new HashMap<>(all());
        try {
            options.keyMappings = new KeyMapping[0];
            mod.addKeys(options);
            Map<String, KeyMapping> keys = new HashMap<>();
            for (KeyMapping key : options.keyMappings) keys.put(key.getName(), key);
            return keys;
        } finally {
            options.keyMappings = before;
            setAll(all);
        }
    }

    private static void setAll(Map<String, KeyMapping> keys) throws Throwable {
        all().clear();
        all().putAll(keys);
        KeyMapping.resetMapping();
    }

    private static void choose(Modifiers modifiers, KeyMapping key, String choice) {
        String[] parts = choice.split(":");
        modifiers.set(key, parts.length > 1 ? parts[1] : "NONE", InputConstants.getKey(parts[0]));
    }

    public static void remove(Mod mod, Modifiers modifiers, Transaction tx) throws Throwable {
        Map<String, KeyMapping> own = ask(mod);
        if (own.isEmpty()) return;
        Options options = Minecraft.getInstance().options;
        KeyMapping[] before = options.keyMappings.clone();
        for (int i = 0; i < before.length; i++) {
            KeyMapping current = own.get(before[i].getName());
            if (current == null) continue;
            String choice = before[i].saveString() + ":" + modifiers.of(before[i]);
            CHOSEN.put(current.getName(), choice);
            if (current != before[i]) choose(modifiers, current, choice);
            before[i] = current;
        }
        Map<String, KeyMapping> all = new HashMap<>(all());
        all.putAll(own);
        tx.step(() -> {
            options.keyMappings = Arrays.stream(before).filter(key -> !own.containsKey(key.getName())).toArray(KeyMapping[]::new);
            all().keySet().removeAll(own.keySet());
            KeyMapping.resetMapping();
        }, () -> {
            options.keyMappings = before;
            setAll(all);
            CHOSEN.keySet().removeAll(own.keySet());
        });
    }

    public static void add(Mod mod, Modifiers modifiers, Transaction tx) throws Throwable {
        Options options = Minecraft.getInstance().options;
        KeyMapping[] before = options.keyMappings;
        Map<String, KeyMapping> all = new HashMap<>(all());
        Map<String, String> chosen = Map.copyOf(CHOSEN);
        tx.step(() -> {
            mod.addKeys(options);
            if (options.keyMappings.length == before.length) return;
            Map<String, String> saved = saved();
            for (int i = before.length; i < options.keyMappings.length; i++) {
                KeyMapping key = options.keyMappings[i];
                String fromThisSession = CHOSEN.remove(key.getName());
                String choice = fromThisSession != null ? fromThisSession : saved.get(key.getName());
                if (choice != null) choose(modifiers, key, choice);
            }
            KeyMapping.resetMapping();
        }, () -> {
            options.keyMappings = before;
            setAll(all);
            CHOSEN.clear();
            CHOSEN.putAll(chosen);
        });
    }

    /** The game saves only the keys of running mods, so the ones of mods left off are added when it closes. */
    public static void saveOfModsLeftOff() throws IOException {
        Map<String, String> saved = saved();
        StringBuilder lines = new StringBuilder();
        CHOSEN.forEach((name, key) -> {
            if (!saved.containsKey(name)) lines.append("key_").append(name).append(':').append(key).append(System.lineSeparator());
        });
        if (!lines.isEmpty()) Files.writeString(file(), lines, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static Path file() { return Minecraft.getInstance().gameDirectory.toPath().resolve("options.txt"); }

    private static Map<String, String> saved() throws IOException {
        Map<String, String> keys = new HashMap<>();
        if (!Files.exists(file())) return keys;
        for (String line : Files.readAllLines(file())) {
            int split = line.indexOf(':');
            if (line.startsWith("key_") && split > 0) keys.put(line.substring(4, split), line.substring(split + 1));
        }
        return keys;
    }
}
