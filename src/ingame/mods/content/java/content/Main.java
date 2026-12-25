package content;

import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.registries.DeferredRegister;

@Mod("content")
public class Main {
    static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("content");

    public Main(IEventBus modBus) {
        ITEMS.registerSimpleItem("coin", new Item.Properties());
        ITEMS.register(modBus);
    }
}
