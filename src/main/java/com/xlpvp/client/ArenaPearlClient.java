package com.xlpvp.client;

import com.xlpvp.main.ArenaPearlTracking.Landing;
import com.xlpvp.main.ArenaTracking;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

public final class ArenaPearlClient {
    private static final int FAST_TRACK_TICKS = 3;
    private static final Map<Integer, RemoteWindow> remoteWindows = new HashMap<>();
    private static WeakReference<LocalPlayer> sessionPlayer = new WeakReference<>(null);
    private static WeakReference<ClientLevel> sessionLevel = new WeakReference<>(null);
    private static int selfUntil;

    private ArenaPearlClient() {}

    public static void receive(Player player, Landing landing) {
        Minecraft game = Minecraft.getInstance();
        LocalPlayer local = game.player;
        if (local == null || player != local || game.level == null || !ArenaTracking.isArenaWorld(local)
                || !landing.dimension().equals(game.level.dimension().location())) return;
        updateSession(local, game.level);
        int now = local.tickCount;
        remoteWindows.values().removeIf(window -> window.until() <= now || window.player().get() == null);

        if (local.getId() == landing.entityId() && local.getUUID().equals(landing.playerId())) {
            selfUntil = now + FAST_TRACK_TICKS;
            for (Player other : game.level.players()) {
                if (!(other instanceof RemotePlayer remote) || remote.isRemoved()) continue;
                var position = remote.getPositionCodec().getBase();
                float yaw = remote.lerpTargetYRot();
                float pitch = remote.lerpTargetXRot();
                snapPosition(remote, position.x, position.y, position.z, yaw, pitch);
                remote.lerpTo(position.x, position.y, position.z, yaw, pitch, 0);
            }
            ClassicPvpInput.invalidateAim();
        } else if (game.level.getEntity(landing.entityId()) instanceof RemotePlayer remote
                && remote.getUUID().equals(landing.playerId())) {
            remoteWindows.put(remote.getId(), new RemoteWindow(new WeakReference<>(remote), now + FAST_TRACK_TICKS, true));
        }
    }

    public static boolean shouldSnap(Entity entity, boolean absolute) {
        Minecraft game = Minecraft.getInstance();
        LocalPlayer local = game.player;
        if (!(entity instanceof RemotePlayer remote) || local == null || !updateSession(local, game.level)
                || entity.level() != game.level) return false;
        int now = local.tickCount;
        RemoteWindow window = remoteWindows.get(remote.getId());
        if (window == null) return now < selfUntil;
        if (now >= window.until() || window.player().get() != remote) {
            remoteWindows.remove(remote.getId());
            return now < selfUntil;
        }
        if (!window.awaitingAbsolute()) return true;
        if (!absolute) return now < selfUntil;
        remoteWindows.put(remote.getId(), new RemoteWindow(window.player(), now + FAST_TRACK_TICKS, false));
        return true;
    }

    public static boolean refreshAttackPick(Minecraft game) {
        LocalPlayer local = game.player;
        if (local == null || !updateSession(local, game.level) || game.getCameraEntity() != local) return false;
        int now = local.tickCount;
        if (now >= selfUntil && remoteWindows.values().stream()
                .noneMatch(window -> now < window.until() && !window.awaitingAbsolute() && window.player().get() != null)) {
            return false;
        }
        game.gameRenderer.pick(1.0F);
        return true;
    }

    public static void snapPosition(Entity entity, double x, double y, double z, float yaw, float pitch) {
        entity.absMoveTo(x, y, z, yaw, pitch);
        entity.setOldPosAndRot();
    }

    private static boolean updateSession(LocalPlayer player, ClientLevel level) {
        if (sessionPlayer.get() == player && sessionLevel.get() == level) return true;
        sessionPlayer = new WeakReference<>(player);
        sessionLevel = new WeakReference<>(level);
        selfUntil = 0;
        remoteWindows.clear();
        return false;
    }

    private record RemoteWindow(WeakReference<RemotePlayer> player, int until, boolean awaitingAbsolute) {}
}
