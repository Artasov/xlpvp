package com.xlpvp.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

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

    // Vanilla still uses the classic rising arc, forward stroke and delayed wrist turn.
    // Offset the grip before that rotation, leaving the full swing clock and item hooks intact.
    @Inject(method = "renderArmWithItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;applyItemArmAttackTransform(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/entity/HumanoidArm;F)V"))
    private void xlpvp$positionSwing(AbstractClientPlayer player, float partial, float pitch, InteractionHand hand,
                                     float swing, ItemStack stack, float equip, PoseStack pose,
                                     MultiBufferSource buffers, int light, CallbackInfo ci) {
        if (swing <= 0 || swing >= 1 || !xlpvp$isSword(stack)) return;
        HumanoidArm arm = hand == InteractionHand.MAIN_HAND ? player.getMainArm() : player.getMainArm().getOpposite();
        float side = arm == HumanoidArm.RIGHT ? 1 : -1;
        // Counter part of the 0.4 inward sweep. Lift only the low pass on the way back.
        float inward = Mth.sin(Mth.sqrt(swing) * Mth.PI);
        float reach = Mth.sin(swing * Mth.PI);
        pose.translate(side * .31F * inward, .085F * reach * reach, 0);
    }
}
