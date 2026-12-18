package com.xlpvp.test;

import com.mojang.authlib.GameProfile;
import com.xlpvp.trace.DuelTrace;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

@GameTestHolder("xlpvp")
@PrefixGameTestTemplate(false)
public final class DuelTraceGameTests {
    @GameTest(template = "empty")
    public static void independentDuelRecordings(GameTestHelper test) {
        var a = test.makeMockServerPlayerInLevel();
        var b = test.makeMockServerPlayerInLevel();
        var c = test.makeMockServerPlayerInLevel();
        var bot = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "TraceBot"));
        test.getLevel().addNewPlayer(bot);
        UUID pvp = UUID.randomUUID();
        UUID practice = UUID.randomUUID();
        try {
            DuelTrace.start(pvp, a.getUUID(), b.getUUID(), "CLASSIC", -1);
            String botFile = DuelTrace.start(practice, c.getUUID(), bot.getUUID(), "GAPPLE", 0);
            test.assertTrue(botFile.contains("Бот-0%") && botFile.contains("GAPPLE"), "Missing practice metadata");
            test.assertTrue(DuelTrace.pair(a, b) && DuelTrace.pair(bot, c), "A participant was lost");
            test.assertTrue(!DuelTrace.pair(a, bot) && !DuelTrace.pair(c, b), "Mixed two duels");
            DuelTrace.marker(pvp, "duel_combat_start", "pvp");
            DuelTrace.event(bot, c, "melee_attempt");
            DuelTrace.end(pvp, "test");
            test.assertTrue(!DuelTrace.duelActive(a) && !DuelTrace.duelActive(b), "Stale participant index");
            test.assertTrue(DuelTrace.isRecording(practice) && DuelTrace.pair(c, bot), "Stopped another duel");
            DuelTrace.start(pvp, a.getUUID(), b.getUUID(), "CLASSIC", -1);
            test.assertTrue(DuelTrace.pair(a, b), "Could not restart recording for a live duel");
        } finally {
            DuelTrace.end(pvp, "test");
            DuelTrace.end(practice, "test");
            bot.discard();
        }
        test.succeed();
    }
}
