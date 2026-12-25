package content;

import net.minecraft.world.item.Item;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;

@Mod("content")
public class Main {
    static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "content");

    public Main(FMLJavaModLoadingContext context) {
        ITEMS.register("coin", () -> new Item(new Item.Properties()));
        ITEMS.register(context.getModEventBus());
    }
}
