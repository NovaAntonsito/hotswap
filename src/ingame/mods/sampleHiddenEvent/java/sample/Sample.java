package sample;

import dev.novaantonsito.hotswaptest.Marks;
import net.minecraft.client.KeyMapping;
import net.minecraft.commands.Commands;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

@Mod("sample")
public class Sample {
    static final int VERSION = 5;
    static ModConfigSpec.IntValue common, server;
    /** Made in the event on purpose, so asking twice gives another object. */
    static KeyMapping key;

    public Sample(IEventBus modBus, ModContainer container) {
        ModConfigSpec.Builder a = new ModConfigSpec.Builder();
        common = a.defineInRange("number", 7, 0, 100);
        container.registerConfig(ModConfig.Type.COMMON, a.build());
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        server = b.defineInRange("number", 9, 0, 100);
        container.registerConfig(ModConfig.Type.SERVER, b.build());

        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> {
            Marks.add("lambda" + VERSION);
            if (common.get() == 42) Marks.add("config" + VERSION);
            if (key != null && key.isDown()) Marks.add("key" + VERSION);
        });
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) ->
                event.getDispatcher().register(Commands.literal("sample").executes(c -> VERSION * 1000 + server.get())));
        NeoForge.EVENT_BUS.register(this);
        modBus.addListener((RegisterKeyMappingsEvent event) -> event.register(key = new KeyMapping("key.sample.go", 71, "key.categories.misc")));
        modBus.addListener((RegisterGuiLayersEvent event) ->
                event.registerAboveAll(ResourceLocation.parse("sample:layer"), (graphics, delta) -> Marks.add("layer" + VERSION)));
        modBus.addListener((FMLCommonSetupEvent event) -> event.enqueueWork(() -> Marks.add("setup" + VERSION)));
        modBus.addListener((FMLClientSetupEvent event) -> {  });
        hidden(modBus);
    }

    /** Reading the jar cannot find this one: the class is named only by a string. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void hidden(IEventBus modBus) {
        try {
            Class type = Class.forName("net.neoforged.neoforge.client.event." + "RegisterParticleProvidersEvent");
            modBus.addListener(net.neoforged.bus.api.EventPriority.NORMAL, false, type, event -> {});
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    @SubscribeEvent
    public void instance(ClientTickEvent.Post event) { Marks.add("instance" + VERSION); }

    @EventBusSubscriber(modid = "sample")
    static class Static {
        @SubscribeEvent
        static void tick(ClientTickEvent.Post event) { Marks.add("static" + VERSION); }
    }
}
