package com.xlpvp.mixin;

import com.xlpvp.main.ClassicPvpHandler;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

@Mixin(LivingEntity.class)
public abstract class LivingEntitySprintMixin {
    @WrapMethod(method = "setSprinting")
    private void xlpvp$resetSprintHit(boolean sprinting, Operation<Void> original) {
        ServerPlayer stopping = !sprinting && (Object) this instanceof ServerPlayer player && player.isSprinting()
                ? player : null;
        original.call(sprinting);
        if (stopping != null && !stopping.isSprinting()) ClassicPvpHandler.onSprintStopped(stopping);
    }
}
