package com.xlpvp.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.xlpvp.main.ArenaPearlTracking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ThrownEnderpearl;
import net.minecraft.world.level.portal.DimensionTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ThrownEnderpearl.class)
public abstract class EnderPearlTrackingMixin {
    @WrapOperation(method = "onHit", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/world/entity/Entity;changeDimension(Lnet/minecraft/world/level/portal/DimensionTransition;)Lnet/minecraft/world/entity/Entity;"))
    private Entity xlpvp$trackActualPearlLanding(Entity entity, DimensionTransition transition, Operation<Entity> teleport) {
        var previousLevel = entity.level();
        var previousPosition = entity.position();
        Entity moved = teleport.call(entity, transition);
        if (moved == entity && entity instanceof ServerPlayer player
                && previousLevel == player.level() && !previousPosition.equals(player.position())) {
            ArenaPearlTracking.landed(player);
        }
        return moved;
    }
}
