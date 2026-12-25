package mixed.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LivingEntity.class)
public interface LivingAccess {
    @Accessor("lastHurt")
    float mixed$getLastHurt();

    @Accessor("lastHurt")
    void mixed$setLastHurt(float hurt);

    @Invoker("getJumpPower")
    float mixed$jump();
}
