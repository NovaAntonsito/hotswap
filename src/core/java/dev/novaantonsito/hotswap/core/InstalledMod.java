package dev.novaantonsito.hotswap.core;

import java.nio.file.Path;
import java.util.List;

/** A mod the loader has running right now. {@code jar} is null when it does not come from a jar of its own. */
public record InstalledMod(String id, String name, String version, Path jar, List<Dependency> dependencies) {}
