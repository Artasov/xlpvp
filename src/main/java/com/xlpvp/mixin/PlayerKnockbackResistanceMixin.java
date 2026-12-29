package com.xlpvp.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Keep item data intact while ignoring resistance on all player entities. */
@Mixin(LivingEntity.class)
abstract class PlayerKnockbackResistanceMixin {
    @ModifyReturnValue(method = "getAttributeValue", at = @At("RETURN"), require = 1)
    private double xlpvp$playerResistance(double value, Holder<Attribute> attribute) {
        // Arena bots use ServerPlayer too. Vanilla knockback and bot predictions read this same value.
        return attribute == Attributes.KNOCKBACK_RESISTANCE && (Object) this instanceof Player
                ? 0.0D : value;
    }
}
