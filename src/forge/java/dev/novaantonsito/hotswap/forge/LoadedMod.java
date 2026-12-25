package dev.novaantonsito.hotswap.forge;

import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.loading.moddiscovery.ModFile;

/** A running mod. {@code live} means HotSwap loaded it, with a class loader of its own. */
record LoadedMod(ModFile file, ModContainer container, Module module, boolean live) {
    String id() { return container.getModId(); }
}
