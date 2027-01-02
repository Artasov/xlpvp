package com.xlpvp.test;

import com.mojang.authlib.GameProfile;
import com.xlpvp.main.ClassicPvpHandler;
import com.xlpvp.main.FishingRodKnockbackHandler;
import java.util.UUID;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.EntityHitResult;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("xlpvp")
@PrefixGameTestTemplate(false)
public final class SprintHitGameTests {
    @GameTest(template = "empty")
    public static void trainingHandsAndFirstHit(GameTestHelper test) {
        var a = test.makeMockServerPlayerInLevel();
        a.setGameMode(GameType.SURVIVAL);
        a.setPos(test.absoluteVec(new Vec3(1.5, 1, 1.5)));
        var b = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "Trainer"));
        b.setGameMode(GameType.SURVIVAL);
        b.setPos(a.position().add(1, 0, 0));
        var punches = new java.util.ArrayList<UUID>();
        for (String mode : new String[]{"TRAIN_AIM", "TRAIN_ROD", "FIRST_HIT"}) {
            var finish = com.xlpvp.main.DuelFeedback.watch(a.getUUID(), b.getUUID(), (id, signal) -> {
                if (signal.equals("punch")) punches.add(id);
            }, (id, distance) -> {}, mode);
            try {
                punches.clear();
                a.hurtTime = 0;
                a.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.FISHING_ROD));
                a.attack(b);
                test.assertTrue(punches.isEmpty(), "Rod counted as fist");
                a.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                a.attack(b);
                b.attack(a);
                b.attack(a);
                var expected = switch (mode) {
                    case "TRAIN_ROD" -> java.util.List.of(b.getUUID());
                    case "FIRST_HIT" -> java.util.List.of(a.getUUID());
                    default -> java.util.List.of();
                };
                test.assertTrue(a.hurtTime == (mode.equals("TRAIN_ROD") ? 10 : 0), "Unexpected punch feedback in " + mode);
                test.assertTrue(punches.equals(expected) && a.getHealth() == 20 && b.getHealth() == 20, mode + punches);
            } finally { finish.run(); }
        }
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void comboHitWindow(GameTestHelper test) {
        var a = test.makeMockServerPlayerInLevel();
        a.setGameMode(GameType.SURVIVAL);
        a.setPos(test.absoluteVec(new Vec3(1.5, 1, 1.5)));
        var b = test.makeMockPlayer(GameType.SURVIVAL);
        b.setPos(a.position().add(1, 0, 0));
        var finish = com.xlpvp.main.DuelFeedback.watch(a.getUUID(), b.getUUID(), (id, s) -> {}, (id, d) -> {}, "COMBO");
        a.setSprinting(false);
        b.setDeltaMovement(Vec3.ZERO);
        a.attack(b);
        float hp = b.getHealth();
        test.assertTrue(b.getDeltaMovement().distanceTo(new Vec3(0.23, 0.22, 0)) < 1e-6,
                "Unexpected opening combo impulse " + b.getDeltaMovement());
        test.runAfterDelay(2, () -> {
            b.tick();
            b.tick();
            b.setPos(a.position().add(1, 0, 0));
            a.attack(b);
            test.assertTrue(hp < 20 && b.getHealth() == hp, "Combo ignored two-tick protection");
        });
        test.runAfterDelay(3, () -> {
            b.tick();
            b.setPos(a.position().add(1, 0, 0));
            b.setDeltaMovement(0, 0.25, 0);
            a.setSprinting(true);
            a.attack(b);
            finish.run();
            test.assertTrue(b.getHealth() < hp && b.getDeltaMovement().distanceTo(new Vec3(0.295, 0.19627904, 0)) < 1e-6,
                    "Unexpected sprint combo on third tick, hp=" + b.getHealth() + ", velocity=" + b.getDeltaMovement());
            test.assertTrue(ClassicPvpHandler.isClassicPvpHitLocked(b), "Normal protection lost");
            test.succeed();
        });
    }

    @GameTest(template = "empty")
    public static void playerPacketsUseVanillaRangeLimit(GameTestHelper test) {
        var attacker = test.makeMockServerPlayerInLevel();
        attacker.setGameMode(GameType.SURVIVAL);
        attacker.setPos(test.absoluteVec(new Vec3(1.5, 1, 1.5)));
        var victim = test.makeMockPlayer(GameType.SURVIVAL);
        double range = attacker.entityInteractionRange();
        test.assertTrue(range == 3.0, "Survival reach changed");
        double radius = victim.getBbWidth() / 2.0;
        victim.setPos(attacker.position().add(0, 0, range + 1.0 + radius));
        test.assertTrue(test.getLevel().addFreshEntity(victim), "Could not register packet target");
        try {
            var packet = ServerboundInteractPacket.createAttackPacket(victim, false);
            float health = victim.getHealth();
            attacker.connection.handleInteract(packet);
            test.assertTrue(victim.getHealth() == health && !ClassicPvpHandler.canReachClassicTarget(attacker, victim),
                    "Attack at the packet limit was allowed");

            victim.setPos(attacker.position().add(0, 0, range + 0.87 + radius));
            test.assertTrue(!attacker.canInteractWithEntity(victim.getBoundingBox(), 0.0),
                    "Test needs a target outside the original reach");
            attacker.connection.handleInteract(packet);
            test.assertTrue(victim.getHealth() < health, "Server rejected a player still within packet range");
        } finally {
            victim.discard();
        }
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void onlyConnectedPlayersGetToleranceAgainstPlayers(GameTestHelper test) {
        var attacker = test.makeMockServerPlayerInLevel();
        attacker.setGameMode(GameType.SURVIVAL);
        attacker.setPos(test.absoluteVec(new Vec3(1.5, 1, 1.5)));
        var mob = test.spawnWithNoFreeWill(EntityType.ZOMBIE, 1, 1, 1);
        mob.setPos(attacker.position().add(0, 0, 3.8));
        test.assertTrue(!ClassicPvpHandler.canReachClassicTarget(attacker, mob), "Extra reach against a mob");
        var bot = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "ReachBot"));
        bot.setPos(attacker.position().add(0, 0, 3.8));
        test.assertTrue(!ClassicPvpHandler.canReachClassicTarget(bot, attacker), "Extra reach for a bot");
        test.assertTrue(ClassicPvpHandler.canReachClassicTarget(attacker, bot), "Player could not hit a moving bot");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void mobHitsKeepSprintAndMovement(GameTestHelper test) {
        var attacker = test.makeMockServerPlayerInLevel();
        attacker.setGameMode(GameType.SURVIVAL);
        // Keep both hits fully charged even when the mock player's attack ticker is zero.
        attacker.getAttribute(Attributes.ATTACK_SPEED).setBaseValue(40.0);
        var zombie = test.spawnWithNoFreeWill(EntityType.ZOMBIE, 1, 1, 1);
        var dragon = new EnderDragon(EntityType.ENDER_DRAGON, test.getLevel());

        attacker.setSprinting(true);
        checkMobSprintHit(test, attacker, zombie, zombie);
        checkMobSprintHit(test, attacker, dragon.head, dragon);
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void sprintBonusAppliesOncePerSprint(GameTestHelper test) {
        var attacker = test.makeMockServerPlayerInLevel();
        attacker.setGameMode(GameType.SURVIVAL);
        attacker.setPos(test.absoluteVec(new Vec3(1.5, 1.0, 1.5)));
        attacker.setYRot(0);

        checkImpulse(test, attacker, 0.4, 0.4, "Standing hit");
        attacker.setSprinting(true);
        checkImpulse(test, attacker, 0.8, 0.5, "First sprint hit");
        attacker.setSprinting(true);
        checkImpulse(test, attacker, 0.4, 0.4, "Held sprint");
        attacker.setSprinting(false);
        attacker.setSprinting(true);
        var immune = test.makeMockPlayer(GameType.SURVIVAL);
        immune.setInvulnerable(true);
        immune.setPos(attacker.position().add(0, 0, 1.5));
        attacker.attack(immune);
        test.assertTrue(immune.getHealth() == immune.getMaxHealth(), "Rejected hit dealt damage");
        checkImpulse(test, attacker, 0.8, 0.5, "Sprint restarted between ticks");

        var sword = new ItemStack(Items.IRON_SWORD);
        sword.enchant(attacker.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.KNOCKBACK), 2);
        attacker.setItemInHand(InteractionHand.MAIN_HAND, sword);
        checkImpulse(test, attacker, 1.4, 0.5, "Knockback II after spending sprint");
        attacker.setSprinting(false);
        attacker.setSprinting(true);
        checkImpulse(test, attacker, 1.8, 0.5, "First sprint hit with Knockback II");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void sprintResetAgainstMovingOpponent(GameTestHelper test) {
        var attacker = test.makeMockServerPlayerInLevel();
        attacker.setGameMode(GameType.SURVIVAL);
        attacker.setPos(test.absoluteVec(new Vec3(1.5, 1, 1.5)));
        var victim = test.makeMockPlayer(GameType.SURVIVAL);
        victim.setPos(attacker.position().add(1, 0, 0));
        attacker.attack(victim);
        attacker.setSprinting(true);
        long firstTick = test.getLevel().getServer().getTickCount();
        float health = victim.getHealth();
        victim.setDeltaMovement(Vec3.ZERO);
        attacker.attack(victim);
        test.assertTrue(victim.getHealth() == health && victim.getDeltaMovement().equals(Vec3.ZERO),
            "A swing during hit immunity should not knock the victim back");

        test.runAfterDelay(10, () -> {
            // This mock is not registered in the world. Advance its damage immunity as for a real player.
            for (int i = 0; i < 10; i++) victim.tick();
            victim.setPos(attacker.position().add(1, 0, 0));
            victim.setOnGround(false);
            victim.setDeltaMovement(0.2, -0.3, -0.2);
            attacker.setYRot(0);
            float beforeNextHit = victim.getHealth();
            int immunity = victim.invulnerableTime;
            attacker.attack(victim);
            var expected = new Vec3(0.5, 0.35, 0.3);
            test.assertTrue(victim.getHealth() < beforeNextHit, "The next hit should deal damage after "
                + (test.getLevel().getServer().getTickCount() - firstTick) + " ticks, immunity=" + immunity
                + ", health=" + beforeNextHit + " -> " + victim.getHealth());
            test.assertTrue(expected.distanceTo(victim.getDeltaMovement()) < 0.00001,
                "Side hit should keep half the motion, push away from attacker and add sprint along yaw: " + victim.getDeltaMovement());
            test.succeed();
        });
    }

    @GameTest(template = "empty")
    public static void swordAndRodShareTenTickHitProtection(GameTestHelper test) {
        var attacker = test.makeMockServerPlayerInLevel();
        attacker.setGameMode(GameType.SURVIVAL);
        attacker.setPos(test.absoluteVec(new Vec3(1.5, 1, 1.5)));
        attacker.setYRot(0);
        attacker.setSprinting(true);
        attacker.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SWORD));
        var rodFirst = test.makeMockPlayer(GameType.SURVIVAL);
        rodFirst.setPos(attacker.position().add(0, 0, 1.5));
        rodFirst.setOnGround(true);
        var hook = new FishingHook(attacker, test.getLevel(), 0, 0);
        rodImpact(hook, rodFirst);
        var firstImpulse = rodFirst.getDeltaMovement();
        test.assertTrue(firstImpulse.z > 0.4, "Rod should apply its impulse");
        attacker.attack(rodFirst);
        test.assertTrue(rodFirst.getHealth() == rodFirst.getMaxHealth(), "Sword dealt damage on the rod impact tick");
        test.assertTrue(rodFirst.getDeltaMovement().equals(firstImpulse), "Sword added a second impulse on the rod impact tick");

        var swordFirst = test.makeMockPlayer(GameType.SURVIVAL);
        swordFirst.setPos(attacker.position().add(0, 0, 1.5));
        swordFirst.setOnGround(true);
        attacker.attack(swordFirst);
        test.assertTrue(swordFirst.getHealth() < swordFirst.getMaxHealth(), "Sword should land first");

        test.runAfterDelay(9, () -> {
            attacker.attack(rodFirst);
            test.assertTrue(rodFirst.getHealth() == rodFirst.getMaxHealth(), "Shared protection expired before ten ticks");
            swordFirst.setDeltaMovement(Vec3.ZERO);
            rodImpact(hook, swordFirst);
            test.assertTrue(swordFirst.getDeltaMovement().equals(Vec3.ZERO), "Rod bypassed a recent sword hit");
        });
        test.runAfterDelay(10, () -> {
            attacker.attack(rodFirst);
            test.assertTrue(rodFirst.getHealth() < rodFirst.getMaxHealth(), "Shared protection lasted longer than ten ticks");
            test.succeed();
        });
    }

    private static void rodImpact(FishingHook hook, Player victim) {
        FishingRodKnockbackHandler.onBobberImpact(new ProjectileImpactEvent(hook, new EntityHitResult(victim)));
    }

    private static void checkMobSprintHit(GameTestHelper test, Player attacker, Entity hitbox, LivingEntity victim) {
        attacker.setPos(test.absoluteVec(new Vec3(1.5, 1.0, 1.5)));
        hitbox.setPos(attacker.position().add(0, 0, 1.5));
        Vec3 movement = new Vec3(0.2, 0.1, 0.3);
        attacker.setDeltaMovement(movement);
        float health = victim.getHealth();

        test.assertTrue(attacker.isSprinting() && attacker.getAttackStrengthScale(0.5F) > 0.9F,
            "Expected a fully charged sprint hit");
        attacker.attack(hitbox);

        test.assertTrue(victim.getHealth() < health, "Sprint hit did not damage the mob");
        test.assertTrue(attacker.isSprinting(), "Mob hit reset the attacker's sprint");
        test.assertTrue(attacker.getDeltaMovement().equals(movement), "Mob hit slowed the attacker");
    }

    private static void checkImpulse(GameTestHelper test, Player attacker, double horizontal, double vertical, String scenario) {
        // A fresh target isolates sprint state from the victim's ten-tick damage immunity.
        var victim = test.makeMockPlayer(GameType.SURVIVAL);
        victim.setPos(attacker.position().add(0, 0, 1.5));
        victim.setOnGround(true);
        attacker.attack(victim);
        test.assertTrue(victim.getHealth() < victim.getMaxHealth(), scenario + ": no damage");
        var expected = new Vec3(0, vertical, horizontal);
        test.assertTrue(expected.distanceTo(victim.getDeltaMovement()) < 0.00001, scenario + ": impulse " + victim.getDeltaMovement());
    }
}
