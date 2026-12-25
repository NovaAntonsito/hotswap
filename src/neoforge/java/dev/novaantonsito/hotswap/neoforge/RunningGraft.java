package dev.novaantonsito.hotswap.neoforge;

import dev.novaantonsito.hotswap.neoforge.graft.Graft;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.PreparableReloadListener;

/** What a mod of the experimental mode, and the ones that came inside it, left in the game. */
final class RunningGraft {
    final Graft code;
    /** In the order they started, with the main one first. */
    final List<LoadedMod> mods = new ArrayList<>();
    final Map<ConnectionProtocol, Map<ResourceLocation, Object>> messages = new HashMap<>();
    final List<PreparableReloadListener> reloadListeners = new ArrayList<>();

    RunningGraft(Graft code) { this.code = code; }

    LoadedMod main() { return mods.getFirst(); }

    Set<Module> modules() { return Set.copyOf(code.modules()); }
}
