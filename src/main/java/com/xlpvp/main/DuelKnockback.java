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
        BlockPos below = victim.getBlockPosBelowThatAffectsMyMovement();
        double drag = victim.onGround() ? level.getBlockState(below).getFriction(level, below, victim) * 0.91F : 0.91F;
        Vec3 second = stepTwo(speed, drag, victim.getGravity());
        var f = new Flight(victim, level, victim.position(), victim.getBoundingBox(), victim.server.getTickCount(), speed, second);
        if (!f.clearPath()) return;
        kb.store(victim, f);
        if (DuelTrace.duelActive(victim)) {
            DuelTrace.event(sender, victim, "kb_forecast", "live", kb.session.live,
                    "dx", speed.x, "dy", speed.y, "dz", speed.z,
                    "dx2", second.x, "dy2", second.y, "dz2", second.z);
        }
    }

    static Vec3 stepTwo(Vec3 velocity, double friction, double gravity) {
        Vec3 next = velocity.multiply(friction, 0.98, friction).add(0, -gravity * 0.98, 0);
        // The second tick is uncertain. Limit the additional lead to half a player's width.
        return velocity.add(next.lengthSqr() > 0.09 ? next.normalize().scale(0.30) : next);
    }

    // Re-anchor on ordinary input still in flight. Never add the impulse to a step that already applied it.
    public static void moved(ServerPlayer player) {
        DuelKnockback kb = active(player);
        if (kb == null) return;
        Flight old = kb.flight(player);
        if (old == null) return;
        Vec3 delta = player.position().subtract(old.anchor);
        if (!old.valid(player) || acknowledged(delta, old.velocity)) {
            kb.store(player, null);
            if (DuelTrace.duelActive(player)) {
                DuelTrace.event(player, null, "kb_reconcile", "age", player.server.getTickCount() - old.start,
                        "dx", delta.x, "dy", delta.y, "dz", delta.z);
            }
        } else if (delta.lengthSqr() > 0) {
            Flight updated = new Flight(player, old.level, player.position(), player.getBoundingBox(), old.start, old.velocity, old.second);
            kb.store(player, updated.clearPath() ? updated : null);
        }
    }

    static boolean acknowledged(Vec3 delta, Vec3 impulse) {
        return delta.lengthSqr() > 0.36 || delta.y > 0.08
                || delta.x * impulse.x + delta.z * impulse.z >= impulse.horizontalDistanceSqr() * 0.65;
    }

    private record Flight(ServerPlayer victim, ServerLevel level, Vec3 anchor, AABB box, int start, Vec3 velocity, Vec3 second) {
        boolean clearPath() {
            // Conservative swept volume. No stepping through walls, low ceilings or unloaded chunks.
            AABB path = box.expandTowards(velocity).minmax(box.expandTowards(second));
            return level.hasChunksAt(BlockPos.containing(path.minX, path.minY, path.minZ),
                    BlockPos.containing(path.maxX, path.maxY, path.maxZ))
                    && level.getWorldBorder().isWithinBounds(path) && level.noCollision(victim, path)
                    && !level.containsAnyLiquid(path);
        }

        boolean valid(ServerPlayer player) {
            return player == victim && player.level() == level && player.server.getTickCount() - start <= 2
                    && ordinary(player) && player.getBoundingBox().getYsize() == box.getYsize()
                    && player.getBoundingBox().getXsize() == box.getXsize();
        }

        Vec3 offset(ServerPlayer player) {
            if (!valid(player) || !anchor.equals(player.position())) return Vec3.ZERO;
            return switch (player.server.getTickCount() - start) {
                case 1 -> velocity;
                case 2 -> second;
                default -> Vec3.ZERO; // includes reciprocal hits in the same tick
            };
        }
    }

    private Vec3 offset(ServerPlayer player) {
        Flight f = flight(player);
        return f == null ? Vec3.ZERO : f.offset(player);
    }

    public static Vec3 tracked(Entity entity, Vec3 actual) {
        if (selected == null || !(entity instanceof ServerPlayer player)) return actual;
        DuelKnockback kb = active(player);
        if (kb == null || !kb.session.live) return actual;
        Vec3 shift = kb.offset(player);
        return shift == Vec3.ZERO ? actual : actual.add(shift);
    }

    static boolean allowed(Player attacker, Entity target, double tolerance, boolean trace) {
        if (selected == null || !(attacker instanceof ServerPlayer sender) || !(target instanceof ServerPlayer victim)) return true;
        DuelKnockback kb = active(sender);
        if (kb == null || active(victim) != kb || sender == victim || sender.level() != victim.level()) return true;
        Vec3 origin = kb.offset(sender);
        Vec3 dest = kb.offset(victim);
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
