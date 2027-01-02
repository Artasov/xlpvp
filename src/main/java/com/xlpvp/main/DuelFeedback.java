package com.xlpvp.main;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.ObjDoubleConsumer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/** Server-only arena scope. The plugin receives combat events even when file recording is off. */
public final class DuelFeedback {
    private static final ConcurrentHashMap<UUID, Pair> PAIRS = new ConcurrentHashMap<>();

    private DuelFeedback() {}

    public static Runnable watch(UUID first, UUID second, BiConsumer<UUID, String> signal, ObjDoubleConsumer<UUID> hit) {
        return watch(first, second, signal, hit, "");
    }

    public static Runnable watch(UUID first, UUID second, BiConsumer<UUID, String> signal, ObjDoubleConsumer<UUID> hit, String kit) {
        Pair p = new Pair(first, second, signal, hit);
        p.kit = kit;
        if (first.equals(second) || PAIRS.putIfAbsent(first, p) != null) throw new IllegalStateException("Already playing");
        if (PAIRS.putIfAbsent(second, p) != null) {
            PAIRS.remove(first, p);
            throw new IllegalStateException("Already playing");
        }
        ClassicPvpHandler.newSprintSequence(first);
        ClassicPvpHandler.newSprintSequence(second);
        return () -> {
            PAIRS.remove(first, p);
            PAIRS.remove(second, p);
        };
    }

    public static void signal(Player player, String event) {
        if (!(player instanceof ServerPlayer)) return;
        Pair p = PAIRS.get(player.getUUID());
        if (p != null) p.signal.accept(player.getUUID(), event);
    }

    static Pair pair(Player player, Entity target) {
        if (!(player instanceof ServerPlayer) || !(target instanceof Player) || player == target) return null;
        Pair p = PAIRS.get(player.getUUID());
        return p != null && p.opponent(player.getUUID()).equals(target.getUUID()) ? p : null;
    }

    static final class Pair {
        // Even the strongest opening lift (0.2496) falls back to its starting height within eight ticks.
        private static final long COMBO_RESET_TICKS = 8;
        private final UUID a, b;
        private long lastImpulseA = -1, lastImpulseB = -1;
        private String kit = "";
        private boolean decided;
        private long nextTouch;

        boolean combo() { return kit.equals("COMBO"); }

        // Called only for the accepted base impulse. A return hit must not reset the other player's series.
        boolean recordComboHit(UUID victim, long now) {
            boolean first = a.equals(victim);
            long previous = first ? lastImpulseA : lastImpulseB;
            if (first) lastImpulseA = now;
            else lastImpulseB = now;
            return previous >= 0 && now >= previous && now - previous < COMBO_RESET_TICKS;
        }

        // Drills bypass damage. Only the trainer can punch in Rod, after the usual reach and visibility checks.
        boolean handleHands(Player actor, Player target) {
            boolean first = kit.equals("FIRST_HIT");
            if (!first && !kit.equals("TRAIN_ROD")) return kit.equals("TRAIN_AIM");
            long now = actor.level().getGameTime();
            if (decided || now < nextTouch || (!first && !b.equals(actor.getUUID()))
                    || !actor.getMainHandItem().isEmpty() || actor.isUsingItem() || actor.isSpectator()
                    || !actor.isAlive() || !target.isAlive() || target.isSpectator() || !actor.hasLineOfSight(target)
                    || ClassicPvpHandler.isClassicPvpHitLocked(target)) return true;
            decided = first;
            nextTouch = now + 10;
            if (first) hit.accept(actor.getUUID(),
                    Math.sqrt(target.getBoundingBox().distanceToSqr(actor.getEyePosition())));
            else ClassicPvpHandler.trainingPunch(actor, target, axis(actor, target));
            signal.accept(actor.getUUID(), "punch");
            return true;
        }
        final BiConsumer<UUID, String> signal;
        final ObjDoubleConsumer<UUID> hit;
        private long tick = Long.MIN_VALUE;
        private Vec3 aPos, bPos;

        Pair(UUID a, UUID b, BiConsumer<UUID, String> signal, ObjDoubleConsumer<UUID> hit) {
            this.a = a;
            this.b = b;
            this.signal = signal;
            this.hit = hit;
        }

        private UUID opponent(UUID id) { return id.equals(a) ? b : a; }

        // Only for two already accepted hits. Never grants an attack, queues a click or extends reach.
        Vec3 axis(Player attacker, Player target) {
            boolean first = attacker.getUUID().equals(a);
            Vec3 here = attacker.position(), there = target.position();
            long now = attacker.level().getGameTime();
            Vec3 pa = first ? here : there, pb = first ? there : here;
            if (tick != now || pa.distanceToSqr(aPos) > 0.36 || pb.distanceToSqr(bPos) > 0.36) {
                tick = now;
                aPos = pa;
                bPos = pb;
            }
            Vec3 line = bPos.subtract(aPos).multiply(1, 0, 1);
            if (line.lengthSqr() < 1.0e-5) {
                double yaw = Math.toRadians((first ? attacker : target).getYRot());
                line = new Vec3(-Math.sin(yaw), 0, Math.cos(yaw));
            }
            return first ? line : line.reverse();
        }
    }
}
