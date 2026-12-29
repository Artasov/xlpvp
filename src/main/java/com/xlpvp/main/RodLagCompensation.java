package com.xlpvp.main;

import com.xlpvp.Core;
import com.xlpvp.trace.DuelTrace;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.function.Predicate;

/** Reconstruct a moving player's recently visible box on the live, unobstructed flight step. */
@EventBusSubscriber(modid = Core.MODID)
public final class RodLagCompensation {
    private static final float MARGIN = 0.3F; // ProjectileUtil.getHitResultOnMoveVector
    private static final double MAX_SHIFT = 0.6; // one standing player's width, even over two ticks

    private RodLagCompensation() {}

    public interface Holder {
        History xlpvp$rodHistory();
    }

    public static final class History {
        private ServerLevel world;
        private int entityId;
        private long tick;
        private AABB latest, older;
        private int interruptedHook = -1;

        public void reset(ServerPlayer player) {
            latest = older = null;
            interruptedHook = player.fishing == null ? -1 : player.fishing.getId();
        }

        private void sample(ServerPlayer player, long now) {
            AABB box = player.getBoundingBox();
            older = matches(player, now) && continuous(latest, box) ? latest : null;
            latest = box;
            entityId = player.getId();
            world = player.serverLevel();
            tick = now;
        }

        private boolean matches(ServerPlayer player, long now) {
            return latest != null && world == player.level() && entityId == player.getId() && now - tick == 1;
        }

        private static boolean continuous(AABB a, AABB b) {
            if (a == b) return true;
            // Do not restore a taller hitbox after crouching or swimming.
            return Math.abs(a.getYsize() - b.getYsize()) < 1.0e-6
                    && Math.abs(a.getXsize() - b.getXsize()) < 1.0e-6
                    && a.getBottomCenter().distanceToSqr(b.getBottomCenter()) <= MAX_SHIFT * MAX_SHIFT;
        }
    }

    @SubscribeEvent
    public static void record(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        for (ServerPlayer player : level.players()) {
            if (!(player.connection instanceof Holder holder)) continue;
            History history = holder.xlpvp$rodHistory();
            if (player.isAlive() && !player.isSpectator() && !player.isPassenger()) {
                history.sample(player, level.getGameTime());
            } else {
                history.reset(player);
            }
        }
    }

    public static final class Contact extends EntityHitResult {
        public final HookContact visual;

        private Contact(FishingHook hook, ServerPlayer target, Vec3 hit, Vec3 shift) {
            super(target, hit);
            visual = HookContact.at(hook, target, hit.add(shift));
        }
    }

    // The caller still runs the normal impact event, vetoes, attachment, hit lock and impulse exactly once.
    public static HitResult recover(FishingHook hook, Predicate<Entity> filter, HitResult miss) {
        if (!(hook.level() instanceof ServerLevel level) || hook.isRemoved() || hook.onGround()
                || hook.horizontalCollision || hook.getHookedIn() != null
                || !(hook.getOwner() instanceof ServerPlayer owner) || owner.fishing != hook
                || owner.level() != level || owner.isSpectator() || !owner.isAlive()
                || owner.server.getPlayerList().getPlayer(owner.getUUID()) != owner
                || !(owner.connection instanceof Holder holder)
                || holder.xlpvp$rodHistory().interruptedHook == hook.getId()) return miss;

        Vec3 start = hook.position();
        Vec3 end = start.add(hook.getDeltaMovement());
        double nearest = start.distanceToSqr(end);
        if (nearest < 1.0e-8) return miss;
        double width = Math.min(hook.getBbWidth(), 0.25);
        Contact best = null;
        int age = 0;
        AABB search = new AABB(start, end).inflate(MARGIN + width);
        for (ServerPlayer target : level.getEntitiesOfClass(ServerPlayer.class, search)) {
            if (target == owner || !target.isAlive() || !target.isAttackable() || target.isPassenger()
                    || target.isSpectator() || !filter.test(target) || !owner.canHarmPlayer(target)
                    || !(target.connection instanceof Holder other)) continue;
            History history = other.xlpvp$rodHistory();
            AABB live = target.getBoundingBox();
            if (!history.matches(target, level.getGameTime()) || !History.continuous(history.latest, live)
                    || ClassicPvpHandler.isClassicPvpHitLocked(target)) continue;

            // Never reinterpret a step that starts inside the live margin as a new entry.
            // The real trajectory must also pass within one hook width of a normal hit.
            if (live.inflate(MARGIN).contains(start)) continue;
            AABB near = live.inflate(MARGIN + width);
            if (!near.contains(start) && near.clip(start, end).isEmpty()) continue;

            for (int ticks = 1; ticks <= 2; ticks++) {
                AABB box = ticks == 1 ? history.latest : history.older;
                if (box == null || box.equals(live)) continue;
                Vec3 shift = live.getBottomCenter().subtract(box.getBottomCenter());
                if (shift.lengthSqr() > MAX_SHIFT * MAX_SHIFT) continue;
                // Require both a possible vanilla entry and a physical graze. Never stack
                // the full projectile tolerance on top of the historical displacement.
                if (box.inflate(MARGIN).clip(start, end).isEmpty()) continue;
                Vec3 hit = box.inflate(width / 2).clip(start, end).orElse(null);
                if (hit == null || start.distanceToSqr(hit) >= nearest) continue;
                // The old ray was clear, but the player may have just stepped behind cover.
                if (level.clip(new ClipContext(start, live.getCenter(), ClipContext.Block.COLLIDER,
                        ClipContext.Fluid.NONE, hook)).getType() != HitResult.Type.MISS) continue;
                nearest = start.distanceToSqr(hit);
                best = new Contact(hook, target, hit, shift);
                age = ticks;
                break;
            }
        }
        if (best == null) return miss;
        if (DuelTrace.pair(owner, best.getEntity())) {
            DuelTrace.event(owner, best.getEntity(), "rod_rewind", "hook", hook.getId(),
                    "ageTicks", hook.tickCount, "historyTicks", age);
        }
        return best;
    }
}
