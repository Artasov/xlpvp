package com.xlpvp.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ItemInHandRenderer.class)
public abstract class ClassicSwordSwingMixin {
    @Shadow private ItemStack mainHandItem;

    @Unique
    private static boolean xlpvp$isSword(ItemStack stack) {
        return stack.getItem() instanceof SwordItem || stack.is(ItemTags.SWORDS);
    }

    // Only remove the cooldown dip in the renderer. The slot-change and busy-hand
    // checks in tick() still lower the item when it is actually put away.
    @ModifyExpressionValue(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/player/LocalPlayer;getAttackStrengthScale(F)F"))
    private float xlpvp$keepSwordRaised(float strength) {
        return xlpvp$isSword(mainHandItem) ? 1.0F : strength;
    }

    @WrapOperation(method = "renderArmWithItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;applyItemArmAttackTransform(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/entity/HumanoidArm;F)V"))
    private void xlpvp$shapeSwordSwing(ItemInHandRenderer renderer, PoseStack pose, HumanoidArm arm, float swing,
                                       Operation<Void> rotate, @Local(argsOnly = true) ItemStack stack) {
        if (swing <= 0 || swing >= 1 || !xlpvp$isSword(stack)) {
            rotate.call(renderer, pose, arm, swing);
            return;
        }

        // Advance the rendered pose so the blade is already returning when a rapid swing can restart.
        float phase = swing * (1.7F - .7F * swing);
        float side = arm == HumanoidArm.RIGHT ? 1 : -1;
        float vanillaArc = Mth.sqrt(swing) * Mth.PI;
        float swordArc = Mth.sqrt(phase) * Mth.PI;
        float forward = Mth.sin(phase * Mth.PI);

        // Replace the translation already applied by vanilla before turning the wrist.
        pose.translate(side * (.4F * Mth.sin(vanillaArc) - .09F * Mth.sin(swordArc)),
                .2F * (Mth.sin(2 * swordArc) - Mth.sin(2 * vanillaArc)) + .085F * forward * forward,
                .2F * Mth.sin(swing * Mth.PI) - .12F * forward);
        rotate.call(renderer, pose, arm, phase);
    }
}
