package dev.novaantonsito.hotswaptest;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.common.Mod;

@Mod("hotswaptest")
public final class Main {
    public Main() {
        if (Driver.SCENARIO == null) return;
        Driver driver = new Driver();
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent.Post event) -> driver.onTick());
    }
}
