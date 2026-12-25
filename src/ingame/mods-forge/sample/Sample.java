package sample;

import dev.novaantonsito.hotswaptest.Marks;
import java.io.InputStream;
import net.minecraft.client.KeyMapping;
import net.minecraft.commands.Commands;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.event.AddGuiOverlayLayersEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.gui.overlay.ForgeLayeredDraw;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/** The build makes several versions of it, two that work and three that fail, by replacing what is between at signs. */
@Mod("sample")
public class Sample {
    static final int VERSION = @VERSION@;
    static ForgeConfigSpec.IntValue common, server;
    /** Made in the event on purpose, so asking twice gives another object. */
    static KeyMapping key;

    public Sample(FMLJavaModLoadingContext context) throws Exception {
        IEventBus modBus = context.getModEventBus();
        ForgeConfigSpec.Builder a = new ForgeConfigSpec.Builder();
        common = a.defineInRange("number", 7, 0, 100);
        context.registerConfig(ModConfig.Type.COMMON, a.build());
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        server = b.defineInRange("number", 9, 0, 100);
        context.registerConfig(ModConfig.Type.SERVER, b.build());
        // Opens its own jar, which must not stay open.
        try (InputStream in = Sample.class.getResourceAsStream("/assets/sample/lang/en_us.json")) { in.readAllBytes(); }

        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent.Post event) -> {
            Marks.add("lambda" + VERSION);
            if (common.get() == 42) Marks.add("config" + VERSION);
            if (key != null && key.isDown()) Marks.add("key" + VERSION);
            MinecraftForge.EVENT_BUS.post(new Ping());
        });
        MinecraftForge.EVENT_BUS.addListener((RegisterCommandsEvent event) ->
                event.getDispatcher().register(Commands.literal("sample").executes(c -> VERSION * 1000 + server.get())));
        MinecraftForge.EVENT_BUS.register(this);
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(key = new KeyMapping("key.sample.go", 71, "key.categories.misc")));
        modBus.addListener((AddGuiOverlayLayersEvent event) -> {
            ResourceLocation layer = ResourceLocation.parse("sample:layer");
            event.getLayeredDraw().addWithCondition(ForgeLayeredDraw.POST_SLEEP_STACK, layer, (graphics, delta) -> Marks.add("layer" + VERSION), () -> true)
                    .putBelow(ForgeLayeredDraw.POST_SLEEP_STACK, layer, ForgeLayeredDraw.CHAT_OVERLAY);
        });
        modBus.addListener((FMLCommonSetupEvent event) -> event.enqueueWork(() -> Marks.add("setup" + VERSION)));
        modBus.addListener((FMLClientSetupEvent event) -> { if (VERSION == 4) throw new IllegalStateException("bad setup"); });
        if (VERSION == 3) throw new IllegalStateException("bad constructor");
        if (VERSION == 5) hidden(modBus);
    }

    /** Reading the jar cannot find this one: the class is named only by a string. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void hidden(IEventBus modBus) throws ClassNotFoundException {
        Class type = Class.forName("net.minecraftforge.client.event." + "RegisterParticleProvidersEvent");
        modBus.addListener(net.minecraftforge.eventbus.api.EventPriority.NORMAL, false, type, event -> {});
    }

    @SubscribeEvent
    public void instance(TickEvent.ClientTickEvent.Post event) { Marks.add("instance" + VERSION); }

    /** An event of the mod, on top of one of Forge: its listeners must hear this one and nothing else. */
    public static class Ping extends TickEvent {
        public Ping() { super(Type.CLIENT, LogicalSide.CLIENT, Phase.END); }
    }

    @Mod.EventBusSubscriber(modid = "sample")
    public static class Static {
        @SubscribeEvent
        public static void ping(Ping event) { Marks.add("static" + VERSION); }
    }
}
