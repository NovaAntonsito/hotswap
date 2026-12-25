package dev.novaantonsito.hotswap.core;

import java.util.List;

/** Why something cannot be done live. {@code key} is a translation key and {@code args} fills it in. */
public record Reason(String key, List<String> args) {
    public static Reason of(String key, String... args) {
        return new Reason("hotswap.reason." + key, List.of(args));
    }
}
