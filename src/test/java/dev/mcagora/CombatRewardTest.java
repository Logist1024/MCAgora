package dev.mcagora;

import dev.mcagora.economy.CombatReward;
import dev.mcagora.support.TestEnv;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CombatRewardTest {
    @Test
    void probabilityBoundsAndAmountsAreInCents() {
        var mob = TestEnv.uuid(1);
        assertEquals(0, CombatReward.cents(mob, 0, 10, 20));
        assertEquals(200, CombatReward.cents(mob, 100, 2, 2));
        assertEquals(100L * Integer.MAX_VALUE, CombatReward.cents(mob, 100, Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> CombatReward.cents(mob, 101, 1, 5));
        assertThrows(IllegalArgumentException.class, () -> CombatReward.cents(mob, 50, 2, 1));
    }

    @Test
    void mobReplayCannotRerollOrDuplicateCredit() throws Exception {
        try (var env = TestEnv.create()) {
            var player = TestEnv.uuid(1);
            env.seed(player, "tester", 1);
            long total = 0;
            int paid = 0;
            for (int i = 2; i < 34; i++) {
                var mob = TestEnv.uuid(i);
                long cents = CombatReward.cents(mob, 50, 1, 3);
                assertEquals(cents, CombatReward.cents(mob, 50, 1, 3));
                if (cents == 0) continue;
                assertTrue(cents == 100 || cents == 200 || cents == 300);
                for (int j = 0; j < 2; j++) {
                    TestEnv.awaitOk(env.ledger.wallet().credit(player, "combat:" + mob, cents, "COMBAT", i + j));
                }
                paid++;
                total += cents;
            }
            assertTrue(paid > 0 && paid < 32);
            assertEquals(total, env.balanceOf(player));
            assertEquals(paid, TestEnv.awaitOk(env.ledger.wallet().history(player, 100)).value.size());
        }
    }
}
