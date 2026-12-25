package mixed;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Has one of everything that needed a restart before the experimental mode. Version 3 fails once it is already in. */
@Mod("mixed")
public class Mixed {
    static final int VERSION = @VERSION@;
    static volatile String answer = "";
    static volatile boolean reloaded;

    public record Hello(String text) implements CustomPacketPayload {
        static final Type<Hello> TYPE = new Type<>(ResourceLocation.parse("mixed:hello"));
        static final StreamCodec<RegistryFriendlyByteBuf, Hello> CODEC = StreamCodec.composite(ByteBufCodecs.STRING_UTF8, Hello::text, Hello::new);

        @Override
        public Type<Hello> type() { return TYPE; }
    }

    public Mixed(IEventBus modBus) {
        modBus.addListener((RegisterPayloadHandlersEvent event) -> event.registrar("" + VERSION).playBidirectional(Hello.TYPE, Hello.CODEC, Mixed::arrived));
        modBus.addListener((RegisterClientReloadListenersEvent event) -> event.registerReloadListener((ResourceManagerReloadListener) resources -> reloaded = true));
        modBus.addListener((FMLClientSetupEvent event) -> { if (VERSION == 3) throw new IllegalStateException("on purpose"); });
    }

    private static void arrived(Hello hello, IPayloadContext context) {
        if (context.flow().isServerbound()) context.reply(new Hello(hello.text() + ">server" + VERSION));
        else answer = hello.text() + ">client" + VERSION;
    }

    public static void send() {
        answer = "";
        PacketDistributor.sendToServer(new Hello("hello"));
    }
}
