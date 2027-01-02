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
    public static void comboSustainsFlight(GameTestHelper test) {
        // Server hit offsets from two opposite directions of a duel and a fast three-tick chain.
        for (int[] hits : new int[][]{
                {0, 7, 10, 14, 17, 20, 23, 27, 33, 37, 40, 43, 47, 50, 53, 57, 60, 63, 67, 70, 75, 78, 86, 89, 92, 96},
                {0, 4, 7, 12, 15, 18, 23, 26, 29, 34, 38, 45},
                {0, 3, 6, 9, 12, 15, 19, 22, 25, 28, 31, 34}}) {
            double[] reference = replayFlight(test, hits, 0, 0);
            for (int delay = 1; delay <= 4; delay++) {
                test.assertTrue(java.util.Arrays.equals(reference, replayFlight(test, hits, delay, 0)),
                        "Movement delay changed COMBO impulses at " + delay + " ticks");
            }
        }
        test.succeed();
    }

    private static double[] replayFlight(GameTestHelper test, int[] hits, int delay, int jitter) {
        UUID victim = UUID.randomUUID();
        var pair = new DuelFeedback.Pair(victim, UUID.randomUUID(), (id, s) -> {}, (id, d) -> {});
        double[] heights = new double[hits[hits.length - 1] + 4];
        double[] impulses = new double[hits.length];
        int flying = 0;
        for (int i = 0; i < hits.length; i++) {
            int tick = hits[i];
            double seen = heights[Math.max(0, tick - delay)];
            Vec3 movement = new Vec3(0, seen == 0 ? -0.0784 : 0.3332, 0);
            double lift = pair.comboLift(victim, tick, 111 + seen);
            Vec3 push = ClassicPvpHandler.comboImpulse(movement, new Vec3(1, 0, 0), false, lift);
            impulses[i] = push.y;
            double vy = (int) (push.y * 8000) / 8000.0;
            int start = tick + (i % 2) * jitter;
            int end = i + 1 < hits.length ? hits[i + 1] + ((i + 1) % 2) * jitter : heights.length - 1;
            for (int t = start; t < end; t++) {
                if (Math.abs(vy) < 0.003) vy = 0;
                heights[t + 1] = Math.max(0, heights[t] + vy);
                if (heights[t + 1] > 0.5) flying++;
                test.assertTrue(heights[t + 1] < 1.6, "COMBO ran away at tick " + t);
                vy = (vy - 0.08) * 0.98;
            }
        }
        test.assertTrue(flying >= (heights.length - 1) * 0.7, "Only " + flying + " ticks above half a block");
        return impulses;
    }

    @GameTest(template = "empty")
    public static void comboTradeWithDelayedMovement(GameTestHelper test) {
        Vec3 axis = new Vec3(1, 0, 0);
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var pair = new DuelFeedback.Pair(a, b, (id, s) -> {}, (id, d) -> {});
        test.assertTrue(pair.comboLift(a, 100, 105) == 0.22 && pair.comboLift(b, 100, 105) == 0.22,
                "An opening trade must give both players their first lift");
        // Same opening hit. Only one player's movement packet arrived before the next trade.
        Vec3 rising = ClassicPvpHandler.comboImpulse(new Vec3(0, 0.3332, 0), axis, false, pair.comboLift(a, 103, 105.22));
        Vec3 grounded = ClassicPvpHandler.comboImpulse(new Vec3(0, -0.0784, 0), axis.reverse(), false,
                pair.comboLift(b, 103, 105));
        test.assertTrue(rising.y == grounded.y && rising.y > 0,
                "Movement packet timing changed repeat lift: " + rising.y + " vs " + grounded.y);
        test.assertTrue(pair.comboLift(a, 106, 105.6) < rising.y && pair.comboLift(b, 111, 105) == 0.22,
                "Only the player with an eight-tick break should get a new opening lift");
        var next = new DuelFeedback.Pair(a, b, (id, s) -> {}, (id, d) -> {});
        test.assertTrue(next.comboLift(a, 109, 105.7) == 0.22, "Combo carried into next duel");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void comboStaysBoundedWithJitter(GameTestHelper test) {
        int[] hits = new int[60];
        for (int interval = 3; interval <= 5; interval++) {
            for (int i = 0; i < hits.length; i++) hits[i] = i * interval;
            replayFlight(test, hits, 3, 0);
            if (interval == 3) {
                // Three server ticks per hit, but alternating two and four client steps.
                replayFlight(test, hits, 3, 1);
                replayFlight(test, hits, 3, -1);
            }
        }
        // Three and five server ticks alternating, four steps per hit on the client.
        for (int i = 0; i < hits.length; i++) hits[i] = i * 4 - i % 2;
        replayFlight(test, hits, 3, 1);
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void comboKeepsHorizontalPressure(GameTestHelper test) {
        Vec3 axis = new Vec3(3, 0, 4);
        Vec3 moving = new Vec3(0.08, -0.1, -0.06);
        Vec3 hit = ClassicPvpHandler.comboImpulse(moving, axis, false, 0.22);
        test.assertTrue(hit.distanceTo(new Vec3(0.178, 0.22, 0.154)) < 1e-6, "Combo lost strafe or lift");
        for (boolean sprint : new boolean[]{false, true}) {
            Vec3 velocity = new Vec3(0, -1, 0);
            ComboFlight flight = new ComboFlight();
            for (int i = 0; i < 12; i++) {
                double expectedLift = flight.hit(i * 3, 105);
                Vec3 horizontal = ClassicPvpHandler.duelImpulse(velocity, axis, sprint ? 0.295 : 0.23);
                velocity = ClassicPvpHandler.comboImpulse(velocity, axis, sprint, expectedLift);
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
