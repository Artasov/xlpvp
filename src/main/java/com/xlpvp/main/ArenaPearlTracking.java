package com.xlpvp.main;

import com.xlpvp.Core;
import com.xlpvp.client.ArenaPearlClient;
import com.xlpvp.mixin.ChunkMapPearlTrackingAccessor;
import com.xlpvp.mixin.TrackedEntityPearlPositionAccessor;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.HandlerThread;

@EventBusSubscriber(modid = Core.MODID, bus = EventBusSubscriber.Bus.MOD)
public final class ArenaPearlTracking {
    private ArenaPearlTracking() {}

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().executesOn(HandlerThread.MAIN)
                .playToClient(Landing.TYPE, Landing.CODEC, (landing, context) -> ArenaPearlClient.receive(context.player(), landing));
    }

    public static void landed(ServerPlayer player) {
        if (!ArenaTracking.isArenaWorld(player) || !player.isAlive() || player.isSpectator() || player.isPassenger()) return;
        var level = player.serverLevel();
        var chunkMap = level.getChunkSource().chunkMap;
        var landing = new Landing(level.dimension().location(), player.getId(), player.getUUID());
        send(player, landing);

        Object tracked = ((ChunkMapPearlTrackingAccessor) chunkMap).xlpvp$trackedEntities().get(player.getId());
        if (!(tracked instanceof TrackedEntityPearlPositionAccessor accessor)) return;
        for (var watcher : chunkMap.getPlayersWatching(player)) {
            send(watcher, landing);
        }
        // Signal the transition before vanilla broadcasts its absolute packet and resets the delta baseline.
        ((PositionSender) accessor.xlpvp$serverEntity()).xlpvp$sendPearlPosition();
    }

    private static void send(ServerPlayer player, Landing landing) {
        var connection = player.connection;
        // Arena bots can accept pearl teleports without having a real channel.
        if (connection != null && connection.getConnection().isConnected() && connection.isAcceptingMessages()
                && connection.hasChannel(Landing.TYPE)) {
            connection.send(landing);
        }
    }

    public interface PositionSender {
        void xlpvp$sendPearlPosition();
    }

    public record Landing(ResourceLocation dimension, int entityId, UUID playerId) implements CustomPacketPayload {
        private static final Type<Landing> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Core.MODID, "arena_pearl_landing"));
        private static final StreamCodec<ByteBuf, Landing> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, Landing::dimension,
                ByteBufCodecs.VAR_INT, Landing::entityId,
                UUIDUtil.STREAM_CODEC, Landing::playerId,
                Landing::new);

        @Override
        public Type<Landing> type() { return TYPE; }
    }
}
