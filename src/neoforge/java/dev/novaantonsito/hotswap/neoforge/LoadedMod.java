package dev.novaantonsito.hotswap.neoforge;

import net.neoforged.fml.ModContainer;
import net.neoforged.fml.loading.moddiscovery.ModFile;

/**
 * A running mod. {@code live} means HotSwap loaded it, with a class loader of its own. {@code graft} is null
 * except in the experimental mode, for a mod that changes the game itself.
 */
record LoadedMod(ModFile file, ModContainer container, Module module, boolean live, RunningGraft graft) {
    /** Whether this one came inside another mod and leaves with it. */
    boolean insideAnother() { return graft != null && graft.main().container() != container; }

    String id() { return container.getModId(); }
}
