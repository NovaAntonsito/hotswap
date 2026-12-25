package mixed.mixin;

import mixed.Report;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Pig.class)
public abstract class PigMixin extends Animal {
    @Unique
    private final Report mixed$report = new Report("pig");

    protected PigMixin(EntityType<? extends Animal> type, Level level) { super(type, level); }

    @Inject(method = "<init>", at = @At("TAIL"))
    private void mixed$made(CallbackInfo callback) { mixed$report.count(); }

    /** Pig does not have this method: it comes from Entity. */
    @Override
    public boolean displayFireAnimation() { return !super.displayFireAnimation() && mixed$report.times == 1; }
}
