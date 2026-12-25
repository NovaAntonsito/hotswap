package dev.novaantonsito.hotswap.neoforge;

import dev.novaantonsito.hotswap.game.DownloadsClient;
import dev.novaantonsito.hotswap.game.HotSwap;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;

/** Client only: on a dedicated server HotSwap does nothing at all. */
@Mod(value = HotSwap.ID, dist = Dist.CLIENT)
public final class HotSwapMod {
    public HotSwapMod(IEventBus modBus) {
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(HotSwap.OPEN));
        modBus.addListener((FMLLoadCompleteEvent event) -> event.enqueueWork(HotSwapMod::start));
    }

    private static void start() {
        String version = ModList.get().getModFileById(HotSwap.ID).versionString();
        NeoForgeRules rules = new NeoForgeRules();
        if (!HotSwap.start(new NeoForgePlatform(rules), rules, FMLPaths.MODSDIR.get(), version, new HotSwap.Loader("neoforge", DownloadsClient.CURSEFORGE_NEOFORGE))) return;
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> HotSwap.onTick());
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, (ScreenEvent.Init.Post event) -> HotSwap.onScreen(event.getScreen(), event::addListener));
        NeoForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> HotSwap.onClose());
    }
}
