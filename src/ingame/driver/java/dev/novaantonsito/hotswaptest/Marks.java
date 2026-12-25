package dev.novaantonsito.hotswaptest;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Where the sample mods write down that their code ran. */
public final class Marks {
    private static final Map<String, Integer> COUNTS = new ConcurrentHashMap<>();

    private Marks() {}

    public static void add(String name) { COUNTS.merge(name, 1, Integer::sum); }

    static void clear() { COUNTS.clear(); }

    static Map<String, Integer> get() { return Map.copyOf(COUNTS); }
}
