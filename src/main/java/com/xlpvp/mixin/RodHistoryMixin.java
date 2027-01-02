package com.xlpvp.mixin;

import com.xlpvp.main.RodLagCompensation;
import com.xlpvp.main.DuelKnockback;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class RodHistoryMixin implements RodLagCompensation.Holder {
    @Shadow public ServerPlayer player;
    @Unique private final RodLagCompensation.History xlpvp$history = new RodLagCompensation.History();

    @Override
    public RodLagCompensation.History xlpvp$rodHistory() {
        return xlpvp$history;
    }

    // Even a short pearl or position correction must end the previous movement history.
    @Inject(method = "teleport(DDDFFLjava/util/Set;)V", at = @At("HEAD"))
    private void xlpvp$resetRodHistory(CallbackInfo ci) {
        xlpvp$history.reset(player);
        DuelKnockback.reset(player);
    }

    @Inject(method = "handleMovePlayer", at = @At("RETURN"))
    private void xlpvp$reconcile(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        if (packet.hasPosition()) DuelKnockback.moved(player);
    }
}
