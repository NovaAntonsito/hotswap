package dev.novaantonsito.hotswap.forge;

import com.mojang.logging.LogUtils;
import dev.novaantonsito.hotswap.game.DownloadsClient;
import dev.novaantonsito.hotswap.game.HotSwap;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLPaths;

/** Marked as client only in mods.toml, so a dedicated server leaves it out. */
@Mod(HotSwap.ID)
public final class HotSwapMod {
    public HotSwapMod(FMLJavaModLoadingContext context) {
        context.getModEventBus().addListener((RegisterKeyMappingsEvent event) -> event.register(HotSwap.OPEN));
        context.getModEventBus().addListener((FMLLoadCompleteEvent event) -> event.enqueueWork(HotSwapMod::start));
    }

    private static void start() {
        ForgePlatform platform;
        try {
            platform = new ForgePlatform();
        } catch (Throwable t) {
            LogUtils.getLogger().error("HotSwap does not know this version of Forge, so it stays off", t);
            return;
        }
        String version = ModList.get().getModFileById(HotSwap.ID).versionString();
        if (!HotSwap.start(platform, new ForgeRules(), FMLPaths.MODSDIR.get(), version, new HotSwap.Loader("forge", DownloadsClient.CURSEFORGE_FORGE))) return;
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent.Post event) -> HotSwap.onTick());
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, (ScreenEvent.Init.Post event) -> HotSwap.onScreen(event.getScreen(), event::addListener));
        MinecraftForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> HotSwap.onClose());
    }
}
