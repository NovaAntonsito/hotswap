package dev.novaantonsito.hotswaptest;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = "hotswaptest", dist = Dist.CLIENT)
public final class Main {
    public Main() {
        if (Driver.SCENARIO == null) return;
        Driver driver = new Driver();
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> driver.onTick());
    }
}
