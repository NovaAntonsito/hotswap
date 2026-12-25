package network;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.ChannelBuilder;

@Mod("network")
public class Main {
    public Main() { ChannelBuilder.named("network:main").simpleChannel(); }
}
