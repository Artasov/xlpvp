package com.xlpvp.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.xlpvp.client.ClassicSneakView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.entity.Pose;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(PlayerRenderer.class)
public abstract class ClassicSneakPlayerRendererMixin {
    @ModifyExpressionValue(method = "getRenderOffset(Lnet/minecraft/client/player/AbstractClientPlayer;F)Lnet/minecraft/world/phys/Vec3;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/AbstractClientPlayer;isCrouching()Z"))
    private boolean xlpvp$applyDefaultCrouchOffset(boolean crouching, AbstractClientPlayer player, float partialTick) {
        if (!crouching || !(player instanceof LocalPlayer localPlayer)
                || Minecraft.getInstance().options.getCameraType().isFirstPerson()
                || !ClassicSneakView.isOwnView(localPlayer)) {
            return crouching;
        }

        // The classic renderer lowered other players, but skipped that translation for its own player.
        // The cached crouch flag can stay true for a tick after the pose becomes standing.
        return !localPlayer.hasPose(Pose.STANDING) && !ClassicSneakView.canUse(localPlayer, partialTick);
    }
}
