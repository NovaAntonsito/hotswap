package mixed.mixin;

import java.util.ArrayList;
import java.util.List;
import mixed.Backpack;
import mixed.Report;
import mixed.Service;
import net.minecraft.world.entity.player.Inventory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Inventory.class)
public abstract class InventoryMixin implements Backpack {
    @Unique
    private final List<String> mixed$items = new ArrayList<>(List.of("first"));
    @Unique
    private int mixed$ticks;
    @Unique
    private static final String MIXED$MARK = "mark-" + Service.FOUND;

    @Override
    public int mixed$count() { return mixed$items.size(); }

    @Override
    public void mixed$add(String item) { mixed$items.add(item); }

    @Inject(method = "tick", at = @At("HEAD"))
    private void mixed$tick(CallbackInfo callback) {
        mixed$ticks++;
        Runnable task = () -> Report.tick(MIXED$MARK, mixed$ticks);
        task.run();
        new Object() {
            void run() { Report.anonymous(mixed$ticks); }
        }.run();
    }
}
