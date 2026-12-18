package com.xlpvp.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Pose;

public final class ClassicSneakView {
    private ClassicSneakView() {
    }

    public static boolean isOwnView(LocalPlayer player) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.player == player && minecraft.getCameraEntity() == player
                && !player.isPassenger() && !player.isSpectator();
    }

    public static boolean canUse(LocalPlayer player, float partialTick) {
        if (!isOwnView(player) || !player.hasPose(Pose.CROUCHING) || !player.isShiftKeyDown()) {
            return false;
        }

        // The classic viewpoint can be higher than the modern crouching hitbox.
        // Keep the lower vanilla view wherever the player needs that clearance.
        var standingBox = player.getDimensions(Pose.STANDING).makeBoundingBox(player.getPosition(partialTick));
        return !player.level().getBlockCollisions(player, standingBox).iterator().hasNext();
    }

    public static float eyeHeight(LocalPlayer player) {
        return player.getEyeHeight(Pose.STANDING) - 0.08F * player.getScale();
    }
}
