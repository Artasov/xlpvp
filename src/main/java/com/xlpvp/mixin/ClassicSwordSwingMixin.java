package com.xlpvp.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ItemInHandRenderer.class)
public abstract class ClassicSwordSwingMixin {
    @Shadow private ItemStack mainHandItem;
    @Shadow protected abstract void applyItemArmTransform(PoseStack pose, HumanoidArm arm, float equip);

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
            target = "Lnet/neoforged/neoforge/client/extensions/common/IClientItemExtensions;applyForgeHandTransform(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/player/LocalPlayer;Lnet/minecraft/world/entity/HumanoidArm;Lnet/minecraft/world/item/ItemStack;FFF)Z"))
    private boolean xlpvp$swingSword(IClientItemExtensions extension, PoseStack pose, LocalPlayer player,
                                      HumanoidArm arm, ItemStack stack, float partial, float equip, float swing,
                                      Operation<Boolean> original) {
        if (original.call(extension, pose, player, arm, stack, partial, equip, swing)) return true;
        if (swing <= 0 || swing >= 1 || !xlpvp$isSword(stack) || player.isAutoSpinAttack()) return false;
        var hand = arm == player.getMainArm() ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        if (player.isUsingItem() && player.getUsedItemHand() == hand) return false;

        // The interpolated vanilla swing clock keeps haste and repeated attacks in sync.
        // A repeated attack can restart halfway through the swing. By then the
        // blade should already be halfway back on the wielding side.
        float side = arm == HumanoidArm.RIGHT ? 1 : -1;
        float phase = swing * (2 - swing);
        float cut = Mth.square(Mth.sin(phase * Mth.PI));
        float lift = cut * (.072F + .068F * Mth.cos(phase * Mth.PI));
        applyItemArmTransform(pose, arm, equip);
        pose.translate(-side * .15F * cut, lift, -.105F * cut);
        pose.mulPose(Axis.YP.rotationDegrees(-side * 8 * cut));
        pose.mulPose(Axis.XP.rotationDegrees(-23 * cut));
        pose.mulPose(Axis.ZP.rotationDegrees(side * 37 * cut));
        // Roll around the raised blade so flat handheld models show their face at contact.
        pose.mulPose(Axis.YP.rotationDegrees(side * 28 * cut));
        return true;
    }
}
