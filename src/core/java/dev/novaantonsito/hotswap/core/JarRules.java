package dev.novaantonsito.hotswap.core;

import java.util.List;
import java.util.Set;

/** What a loader can and cannot do with a jar once the game is running. */
public interface JarRules {
    /** Path of the file that describes the mods, such as {@code META-INF/neoforge.mods.toml}. */
    String metadataPath();

    /** Files that only work when they are present at startup, with the reason to show. */
    List<StartupFile> startupFiles();

    /** Folders inside {@code data/<namespace>/} the game only reads when it opens a world. */
    Set<String> worldDataFolders();

    /** Methods that change the game for good, as {@code owner/Name.method}. */
    Set<String> permanentCalls();

    /** Null when the class can be used live. {@code className} uses dots. */
    Reason forbiddenType(String className);

    /** Null unless another mod looks for classes marked like this one when the game starts, as JEI does with plugins. */
    Reason annotation(String className);

    record StartupFile(String prefix, Reason reason) {}
}
