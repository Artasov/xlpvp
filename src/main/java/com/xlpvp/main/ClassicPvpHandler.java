package com.xlpvp.main;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.xlpvp.Core;
import com.xlpvp.trace.DuelTrace;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingKnockBackEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;


@EventBusSubscriber(modid = Core.MODID)
public final class ClassicPvpHandler {

    /* ---------- 1. мгновенный удар ---------- */

    private static final double OLD_PVP_ATTACK_SPEED = 20.0D;
    // Same tolerance as ServerGamePacketListenerImpl.handleInteract in 1.21.1.
    public static final double PACKET_RANGE_TOLERANCE = 1.0D;
    private static final long OLD_PVP_HIT_LOCK_TICKS = 10L;
    private static final int COMBO_HIT_LOCK_TICKS = 3;

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        Player player = e.getEntity();
        clearCombatState(player.getUUID());
        applyFastAttack(player);
    }

    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone e) {
        clearCombatState(e.getOriginal().getUUID());
        clearCombatState(e.getEntity().getUUID());
        applyFastAttack(e.getEntity());
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        clearCombatState(e.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent e) {
        Player player = e.getEntity();
        clearCombatState(player.getUUID());
        player.stopUsingItem();
    }

    private static void clearCombatState(UUID id) {
        USED_SPRINT.remove(id);
        LAST_PVP_HIT.remove(id);
    }

    private static void applyFastAttack(Player p) {
        AttributeInstance attr = p.getAttribute(Attributes.ATTACK_SPEED);
        if (attr != null && attr.getBaseValue() < OLD_PVP_ATTACK_SPEED) {
            attr.setBaseValue(OLD_PVP_ATTACK_SPEED);
        }
    }

    /* ---------- old pvp 1.7.10 с W-/S-tap ---------- */

    private static final double BASE_KNOCKBACK = 0.4F;
    private static final double SPRINT_KNOCKBACK_BONUS = 0.4;
    private static final double EXTRA_KNOCKBACK_PER_LEVEL = 0.5;


    private static final Set<UUID> USED_SPRINT = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<AttackKnockback> CURRENT_ATTACK = new ThreadLocal<>();

    private static final Map<UUID, Long> LAST_PVP_HIT = new ConcurrentHashMap<>();

    private static final class AttackKnockback {
        final Player attacker;
        final Player target;
        final boolean strong;
        final boolean sword;
        final DuelFeedback.Pair duel;
        final double distance;
        boolean skipNextKnockback;

        AttackKnockback(Player attacker, Player target) {
            this.attacker = attacker;
            this.target = target;
            this.duel = DuelFeedback.pair(attacker, target);
            this.sword = duel != null && attacker.getMainHandItem().is(ItemTags.SWORDS);
            this.distance = duel == null ? 0 : Math.sqrt(target.getBoundingBox().distanceToSqr(attacker.getEyePosition()));
            this.strong = !attacker.level().isClientSide() && attacker.isSprinting() && !USED_SPRINT.contains(attacker.getUUID());
        }
    }

    static double impulseFactor(LivingEntity target) {
        if (target instanceof Player) return 1.0D;
        // Hooks still respect complete immunity on non-player mobs.
        return target.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE) >= 1.0D ? 0.0D : 1.0D;
    }

    static void newSprintSequence(UUID id) {
        USED_SPRINT.remove(id);
    }

    public static void onSprintStopped(Player player) {
        boolean wasUsed = USED_SPRINT.remove(player.getUUID());
        if (wasUsed) DuelFeedback.signal(player, "reset");
        if (wasUsed && !player.level().isClientSide() && DuelTrace.active(player)) {
            DuelTrace.event(player, null, "sprint_knockback_rearmed");
        }
    }

    public static void performAttack(Player attacker, Entity target, Operation<Void> original) {
        boolean traced = !attacker.level().isClientSide() && DuelTrace.pair(attacker, target);
        if (traced) {
            DuelTrace.event(attacker, target, "melee_attempt",
                    "distanceToBox", Math.sqrt(target.getBoundingBox().distanceToSqr(attacker.getEyePosition())),
                    "reach", attacker.entityInteractionRange() + reachTolerance(attacker, target),
                    "sprinting", attacker.isSprinting(), "sprintUsed", USED_SPRINT.contains(attacker.getUUID()),
                    "usingItem", attacker.isUsingItem(), "weapon", attacker.getMainHandItem().getItem().toString(),
                    "attackStrength", attacker.getAttackStrengthScale(0.5F), "targetInvulnerableTicks", target.invulnerableTime);
        }
        String rejection = target instanceof LivingEntity livingTarget ? rangeRejection(attacker, livingTarget, traced) : null;
        // Preserve normal cancellation and feedback for packets already covered by the damage cooldown.
        if ("predicted_reach".equals(rejection) && target instanceof Player player
                && (attacker.isUsingItem() || isClassicPvpHitLocked(player))) rejection = null;
        if (rejection != null) {
            if (traced) DuelTrace.event(attacker, target, "melee_rejected", "reason", rejection);
            return;
        }
        if (!attacker.level().isClientSide() && target instanceof Player player) {
            DuelFeedback.Pair pair = DuelFeedback.pair(attacker, player);
            if (pair != null && pair.handleHands(attacker, player)) return;
        }
        AttackKnockback previous = CURRENT_ATTACK.get();
        if (target instanceof Player opponent && !attacker.isUsingItem()) {
            AttackKnockback attack = new AttackKnockback(attacker, opponent);
            CURRENT_ATTACK.set(attack);
            if (attack.sword) DuelFeedback.signal(attacker, "attack");
        } else if (previous != null) {
            CURRENT_ATTACK.remove();
        }
        try {
            original.call(target);
            if (traced) DuelTrace.event(attacker, target, "melee_end");
        } finally {
            if (previous == null) {
                CURRENT_ATTACK.remove();
            } else {
                CURRENT_ATTACK.set(previous);
            }
        }
    }

    public static boolean canReachClassicTarget(Player player, LivingEntity target) {
        return rangeRejection(player, target, false) == null;
    }

    private static String rangeRejection(Player player, LivingEntity target, boolean trace) {
        double tolerance = reachTolerance(player, target);
        if (!player.canInteractWithEntity(target.getBoundingBox(), tolerance)) return "reach";
        return DuelKnockback.allowed(player, target, tolerance, trace) ? null : "predicted_reach";
    }

    private static double reachTolerance(Player attacker, Entity target) {
        // The client already picked a player within its normal reach. Mirror the packet
        // limit here so direct calls remain bounded. Arena bots are absent from PlayerList.
        if (target instanceof Player && attacker instanceof ServerPlayer sender
                && sender.server.getPlayerList().getPlayer(sender.getUUID()) == sender) {
            return PACKET_RANGE_TOLERANCE;
        }
        return 0.0D;
    }

    public static boolean isClassicPvpHitLocked(Player target) {
        return isHitLocked(target, OLD_PVP_HIT_LOCK_TICKS);
    }

    private static boolean isHitLocked(Player target, long ticks) {
        UUID targetId = target.getUUID();
        Long lastHitTick = LAST_PVP_HIT.get(targetId);
        if (lastHitTick == null) {
            return false;
        }

        long serverTick = getServerTick(target);
        if (serverTick == Long.MIN_VALUE) {
            LAST_PVP_HIT.remove(targetId, lastHitTick);
            return false;
        }

        long elapsedTicks = serverTick - lastHitTick;
        if (elapsedTicks >= 0L && elapsedTicks < ticks) {
            return true;
        }

        if (elapsedTicks >= OLD_PVP_HIT_LOCK_TICKS) LAST_PVP_HIT.remove(targetId, lastHitTick);
        return false;
    }

    static void traceHitLock(Player attacker, Player target, String event) {
        traceHitLock(attacker, target, event, OLD_PVP_HIT_LOCK_TICKS);
    }

    private static void traceHitLock(Player attacker, Player target, String event, long ticks) {
        if (DuelTrace.pair(attacker, target)) {
            Long last = LAST_PVP_HIT.get(target.getUUID());
            DuelTrace.event(attacker, target, event, "reason", "hit_lock", "lastHitTick", last,
                    "lockTicks", ticks);
        }
    }

    public static void markClassicPvpHit(Player target) {
        long serverTick = getServerTick(target);
        if (serverTick != Long.MIN_VALUE) {
            LAST_PVP_HIT.put(target.getUUID(), serverTick);
        }
    }

    private static long getServerTick(Player player) {
        if (!(player.level() instanceof ServerLevel serverLevel)) {
            return Long.MIN_VALUE;
        }

        return Integer.toUnsignedLong(serverLevel.getServer().getTickCount());
    }

    public static boolean isClassicAttack(Player attacker) {
        AttackKnockback attack = CURRENT_ATTACK.get();
        return attack != null && attack.attacker == attacker;
    }

    public static boolean useSprintKnockback(Player attacker) {
        AttackKnockback attack = CURRENT_ATTACK.get();
        return attack != null && attack.attacker == attacker ? attack.strong : attacker.isSprinting();
    }

    public static void onSuccessfulAttack(Player attacker, Entity target, float weaponKnockback) {
        AttackKnockback attack = CURRENT_ATTACK.get();
        if (attack == null || attack.attacker != attacker || attack.target != target || attacker.level().isClientSide()) return;
        boolean appliedBaseImpulse = attack.skipNextKnockback;
        // Player.attack can request a second vanilla knockback after the damage impulse.
        attack.skipNextKnockback = true;
        if (attack.strong) {
            USED_SPRINT.add(attacker.getUUID());
        }
        if (attack.duel != null) {
            if (attack.sword) DuelFeedback.signal(attacker, "sword");
            if (attack.strong) DuelFeedback.signal(attacker, "strong");
            else if (attacker.isSprinting()) DuelFeedback.signal(attacker, "spent");
            attack.duel.hit.accept(attacker.getUUID(), attack.distance);
            if (attack.duel.combo()) {
                // Vanilla checks invulnerableTime > 10. Only shorten it following a successful combo melee.
                attack.target.invulnerableTime = Math.min(10 + COMBO_HIT_LOCK_TICKS, attack.target.invulnerableTime);
                markClassicPvpHit(attack.target);
                return;
            }
        }
        double extra = weaponKnockback * EXTRA_KNOCKBACK_PER_LEVEL + (attack.strong ? SPRINT_KNOCKBACK_BONUS : 0);
        if (DuelTrace.pair(attacker, target)) {
            DuelTrace.event(attacker, target, "melee_accepted", "sprintBonus", attack.strong,
                    "weaponKnockback", weaponKnockback, "extraStrengthRequested", extra);
        }
        if (extra <= 0) {
            // During pearl immunity, stronger damage can land without a LivingKnockBackEvent.
            if (attack.duel != null && !appliedBaseImpulse) markClassicPvpHit(attack.target);
            return;
        }
        double factor = impulseFactor(attack.target);

        double yaw = Math.toRadians(attacker.getYRot());
        attack.target.push(-Math.sin(yaw) * extra * factor, 0.1 * factor, Math.cos(yaw) * extra * factor);
        attack.target.hurtMarked = true;
        if (DuelTrace.pair(attacker, target)) {
            traceVelocity(attacker, target, "melee_sprint_or_weapon_impulse", target.getDeltaMovement());
        }
        markClassicPvpHit(attack.target);
    }

    @SubscribeEvent
    public static void onAttackEntity(AttackEntityEvent e) {
        Player attacker = e.getEntity();
        if (attacker.level().isClientSide) return;
        if (attacker.isUsingItem()) {
            if (DuelTrace.pair(attacker, e.getTarget())) {
                DuelTrace.event(attacker, e.getTarget(), "melee_rejected", "reason", "using_item");
            }
            e.setCanceled(true);
            return;
        }
        if (!(e.getTarget() instanceof Player target)) return;
        DuelFeedback.Pair duel = DuelFeedback.pair(attacker, target);
        long lockTicks = duel != null && duel.combo() ? COMBO_HIT_LOCK_TICKS : OLD_PVP_HIT_LOCK_TICKS;
        if (isHitLocked(target, lockTicks)) {
            if (duel != null) DuelFeedback.signal(attacker, "protected");
            traceHitLock(attacker, target, "melee_rejected", lockTicks);
            e.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onKnockback(LivingKnockBackEvent e) {
        LivingEntity victim = e.getEntity();
        AttackKnockback knockback = CURRENT_ATTACK.get();
        if (knockback == null || knockback.target != victim || victim.level().isClientSide()) {
            return;
        }

        e.setCanceled(true);
        if (knockback.skipNextKnockback) {
            if (DuelTrace.pair(knockback.attacker, victim)) {
                DuelTrace.event(knockback.attacker, victim, "melee_extra_vanilla_impulse_skipped");
            }
            return;
        }
        knockback.skipNextKnockback = true;
        double strength = BASE_KNOCKBACK * impulseFactor(victim);
        if (knockback.duel != null) {
            Vec3 axis = knockback.duel.axis(knockback.attacker, knockback.target);
            victim.hasImpulse = true;
            Vec3 prior = victim.getDeltaMovement();
            if (knockback.duel.combo()) {
                double lift = knockback.duel.comboLift(victim.getUUID(), getServerTick(knockback.target), victim.getY());
                victim.setDeltaMovement(comboImpulse(prior, axis, knockback.strong, lift));
            } else {
                victim.setDeltaMovement(duelImpulse(prior, axis, strength));
            }
            victim.hurtMarked = true;
            if (DuelTrace.pair(knockback.attacker, victim)) {
                traceVelocity(knockback.attacker, victim, "melee_base_impulse", victim.getDeltaMovement());
            }
            markClassicPvpHit(knockback.target);
            return;
        }
        double ratioX = e.getOriginalRatioX();
        double ratioZ = e.getOriginalRatioZ();
        while (ratioX * ratioX + ratioZ * ratioZ < 1.0E-5F) {
            ratioX = (Math.random() - Math.random()) * 0.01D;
            ratioZ = (Math.random() - Math.random()) * 0.01D;
        }

        victim.hasImpulse = true;
        Vec3 movement = victim.getDeltaMovement();
        Vec3 knockbackVector = new Vec3(ratioX, 0.0D, ratioZ).normalize().scale(strength);
        victim.setDeltaMovement(
            movement.x / 2.0D - knockbackVector.x,
            Math.min(BASE_KNOCKBACK, movement.y / 2.0D + strength),
            movement.z / 2.0D - knockbackVector.z
        );
        victim.hurtMarked = true;
        if (DuelTrace.pair(knockback.attacker, victim)) {
            traceVelocity(knockback.attacker, victim, "melee_base_impulse", victim.getDeltaMovement());
        }
        markClassicPvpHit(knockback.target);
    }

    static void trainingPunch(Player attacker, Player target, Vec3 axis) {
        Vec3 before = target.getDeltaMovement();
        Vec3 impulse = duelImpulse(before, axis, BASE_KNOCKBACK * impulseFactor(target));
        target.setDeltaMovement(impulse);
        target.hurtTime = target.hurtDuration = 10;
        target.hasImpulse = true;
        markClassicPvpHit(target);
        target.level().playSound(null, target.getX(), target.getY(), target.getZ(),
                net.minecraft.sounds.SoundEvents.PLAYER_HURT, net.minecraft.sounds.SoundSource.PLAYERS, 1F, 1F);
        FishingRodKnockbackHandler.sendMotionNow(target, before);
        if (DuelTrace.pair(attacker, target)) traceVelocity(attacker, target, "training_punch", impulse);
    }

    static Vec3 comboImpulse(Vec3 movement, Vec3 axis, boolean strong, double lift) {
        Vec3 push = duelImpulse(movement, axis, strong ? 0.295 : 0.23);
        return new Vec3(push.x, lift, push.z);
    }

    // Preserve half of ordinary horizontal motion. Carry from an extreme prior impulse
    // cannot reverse the next hit or add more than another full base hit.
    static Vec3 duelImpulse(Vec3 movement, Vec3 axis, double strength) {
        double scale = 0.5;
        double speed = movement.horizontalDistance();
        if (speed * scale > strength) scale = strength / speed;
        Vec3 push = axis.normalize().scale(strength);
        return new Vec3(movement.x * scale + push.x, Math.min(BASE_KNOCKBACK, movement.y / 2 + strength),
                movement.z * scale + push.z);
    }

    private static void traceVelocity(Player attacker, Entity target, String kind, Vec3 motion) {
        DuelTrace.event(attacker, target, kind, "vx", motion.x, "vy", motion.y, "vz", motion.z);
    }
}
