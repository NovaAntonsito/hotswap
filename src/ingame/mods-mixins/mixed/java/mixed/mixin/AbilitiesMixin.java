package mixed.mixin;

import net.minecraft.world.entity.player.Abilities;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(Abilities.class)
public class AbilitiesMixin {
    @Shadow
    private float walkingSpeed;

    /**
     * @author HotSwap
     * @reason a test
     */
    @Overwrite
    public float getWalkingSpeed() { return walkingSpeed + @VERSION@0; }
}
