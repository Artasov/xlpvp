package com.xlpvp.main;

import java.util.ArrayList;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("xlpvp")
@PrefixGameTestTemplate(false)
public final class CombatLabTests {
    @GameTest(template = "empty")
    public static void rodTrainingPushesWithoutDamage(GameTestHelper test) {
        var trainer = test.makeMockServerPlayerInLevel();
        var trainee = test.makeMockPlayer(GameType.SURVIVAL);
        trainee.setDeltaMovement(Vec3.ZERO);
        ClassicPvpHandler.trainingPunch(trainer, trainee, new Vec3(-2, 0, 0));
        test.assertTrue(trainee.getDeltaMovement().distanceTo(new Vec3(-0.4, 0.4, 0)) < 1e-6,
                "Training punch must push the player away and lift them");
        test.assertTrue(trainee.getHealth() == 20 && ClassicPvpHandler.isClassicPvpHitLocked(trainee),
                "Training punch must respect hit protection without damage");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void comboTradeWithDelayedMovement(GameTestHelper test) {
        Vec3 axis = new Vec3(1, 0, 0);
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var pair = new DuelFeedback.Pair(a, b, (id, s) -> {}, (id, d) -> {});
        test.assertTrue(!pair.recordComboHit(a, 100) && !pair.recordComboHit(b, 100),
                "An opening trade must give both players their first lift");
        // Same opening hit. Only one player's movement packet arrived before the next trade.
        Vec3 rising = ClassicPvpHandler.comboImpulse(new Vec3(0, 0.3332, 0), axis, false, pair.recordComboHit(a, 103));
        Vec3 grounded = ClassicPvpHandler.comboImpulse(new Vec3(0, -0.0784, 0), axis.reverse(), false, pair.recordComboHit(b, 103));
        test.assertTrue(rising.y == grounded.y && rising.y > 0,
                "Movement packet timing changed repeat lift: " + rising.y + " vs " + grounded.y);
        test.assertTrue(pair.recordComboHit(a, 110) && !pair.recordComboHit(b, 111),
                "Only the player with an eight-tick break should get a new opening lift");
        var next = new DuelFeedback.Pair(a, b, (id, s) -> {}, (id, d) -> {});
        test.assertTrue(!next.recordComboHit(a, 113), "Combo carried into next duel");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void comboDoesNotClimb(GameTestHelper test) {
        Vec3 axis = new Vec3(1, 0, 0);
        for (int[] cadence : new int[][]{{3, 3}, {2, 4}, {4, 2}}) {
            double height = 0;
            for (int hit = 0; hit < 24; hit++) {
                Vec3 push = ClassicPvpHandler.comboImpulse(new Vec3(0, -1, 0), axis, hit % 2 == 0, true);
                double vy = (int) (push.y * 8000) / 8000.0;
                for (int tick = 0; tick < cadence[hit % 2]; tick++) {
                    height = Math.max(0, height + vy);
                    test.assertTrue(height < 0.2, "Repeat hits lifted the player by " + height);
                    vy = (vy - 0.08) * 0.98;
                }
            }
        }
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void comboKeepsHorizontalPressure(GameTestHelper test) {
        Vec3 axis = new Vec3(3, 0, 4);
        Vec3 moving = new Vec3(0.08, -0.1, -0.06);
        Vec3 hit = ClassicPvpHandler.comboImpulse(moving, axis, false, false);
        test.assertTrue(hit.distanceTo(new Vec3(0.178, 0.18174, 0.154)) < 1e-6, "Combo lost strafe or fall carry");
        for (boolean sprint : new boolean[]{false, true}) {
            Vec3 falling = ClassicPvpHandler.comboImpulse(new Vec3(0, -1, 0), axis, sprint, false);
            test.assertTrue(Math.abs(falling.y - 0.1248) < 1e-6, "Unexpected combo lift when falling");
            Vec3 velocity = Vec3.ZERO;
            for (int i = 0; i < 12; i++) {
                double expectedLift = i == 0 ? 0.2067 : 0.078;
                Vec3 horizontal = ClassicPvpHandler.duelImpulse(velocity, axis, sprint ? 0.295 : 0.23);
                velocity = ClassicPvpHandler.comboImpulse(velocity, axis, sprint, i > 0);
                test.assertTrue(velocity.subtract(horizontal).horizontalDistance() < 1e-6, "Horizontal combo drift");
                test.assertTrue(Math.abs(velocity.y - expectedLift) < 1e-6, "Unexpected lift during combo");
                test.assertTrue(velocity.horizontalDistance() > velocity.y, "Combo became mostly vertical");
                for (int tick = 0; tick < 3; tick++) {
                    velocity = velocity.add(0, -0.08, 0).multiply(0.91, 0.98, 0.91);
                }
            }
        }
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void combinedResistance(GameTestHelper test) {
        var player = test.makeMockServerPlayerInLevel();
        player.setGameMode(GameType.SURVIVAL);
        var attr = player.getAttribute(Attributes.KNOCKBACK_RESISTANCE);
        var shoes = new AttributeModifier(ResourceLocation.parse("xlpvp:shoes"), 0.1, AttributeModifier.Operation.ADD_VALUE);
        var chest = new AttributeModifier(ResourceLocation.parse("xlpvp:chest"), 1.2, AttributeModifier.Operation.ADD_VALUE);
        attr.addTransientModifier(shoes);
        test.assertTrue(player.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE) == 0 && ClassicPvpHandler.impulseFactor(player) == 1, "Partial resistance");
        attr.addTransientModifier(chest);
        test.assertTrue(attr.getValue() == 1 && player.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE) == 0,
                "Combined resistance applied or raw modifiers mutated");
        player.setOnGround(true);
        player.setDeltaMovement(Vec3.ZERO);
        player.knockback(0.4, 0, -1);
        test.assertTrue(Math.abs(player.getDeltaMovement().z - 0.4) < 1e-6, "Vanilla resistance");
        double factor = ClassicPvpHandler.impulseFactor(player);
        var impulse = ClassicPvpHandler.duelImpulse(Vec3.ZERO, new Vec3(0, 0, 1), 0.4 * factor);
        test.assertTrue(Math.abs(impulse.z - 0.4) < 1e-6 && Math.abs(impulse.y - 0.4) < 1e-6, "Duel resistance");
        attr.removeModifier(chest.id());
        test.assertTrue(ClassicPvpHandler.impulseFactor(player) == 1 && Math.abs(attr.getValue() - 0.1) < 1e-6, "Equipment removal");
        attr.removeModifier(shoes.id());
        attr.setBaseValue(1.0);
        test.assertTrue(player.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE) == 0, "Base resistance");
        attr.setBaseValue(0.0);
        test.assertTrue(ClassicPvpHandler.impulseFactor(player) == 1, "Unarmored player");
        var mob = EntityType.IRON_GOLEM.create(test.getLevel());
        mob.getAttribute(Attributes.KNOCKBACK_RESISTANCE).setBaseValue(1.0);
        test.assertTrue(ClassicPvpHandler.impulseFactor(mob) == 0, "Mob immunity");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void mirroredApproachesMovementAndLatency(GameTestHelper test) {
        ServerPlayer a = test.makeMockServerPlayerInLevel(), b = test.makeMockServerPlayerInLevel();
        a.setGameMode(GameType.SURVIVAL);
        b.setGameMode(GameType.SURVIVAL);
        Vec3 center = test.absoluteVec(new Vec3(1, 48, 1));
        int count = 0, clipped = 0, both = 0;
        // Replay motion over half-RTT before packet handling. No artificial network sleep.
        for (int ping : new int[]{20, 50, 100, 150, 200})
        for (int skew : new int[]{-25, 0, 25})
        for (double speed : new double[]{-0.28, 0, 0.28, 0.95})
        for (double strafe : new double[]{-0.2, 0, 0.2})
        for (double vy : new double[]{-0.3, 0, 0.42})
        for (int angle = 0; angle < 360; angle += 45) {
            double yaw = Math.toRadians(angle);
            Vec3 line = new Vec3(Math.sin(yaw), 0, Math.cos(yaw));
            Vec3 movement = line.scale(speed).add(-line.z * strafe, vy, line.x * strafe);
            // Mirror horizontal movement. Different heights legitimately change eye-to-box distance.
            Vec3 offset = movement.multiply(1, 0, 1).scale(Math.max(0, ping / 2.0 + skew) / 50.0);
            Vec3 pa = center.subtract(line.scale(1.45)).subtract(offset);
            Vec3 pb = center.add(line.scale(1.45)).add(offset);
            a.setPos(pa); b.setPos(pb);
            boolean inReach = ClassicPvpHandler.canReachClassicTarget(a, b);
            test.assertTrue(inReach == ClassicPvpHandler.canReachClassicTarget(b, a), "Asymmetric range");
            test.assertTrue(inReach == (b.getBoundingBox().distanceToSqr(a.getEyePosition()) < 16), "Range drift");
            b.setPos(pb.add(0,vy,0));
            test.assertTrue(ClassicPvpHandler.canReachClassicTarget(a,b) ==
                    (b.getBoundingBox().distanceToSqr(a.getEyePosition()) < 16), "Vertical reach drift");
            b.setPos(pb);
            if (inReach) both++;
            var p = new DuelFeedback.Pair(a.getUUID(), b.getUUID(), (id,s)->{}, (id,d)->{});
            Vec3 axis = p.axis(a,b);
            b.setPos(pb.add(0.12,0,0.03));
            test.assertTrue(axis.add(p.axis(b,a)).lengthSqr() < 1e-12, "Same tick trade depends on packet order");
            b.setPos(pb);
            var reverse = new DuelFeedback.Pair(a.getUUID(), b.getUUID(), (id,s)->{}, (id,d)->{});
            test.assertTrue(axis.add(reverse.axis(b,a)).lengthSqr() < 1e-12, "Reverse order changed base");
            Vec3 prior = movement.scale(0.5).add(axis.normalize().scale(0.4F)).add(0, 0.4F, 0);
            Vec3 now = ClassicPvpHandler.duelImpulse(movement, axis, 0.4F);
            if (movement.horizontalDistance() <= 0.8) {
                test.assertTrue(now.subtract(prior).horizontalDistance() < 1e-6, "Normal movement changed");
            } else {
                clipped++;
                test.assertTrue(now.horizontalDistance() <= 0.80001 && now.dot(axis) >= -1e-6, "Unbounded carry");
            }
            test.assertTrue(Math.abs(now.y - Math.min(0.4F, prior.y)) < 1e-6, "Vertical combo drift");
            count++;
        }
        test.assertTrue(count == 4320 && clipped > 0 && both < count && both > 0, "Incomplete scenario matrix");
        System.out.println("Combat lab: " + count + " cases, " + both + " in range, " + clipped + " high-speed cases");
        test.succeed();
    }

    @GameTest(template = "empty", batch = "rod_lag")
    public static void reciprocalPacketsAndBetweenTickSprintReset(GameTestHelper test) {
        var a = test.makeMockServerPlayerInLevel();
        var b = test.makeMockServerPlayerInLevel();
        a.setGameMode(GameType.SURVIVAL);
        b.setGameMode(GameType.SURVIVAL);
        Vec3 base = test.absoluteVec(new Vec3(1, 44, 1));
        // ServerPlayer has a separate 60-tick spawn shield.
        for (int i = 0; i < 61; i++) { a.tick(); b.tick(); }
        a.setPos(base);
        b.setPos(base.add(2,0,0));
        a.invulnerableTime = b.invulnerableTime = 0;
        var signals = new ArrayList<String>();
        var stop = DuelFeedback.watch(a.getUUID(), b.getUUID(), (id, s) -> signals.add(s), (id, d) -> signals.add("hit"));
        try {
            a.setSprinting(true);
            a.connection.handleInteract(ServerboundInteractPacket.createAttackPacket(b, false));
            b.connection.handleInteract(ServerboundInteractPacket.createAttackPacket(a, false));
            test.assertTrue(signals.stream().filter("hit"::equals).count() == 2, "Same-tick return hit lost " + signals);
            for (var action : new ServerboundPlayerCommandPacket.Action[]{
                    ServerboundPlayerCommandPacket.Action.STOP_SPRINTING,
                    ServerboundPlayerCommandPacket.Action.STOP_SPRINTING,
                    ServerboundPlayerCommandPacket.Action.START_SPRINTING}) {
                a.connection.handlePlayerCommand(new ServerboundPlayerCommandPacket(a, action));
            }
            test.assertTrue(a.isSprinting() && signals.stream().filter("reset"::equals).count() == 1,
                    "One W/S tap must rearm exactly once " + signals);
            a.connection.handleInteract(ServerboundInteractPacket.createAttackPacket(b, false));
            test.assertTrue(signals.contains("protected"), "Tap bypassed protection");
        } finally {
            stop.run();
        }
        test.succeed();
    }
}
