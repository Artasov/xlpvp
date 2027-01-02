package com.xlpvp.test;

import com.xlpvp.main.ClassicPvpHandler;
import com.xlpvp.main.DuelFeedback;
import com.xlpvp.mixin.LivingEntityHurtAccessor;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("xlpvp")
@PrefixGameTestTemplate(false)
public final class PearlHitLockGameTests {
    @GameTest(template = "empty")
    public static void damageWithoutKnockbackStartsClassicProtection(GameTestHelper test) {
        var attacker = test.makeMockServerPlayerInLevel();
        attacker.setGameMode(GameType.SURVIVAL);
        attacker.setPos(test.absoluteVec(new Vec3(1.5, 1, 1.5)));
        attacker.setSprinting(false);
        attacker.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_SWORD));
        attacker.getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(4);
        attacker.getAttribute(Attributes.ATTACK_SPEED).setBaseValue(20);
        attacker.resetAttackStrengthTicker();
        var victim = test.makeMockPlayer(GameType.SURVIVAL);
        victim.setPos(attacker.position().add(1, 0, 0));
        victim.setDeltaMovement(Vec3.ZERO);
        // Replay the target state after a zero-damage pearl. Plain NeoForge ignores zero damage.
        victim.invulnerableTime = 13;
        ((LivingEntityHurtAccessor) victim).xlpvp$setLastHurt(0);
        var finish = DuelFeedback.watch(attacker.getUUID(), victim.getUUID(), (id, s) -> {}, (id, d) -> {}, "GAPPLEOP");
        attacker.attack(victim);
        float hp = victim.getHealth();
        test.assertTrue(hp < victim.getMaxHealth() && victim.invulnerableTime == 13
                && victim.getDeltaMovement().equals(Vec3.ZERO), "Expected damage without a base or sprint impulse");

        // The mock victim is not ticking in the level. Replay the two follow-up packets' immunity values.
        test.runAfterDelay(1, () -> {
            victim.invulnerableTime = 11;
            victim.setPos(attacker.position().add(1, 0, 0));
            attacker.attack(victim);
            test.assertTrue(victim.getHealth() == hp, "Stronger follow-up bypassed classic protection");
        });
        test.runAfterDelay(2, () -> {
            victim.invulnerableTime = 10;
            victim.setPos(attacker.position().add(1, 0, 0));
            attacker.attack(victim);
            test.assertTrue(victim.getHealth() == hp, "Vanilla immunity expired before classic protection");
        });
        test.runAfterDelay(9, () -> test.assertTrue(ClassicPvpHandler.isClassicPvpHitLocked(victim),
                "Classic protection expired early"));
        test.runAfterDelay(10, () -> {
            try {
                victim.invulnerableTime = 0;
                victim.setPos(attacker.position().add(1, 0, 0));
                attacker.attack(victim);
                test.assertTrue(victim.getHealth() < hp, "Blocked attempts extended classic protection");
            } finally {
                finish.run();
            }
            test.succeed();
        });
    }
}
