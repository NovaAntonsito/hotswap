package dev.novaantonsito.hotswap.core;

import java.util.function.Predicate;

/** What a mod says about another one. {@code accepts} tests a version of the other mod. */
public record Dependency(String modId, Kind kind, String range, Predicate<String> accepts) {
    public enum Kind { REQUIRED, OPTIONAL, INCOMPATIBLE }
}
