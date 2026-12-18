package com.xlpvp.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.xlpvp.client.ClassicSneakView;
import net.minecraft.client.Camera;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.BlockGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(Camera.class)
public abstract class ClassicSneakCameraMixin {
    @Shadow private float eyeHeight;
    @Shadow private float eyeHeightOld;
    @Unique private LocalPlayer xlpvp$classicSneakingPlayer;

    // Camera.setup positions the eyes before checking the third-person camera distance.
    @ModifyExpressionValue(method = "setup", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/Mth;lerp(FFF)F"))
    private float xlpvp$classicSneakHeight(float vanillaHeight, BlockGetter level, Entity entity,
                                           boolean detached, boolean mirrored, float partialTick) {
        if (entity instanceof LocalPlayer player) {
            if (ClassicSneakView.canUse(player, partialTick)) {
                xlpvp$classicSneakingPlayer = player;
                return ClassicSneakView.eyeHeight(player);
            }
            if (xlpvp$classicSneakingPlayer == player && player.hasPose(Pose.STANDING)
                    && ClassicSneakView.isOwnView(player)) {
                // Avoid a second dip from the vanilla interpolation after releasing Shift.
                xlpvp$classicSneakingPlayer = null;
                eyeHeightOld = eyeHeight = player.getEyeHeight();
                return eyeHeight;
            }
        }
        xlpvp$classicSneakingPlayer = null;
        return vanillaHeight;
    }
}
