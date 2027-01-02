package com.xlpvp.main;

import com.xlpvp.Core;
import com.xlpvp.trace.DuelTrace;
import java.util.UUID;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

/** Temporary GAPPLEOP trial. Only the tracker and the stricter melee check see the forecast. */
@EventBusSubscriber(modid = Core.MODID)
public final class DuelKnockback {
    // The tracker can run before the first client movement of tick 3 or 4.
    // Waiting for that packet must not extend the extra range check.
    private static final int TRACK_TICKS = 4;
    private static final int REACH_TICKS = 2;
    private static final double SIZE_EPSILON = 1.0e-7;
    private static final double MAX_PENDING_MOVE = 0.70;

    private record Selection(UUID player, boolean live) {}
    private static volatile Selection selected;

    private final Selection session;
    private final UUID first;
    private volatile Flight a, b;

    private DuelKnockback(Selection session, UUID first) {
        this.session = session;
        this.first = first;
    }

    static DuelKnockback begin(UUID first, UUID second, String kit) {
        Selection s = selected;
        return s != null && "GAPPLEOP".equals(kit) && (first.equals(s.player) || second.equals(s.player))
                ? new DuelKnockback(s, first) : null;
    }

    static void select(UUID id, boolean live) {
        var next = new Selection(id, live);
        if (!next.equals(selected)) selected = next;
    }
    static void off() { selected = null; }

    @SubscribeEvent
    public static void commands(RegisterCommandsEvent event) {
        var command = Commands.literal("xlpvpkb").requires(source -> source.hasPermission(2))
                .executes(ctx -> {
                    Selection s = selected;
                    String status = "xlpvpkb off";
                    if (s != null) {
                        var player = ctx.getSource().getServer().getPlayerList().getPlayer(s.player);
                        status = "xlpvpkb " + (s.live ? "test " : "shadow ") +
                                (player == null ? "—" : player.getGameProfile().getName());
                    }
                    String message = status;
                    ctx.getSource().sendSuccess(() -> Component.literal(message), false);
                    return 1;
                })
                .then(Commands.literal("off").executes(ctx -> {
                    off();
                    ctx.getSource().sendSuccess(() -> Component.literal("Прогноз отбрасывания выключен."), false);
                    return 1;
                }));
        for (String mode : new String[]{"shadow", "test"}) {
            command.then(Commands.literal(mode).then(Commands.argument("player", EntityArgument.player()).executes(ctx -> {
                var player = EntityArgument.getPlayer(ctx, "player");
                select(player.getUUID(), mode.equals("test"));
                ctx.getSource().sendSuccess(() -> Component.literal("Режим " + mode + " для обоих участников следующих GAPPLEOP с " +
                        player.getGameProfile().getName() + ". Выключение: /xlpvpkb off"), false);
                return 1;
            })));
        }
        event.getDispatcher().register(command);
    }

    @SubscribeEvent
    public static void stop(ServerStoppingEvent event) { off(); }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        Selection s = selected;
        if (s != null && s.player.equals(event.getEntity().getUUID())) off();
    }

    private static DuelKnockback active(ServerPlayer player) {
        if (selected == null) return null;
        DuelKnockback kb = DuelFeedback.trial(player.getUUID());
        return kb != null && kb.session == selected ? kb : null;
    }

    private Flight flight(ServerPlayer player) {
        return first.equals(player.getUUID()) ? a : b;
    }

    private void store(ServerPlayer player, Flight f) {
        if (first.equals(player.getUUID())) a = f;
        else b = f;
    }

    public static void reset(ServerPlayer player) {
        DuelKnockback kb = active(player);
        if (kb != null) kb.store(player, null);
    }

    private static boolean ordinary(ServerPlayer player) {
        return player.isAlive() && !player.isRemoved() && !player.isSpectator() && !player.isPassenger()
                && !player.isFallFlying() && !player.getAbilities().flying && !player.isSleeping()
                && !player.isInWaterOrBubble() && !player.isInLava() && !player.isNoGravity();
    }

    // Called only after the actual final motion packet (including sprint and plugin changes) was sent.
    public static void sent(Player attacker, ServerPlayer victim, ClientboundSetEntityMotionPacket packet) {
        DuelKnockback kb = active(victim);
        if (kb == null || !(attacker instanceof ServerPlayer sender) || packet.getId() != victim.getId()
                || DuelFeedback.pair(sender, victim) == null || active(sender) != kb || sender.level() != victim.level()) return;
        kb.store(victim, null);
        var players = victim.server.getPlayerList();
        if (players.getPlayer(sender.getUUID()) != sender || players.getPlayer(victim.getUUID()) != victim
                || !ordinary(victim) || !ordinary(sender)) return;

        Vec3 speed = new Vec3(packet.getXa(), packet.getYa(), packet.getZa());
        // Decline atypical motion, falling hits and ambiguous low impulses.
        if (speed.y < 0.1 || speed.y > 0.55 || speed.horizontalDistanceSqr() < 0.0025 || speed.lengthSqr() > 1.6) return;
        var level = victim.serverLevel();
        var f = new Flight(victim, level, victim.position(), victim.getBoundingBox(), victim.server.getTickCount(), speed);
        if (!f.clearPath()) return;
        kb.store(victim, f);
        if (DuelTrace.duelActive(victim)) {
            DuelTrace.event(sender, victim, "kb_forecast", "live", kb.session.live,
                    "dx", speed.x, "dy", speed.y, "dz", speed.z,
                    "trackTicks", TRACK_TICKS, "reachTicks", REACH_TICKS);
        }
    }

    // Re-anchor on ordinary input still in flight. Never add the impulse to a step that already applied it.
    public static void moved(ServerPlayer player) {
        DuelKnockback kb = active(player);
        if (kb == null) return;
        Flight old = kb.flight(player);
        if (old == null) return;
        Vec3 delta = player.position().subtract(old.anchor);
        int age = player.server.getTickCount() - old.start;
        String reason = age > TRACK_TICKS ? "timeout"
                : !old.valid(player) ? "state" : motionEnd(delta, old.velocity);
        if (reason == null) {
            if (delta.lengthSqr() == 0) return;
            Flight updated = new Flight(player, old.level, player.position(), player.getBoundingBox(), old.start, old.velocity);
            if (updated.clearPath()) {
                kb.store(player, updated);
                return;
            }
            reason = "obstacle";
        }
        kb.store(player, null);
        if (DuelTrace.duelActive(player)) {
            DuelTrace.event(player, null, "kb_reconcile", "age", age, "reason", reason,
                    "dx", delta.x, "dy", delta.y, "dz", delta.z);
        }
    }

    static String motionEnd(Vec3 delta, Vec3 impulse) {
        // Walking and jumps can already be in flight. A normal first knockback step
        // preserves the packet's quantized Y even when steering changes X and Z.
        if (Math.abs(delta.y - impulse.y) <= 1.0e-6) return "confirmed";
        // Abandon an ambiguous large step (e.g. a simultaneous sprint jump).
        if (delta.lengthSqr() > MAX_PENDING_MOVE * MAX_PENDING_MOVE) return "large_move";
        return null;
    }

    static boolean sameSize(AABB a, AABB b) {
        // Subtracting translated box edges loses a few low bits, even on flat ground.
        return Math.abs(a.getXsize() - b.getXsize()) <= SIZE_EPSILON
                && Math.abs(a.getYsize() - b.getYsize()) <= SIZE_EPSILON
                && Math.abs(a.getZsize() - b.getZsize()) <= SIZE_EPSILON;
    }

    private record Flight(ServerPlayer victim, ServerLevel level, Vec3 anchor, AABB box, int start, Vec3 velocity) {
        boolean clearPath() {
            // Conservative swept volume. No stepping through walls, low ceilings or unloaded chunks.
            AABB path = box.expandTowards(velocity);
            return level.hasChunksAt(BlockPos.containing(path.minX, path.minY, path.minZ),
                    BlockPos.containing(path.maxX, path.maxY, path.maxZ))
                    && level.getWorldBorder().isWithinBounds(path) && level.noCollision(victim, path)
                    && !level.containsAnyLiquid(path);
        }

        boolean valid(ServerPlayer player) {
            return player == victim && player.level() == level && ordinary(player)
                    && sameSize(box, player.getBoundingBox());
        }
    }

    private Vec3 offset(ServerPlayer player, int maxAge) {
        Flight f = flight(player);
        if (f == null) return Vec3.ZERO;
        int age = player.server.getTickCount() - f.start;
        // Keep one step relative to the newest anchor. Never advance a second time
        // or shift reciprocal attacks in the tick that generated the impulse.
        if (age <= 0 || age > maxAge || !f.valid(player) || !f.anchor.equals(player.position())) return Vec3.ZERO;
        return f.velocity;
    }

    public static Vec3 tracked(Entity entity, Vec3 actual) {
        if (selected == null || !(entity instanceof ServerPlayer player)) return actual;
        DuelKnockback kb = active(player);
        if (kb == null || !kb.session.live) return actual;
        Vec3 shift = kb.offset(player, TRACK_TICKS);
        return shift == Vec3.ZERO ? actual : actual.add(shift);
    }

    static boolean allowed(Player attacker, Entity target, double tolerance, boolean trace) {
        if (selected == null || !(attacker instanceof ServerPlayer sender) || !(target instanceof ServerPlayer victim)) return true;
        DuelKnockback kb = active(sender);
        if (kb == null || active(victim) != kb || sender == victim || sender.level() != victim.level()) return true;
        Vec3 origin = kb.offset(sender, REACH_TICKS);
        Vec3 dest = kb.offset(victim, REACH_TICKS);
        if (origin == Vec3.ZERO && dest == Vec3.ZERO) return true;
        AABB shifted = victim.getBoundingBox().move(dest.subtract(origin));
        boolean pass = sender.canInteractWithEntity(shifted, tolerance);
        if (trace) {
            DuelTrace.event(sender, victim, "kb_reach", "live", kb.session.live, "pass", pass,
                    "locked", ClassicPvpHandler.isClassicPvpHitLocked(victim), "usingItem", sender.isUsingItem(),
                    "distanceToBox", Math.sqrt(shifted.distanceToSqr(sender.getEyePosition())));
        }
        return !kb.session.live || pass;
    }
}
