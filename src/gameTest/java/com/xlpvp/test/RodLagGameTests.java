package com.xlpvp.test;

import com.xlpvp.main.ClassicPvpHandler;
import com.xlpvp.main.FishingHookAttachment;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.AfterBatch;
import net.minecraft.gametest.framework.BeforeBatch;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("xlpvp")
@PrefixGameTestTemplate(false)
public final class RodLagGameTests {
    private static boolean pvp;

    @BeforeBatch(batch = "rod_lag")
    public static void enableCombat(ServerLevel level) {
        pvp = level.getServer().isPvpAllowed();
        level.getServer().setPvpAllowed(true);
    }

    @AfterBatch(batch = "rod_lag")
    public static void restoreCombat(ServerLevel level) {
        level.getServer().setPvpAllowed(pvp);
    }

    // The ray is 0.4 blocks off centre at the old position and 0.7 after a strafe.
    private record Lane(ServerPlayer owner, ServerPlayer target, Vec3 origin) {
        private FishingHook cast() {
            var hook = new FishingHook(owner, owner.level(), 0, 0);
            hook.setPos(origin.add(-0.4, 1.0, -1.5));
            hook.setDeltaMovement(0, 0, 1.5);
            // Let the world tick it before LevelTickEvent.Post captures the next snapshot.
            if (!owner.level().addFreshEntity(hook)) throw new AssertionError("Hook did not spawn");
            return hook;
        }

        private void strafe() {
            target.setPos(origin.add(0.3, 0, 0));
        }
    }

    private static Lane lane(GameTestHelper test) {
        ServerPlayer owner = test.makeMockServerPlayerInLevel();
        ServerPlayer target = test.makeMockServerPlayerInLevel();
        owner.setGameMode(GameType.SURVIVAL);
        target.setGameMode(GameType.SURVIVAL);
        owner.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.FISHING_ROD));
        Vec3 origin = test.absoluteVec(new Vec3(1.5, 24, 1.5));
        owner.setPos(origin.add(0, 0, -4));
        target.setPos(origin);
        return new Lane(owner, target, origin);
    }

    @GameTest(template = "empty", batch = "rod_lag")
    public static void strafeRecoversOneHitAndRespectsLock(GameTestHelper test) {
        Lane lane = lane(test);
        test.runAfterDelay(1, () -> {
            lane.strafe();
            var hook = lane.cast();
            test.runAfterDelay(1, () -> {
                test.assertTrue(hook.getHookedIn() == lane.target, "Missed one-tick strafe");
                var contact = ((FishingHookAttachment) hook).xlpvp$getContact();
                test.assertTrue(contact != null && contact.targetId() == lane.target.getId(), "No synchronized hook");
                test.assertTrue(ClassicPvpHandler.isClassicPvpHitLocked(lane.target), "Normal impact handler did not run");
                hook.discard();
                var repeated = lane.cast();
                test.runAfterDelay(1, () -> {
                    test.assertTrue(repeated.getHookedIn() == null, "Recovered a second hit during protection");
                    test.succeed();
                });
            });
        });
    }

    @GameTest(template = "empty", batch = "rod_lag")
    public static void secondTickStillCounts(GameTestHelper test) {
        Lane lane = lane(test);
        test.runAfterDelay(1, lane::strafe);
        test.runAfterDelay(2, () -> {
            var hook = lane.cast();
            test.runAfterDelay(1, () -> {
                test.assertTrue(hook.getHookedIn() == lane.target, "Missed two-tick strafe");
                test.succeed();
            });
        });
    }

    @GameTest(template = "empty", batch = "rod_lag")
    public static void thirdTickExpires(GameTestHelper test) {
        Lane lane = lane(test);
        test.runAfterDelay(1, lane::strafe);
        test.runAfterDelay(3, () -> {
            var hook = lane.cast();
            test.runAfterDelay(1, () -> {
                test.assertTrue(hook.tickCount > 0 && hook.getHookedIn() == null, "Used a stale hitbox");
                test.succeed();
            });
        });
    }

    @GameTest(template = "empty", batch = "rod_lag")
    public static void blockAndSwitchedSlotPreventRecovery(GameTestHelper test) {
        Lane lane = lane(test);
        test.runAfterDelay(1, () -> {
            lane.strafe();
            var hook = lane.cast();
            BlockPos wall = BlockPos.containing(lane.origin.add(-0.4, 1, -0.9));
            test.getLevel().setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
            test.runAfterDelay(1, () -> {
                test.getLevel().removeBlock(wall, false);
                test.assertTrue(hook.tickCount > 0 && hook.getHookedIn() == null, "Recovered through a wall");
                hook.discard();
                var switched = lane.cast();
                lane.owner.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SWORD));
                test.runAfterDelay(1, () -> {
                    test.assertTrue(switched.isRemoved() && switched.getHookedIn() == null, "Used an inactive cast");
                    test.assertTrue(!ClassicPvpHandler.isClassicPvpHitLocked(lane.target), "Unexpected impulse");
                    test.succeed();
                });
            });
        });
    }

    @GameTest(template = "empty", batch = "rod_lag")
    public static void historicalMarginAloneCannotHit(GameTestHelper test) {
        Lane lane = lane(test);
        test.runAfterDelay(1, () -> {
            lane.strafe();
            var hook = lane.cast();
            // Within the ordinary 0.3 projectile margin, but 0.15 outside the old body.
            hook.setPos(lane.origin.add(-0.45, 1, -1.5));
            expectMiss(test, lane, hook, "Combined the full hit margin with lag compensation");
        });
    }

    @GameTest(template = "empty", batch = "rod_lag")
    public static void alreadyInsideIsNotANewEntry(GameTestHelper test) {
        Lane lane = lane(test);
        test.runAfterDelay(1, () -> {
            lane.target.setPos(lane.origin.add(0.15, 0, -0.2));
            var hook = lane.cast();
            hook.setPos(lane.origin.add(-0.4, 1, -0.68));
            expectMiss(test, lane, hook, "Turned an exit from the current box into a hit");
        });
    }

    @GameTest(template = "empty", batch = "rod_lag")
    public static void oldHitCannotPullDistantPlayer(GameTestHelper test) {
        Lane lane = lane(test);
        test.runAfterDelay(1, () -> {
            lane.target.setPos(lane.origin.add(0.55, 0, 0));
            expectMiss(test, lane, lane.cast(), "Hit a player too far from the live trajectory");
        });
    }

    private static void expectMiss(GameTestHelper test, Lane lane, FishingHook hook, String message) {
        test.runAfterDelay(1, () -> {
            test.assertTrue(hook.tickCount > 0 && !hook.isRemoved() && hook.getHookedIn() == null
                    && !ClassicPvpHandler.isClassicPvpHitLocked(lane.target), message);
            hook.discard();
            test.succeed();
        });
    }

    @GameTest(template = "empty", batch = "rod_lag")
    public static void directHitBeatsHistoricalTarget(GameTestHelper test) {
        Lane lane = lane(test);
        ServerPlayer direct = test.makeMockServerPlayerInLevel();
        direct.setGameMode(GameType.SURVIVAL);
        direct.setPos(lane.origin.add(-0.4, 0, 0.4));
        test.runAfterDelay(1, () -> {
            lane.strafe();
            var hook = lane.cast();
            test.runAfterDelay(1, () -> {
                test.assertTrue(hook.getHookedIn() == direct, "Replaced a normal hit with a historical hit");
                test.assertTrue(!ClassicPvpHandler.isClassicPvpHitLocked(lane.target), "Hit both players");
                test.succeed();
            });
        });
    }

    @GameTest(template = "empty", batch = "rod_lag")
    public static void casterTeleportInterruptsRecovery(GameTestHelper test) {
        Lane lane = lane(test);
        test.runAfterDelay(1, () -> {
            lane.strafe();
            var hook = lane.cast();
            Vec3 to = lane.owner.position().add(0.25, 0, 0);
            lane.owner.teleportTo(to.x, to.y, to.z);
            test.runAfterDelay(1, () -> {
                test.assertTrue(hook.tickCount > 0 && hook.getHookedIn() == null, "Used a pre-teleport cast");
                test.succeed();
            });
        });
    }

    @GameTest(template = "empty", batch = "rod_lag")
    public static void shortTeleportClearsPreviousBox(GameTestHelper test) {
        Lane lane = lane(test);
        test.runAfterDelay(1, () -> {
            Vec3 dest = lane.origin.add(0.3, 0, 0);
            lane.target.teleportTo(dest.x, dest.y, dest.z);
            var hook = lane.cast();
            test.runAfterDelay(1, () -> {
                test.assertTrue(hook.tickCount > 0 && hook.getHookedIn() == null, "Rewound across a short teleport");
                test.succeed();
            });
        });
    }
}
