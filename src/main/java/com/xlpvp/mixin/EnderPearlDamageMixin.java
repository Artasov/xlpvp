package com.xlpvp.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ThrownEnderpearl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ThrownEnderpearl.class)
public abstract class EnderPearlDamageMixin {
    @WrapOperation(method = "onHit", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;hurt(Lnet/minecraft/world/damagesource/DamageSource;F)Z"))
    private boolean xlpvp$preserveHitCooldown(Entity owner, DamageSource source, float amount,
                                             Operation<Boolean> hurt) {
        if (!(owner instanceof ServerPlayer player)) return hurt.call(owner, source, amount);
        var damageState = (LivingEntityHurtAccessor) player;
        int invulnerableTime = player.invulnerableTime;
        float lastHurt = damageState.xlpvp$getLastHurt();
        try {
            return hurt.call(owner, source, amount);
        } finally {
            // Pearl landing still hurts through vanilla, without changing the prior hit cooldown.
            player.invulnerableTime = invulnerableTime;
            damageState.xlpvp$setLastHurt(lastHurt);
        }
    }
}
