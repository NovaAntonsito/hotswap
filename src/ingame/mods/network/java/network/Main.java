package network;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

@Mod("network")
public class Main {
    public Main(IEventBus modBus) { modBus.addListener((RegisterPayloadHandlersEvent event) -> event.registrar("1")); }
}
