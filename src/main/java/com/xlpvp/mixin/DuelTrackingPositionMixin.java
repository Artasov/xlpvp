package com.xlpvp.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.xlpvp.main.DuelKnockback;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Both tracker deltas and absolute packets read this point. The movement authority stays untouched. */
@Mixin(Entity.class)
public abstract class DuelTrackingPositionMixin {
    @ModifyReturnValue(method = "trackingPosition", at = @At("RETURN"))
    private Vec3 xlpvp$trackedPosition(Vec3 actual) {
        return DuelKnockback.tracked((Entity) (Object) this, actual);
    }
}
