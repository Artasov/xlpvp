package com.xlpvp.main;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.network.protocol.game.VecDeltaCodec;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("xlpvp")
@PrefixGameTestTemplate(false)
public final class DuelKnockbackTests {
    // Selection and the PvP switch belong to the server. Keep all modes in one isolated batch.
    @GameTest(template = "empty", batch = "duel_knockback")
    public static void forecastTracksBothPlayersWithoutMovingThem(GameTestHelper test) {
        var server = test.getLevel().getServer();
        boolean pvp = server.isPvpAllowed();
        var duel = new Duel(test);
        long start = test.getTick();
        test.onEachTick(() -> {
            boolean more = false;
            try {
                more = duel.step((int) (test.getTick() - start));
            } finally {
                if (!more) {
                    DuelKnockback.off();
                    server.setPvpAllowed(pvp);
                    duel.stop.run();
                }
            }
            if (!more) test.succeed();
        });
    }

    private static final class Duel {
        final GameTestHelper test;
        final ServerPlayer a, b;
        final Vec3 origin;
        final VecDeltaCodec received = new VecDeltaCodec();
        ServerEntity tracker;
        Vec3 target;
        Runnable stop = () -> {};

        Duel(GameTestHelper test) {
            this.test = test;
            a = test.makeMockServerPlayerInLevel();
            b = test.makeMockServerPlayerInLevel();
            origin = test.absoluteVec(new Vec3(1.5, 44, 1.5));
        }

        void watch(String kit, boolean live) {
            stop.run();
            DuelKnockback.select(a.getUUID(), live);
            stop = DuelFeedback.watch(a.getUUID(), b.getUUID(), (id, event) -> {}, (id, distance) -> {}, kit);
        }

        void place(double distanceToBox) {
            target = origin.add(distanceToBox + b.getBbWidth() / 2.0, 0, 0);
            a.setPos(origin);
            b.setPos(target);
            a.setDeltaMovement(Vec3.ZERO);
            b.setDeltaMovement(Vec3.ZERO);
        }

        void send(double dx) {
            DuelKnockback.sent(a, b, new ClientboundSetEntityMotionPacket(b.getId(), new Vec3(dx, 0.4, 0)));
        }

        void reach(boolean expected, String phase) {
            test.assertTrue(ClassicPvpHandler.canReachClassicTarget(a, b) == expected, phase + " A to B");
            test.assertTrue(ClassicPvpHandler.canReachClassicTarget(b, a) == expected, phase + " B to A");
        }

        void ordinary(String phase) {
            test.assertTrue(b.trackingPosition().equals(b.position()), phase + " changed tracking");
            reach(true, phase);
        }

        void checkTracker() {
            tracker.sendChanges();
            test.assertTrue(received.getBase().distanceTo(b.trackingPosition()) < 0.0005,
                    "Client delta base diverged: " + received.getBase() + " vs " + b.trackingPosition());
        }

        // Playback of input arrival, including a 20 ms client tick phase. This is not a socket benchmark.
        void playback(int tick) {
            int[][] rtt = {{50, 50}, {50, 90}, {90, 50}, {50, 150}};
            int scenario = tick / 6, age = tick % 6;
            int ackA = (rtt[scenario][0] + 20 + 49) / 50;
            int ackB = (rtt[scenario][1] + 20 + 49) / 50;
            if (age == 0) {
                place(3.2);
                received.setBase(target);
                tracker = new ServerEntity(test.getLevel(), b, 1, false, packet -> {
                    if (packet instanceof ClientboundMoveEntityPacket move && move.hasPosition()) {
                        received.setBase(received.decode(move.getXa(), move.getYa(), move.getZa()));
                    } else if (packet instanceof ClientboundTeleportEntityPacket abs) {
                        received.setBase(new Vec3(abs.getX(), abs.getY(), abs.getZ()));
                    }
                });
                send(0.5);
                DuelKnockback.sent(b, a, new ClientboundSetEntityMotionPacket(a.getId(), new Vec3(-0.5, 0.4, 0)));
                reach(true, "No penalty inside hit tick");
            } else {
                if (age == ackA) a.setPos(origin.add(-0.5, 0.4, 0));
                if (age == ackB) b.setPos(target.add(0.5, 0.4, 0));
                DuelKnockback.moved(a);
                DuelKnockback.moved(b);
                if (age == 1) {
                    DuelKnockback.select(a.getUUID(), true);
                    test.assertTrue(b.trackingPosition().x == target.x + 0.5
                            && a.trackingPosition().x == origin.x - 0.5, "Asymmetric first step");
                    reach(false, "Combined offsets");
                }
                if (age >= ackA || age > 2) test.assertTrue(a.trackingPosition().equals(a.position()), "Double A impulse");
                if (age >= ackB || age > 2) test.assertTrue(b.trackingPosition().equals(b.position()), "Double B impulse");
            }
            checkTracker();
        }

        boolean step(int tick) {
            // makeMockServerPlayerInLevel reports creative even after setGameMode(SURVIVAL).
            // The server restores the +2 range modifier every tick.
            for (ServerPlayer player : new ServerPlayer[]{a, b}) {
                player.getAttribute(Attributes.ENTITY_INTERACTION_RANGE).removeModifiers();
                test.assertTrue(player.entityInteractionRange() == 3.0, "Expected survival reach");
            }
            switch (tick) {
                case 0 -> {
                    a.server.setPvpAllowed(true);
                    for (ServerPlayer player : new ServerPlayer[]{a, b}) {
                        player.setGameMode(GameType.SURVIVAL);
                        player.getAttribute(Attributes.ATTACK_SPEED).setBaseValue(40);
                        // PlayerList registration is real, including the 60-tick spawn shield.
                        for (int i = 0; i < 61; i++) player.tick();
                        player.getAttribute(Attributes.ENTITY_INTERACTION_RANGE).removeModifiers();
                        player.invulnerableTime = 0;
                    }
                    watch("GAPPLEOP", true);
                    place(3.9);
                    a.setYRot(-90);
                    a.setSprinting(true);
                    float hp = b.getHealth();
                    a.connection.handleInteract(ServerboundInteractPacket.createAttackPacket(b, false));
                    test.assertTrue(b.getHealth() < hp, "Initial sprint attack failed");
                    test.assertTrue(b.position().equals(target) && b.getDeltaMovement().equals(Vec3.ZERO),
                            "Sending knockback changed server physics");
                    ordinary("Same tick");
                }
                case 1 -> {
                    Vec3 velocity = b.getDeltaMovement();
                    Vec3 shift = b.trackingPosition().subtract(target);
                    test.assertTrue(shift.x > 0.7 && shift.y > 0.4, "Missing final sprint impulse " + shift);
                    var absolute = new ClientboundTeleportEntityPacket(b);
                    test.assertTrue(absolute.getX() == b.trackingPosition().x, "Absolute tracker baseline mismatch");
                    reach(false, "Projected outside range");
                    test.assertTrue(b.position().equals(target) && b.getDeltaMovement().equals(velocity),
                            "Reading the forecast changed server physics");
                    float hp = a.getHealth();
                    b.connection.handleInteract(ServerboundInteractPacket.createAttackPacket(a, false));
                    test.assertTrue(a.getHealth() == hp, "Projected attacker reached a distant player");
                }
                case 2 -> {
                    test.assertTrue(b.trackingPosition().x > target.x + 0.8 && b.position().equals(target),
                            "Missing second step or real movement");
                    reach(false, "Second step");
                }
                case 3 -> {
                    ordinary("Expired forecast");
                    float hp = a.getHealth();
                    b.connection.handleInteract(ServerboundInteractPacket.createAttackPacket(a, false));
                    test.assertTrue(a.getHealth() < hp, "Return attack failed after expiry");
                }
                case 4 -> {
                    test.assertTrue(a.trackingPosition().x < origin.x, "No forecast for the other player");
                    // Same coordinates: an anchor comparison alone cannot detect this correction.
                    a.teleportTo(origin.x, origin.y, origin.z);
                    test.assertTrue(a.trackingPosition().equals(origin), "Teleport retained the forecast");
                    place(4.0);
                    send(-0.4);
                }
                case 5 -> {
                    test.assertTrue(b.trackingPosition().x < target.x, "Missing inward forecast");
                    reach(false, "Real distance exactly four");
                    place(3.75);
                    send(0.25);
                }
                case 6 -> {
                    test.assertTrue(b.trackingPosition().x == target.x + 0.25, "Wrong projected boundary");
                    reach(false, "Projected distance exactly four");
                    a.setPos(origin.add(0.01, 0, 0));
                    reach(true, "Just inside both limits");
                    a.setPos(origin);
                    DuelKnockback.off();
                    ordinary("Disabled mid-flight");
                    watch("GAPPLEOP", false);
                    place(3.9);
                    send(0.4);
                }
                case 7 -> {
                    ordinary("Shadow");
                    watch("CLASSIC", true);
                    send(0.4);
                }
                case 8 -> {
                    ordinary("Other kit");
                    watch("GAPPLEOP", true);
                    place(2.0);
                    send(0.4);
                }
                case 9 -> {
                    test.assertTrue(b.trackingPosition().x > target.x, "Missing projection before ACK");
                    b.setPos(target.add(0.4, 0.4, 0));
                    DuelKnockback.moved(b);
                    ordinary("Acknowledged knockback");
                    place(1.7);
                    var wall = b.blockPosition().east();
                    test.getLevel().setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
                    try {
                        send(0.8);
                    } finally {
                        test.getLevel().removeBlock(wall, false);
                    }
                }
                case 10 -> {
                    ordinary("Wall");
                }
                default -> {
                    playback(tick - 11);
                    if (tick == 34) return false;
                }
            }
            return true;
        }
    }
}
