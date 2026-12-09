package com.minesystem.server;

import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.tasks.Reward;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class GoalSettlementTest {
    @Test void successfulSettlementSurvivesRoundTripAndDoesNotReplay() {
        BaseGoal goal = goal();
        GoalProgress progress = new GoalProgress("test");
        progress.complete(goal.id);
        AtomicInteger paid = new AtomicInteger();
        GoalAuthority.settle(progress, goal, reward -> { paid.incrementAndGet(); return ServerRewards.Outcome.GRANTED; });
        GoalAuthority.settle(GoalProgress.fromJson(progress.toJson()), goal,
                reward -> { paid.incrementAndGet(); return ServerRewards.Outcome.GRANTED; });
        assertEquals(1, paid.get());
        assertTrue(progress.isRewardClaimed(goal.id, "r"));
    }
    @Test void failuresRemainOwedAndImportedOrIncompleteGoalsNeverPay() {
        BaseGoal goal = goal();
        GoalProgress progress = new GoalProgress("test");
        GoalAuthority.settle(progress, goal, reward -> { fail("incomplete"); return null; });
        progress.complete(goal.id);
        GoalAuthority.settle(progress, goal, reward -> ServerRewards.Outcome.FAILED);
        assertFalse(progress.isRewardClaimed(goal.id, "r"));
        goal.ftbQuestId = "A1";
        GoalAuthority.settle(progress, goal, reward -> { fail("FTB owns rewards"); return null; });
        goal.ftbQuestId = "";
        GoalAuthority.settle(progress, goal, reward -> ServerRewards.Outcome.GRANTED);
        assertTrue(progress.isRewardClaimed(goal.id, "r"));
    }
    private static BaseGoal goal() {
        BaseGoal goal = new BaseGoal(); goal.id = "g";
        goal.rewards.add(new Reward("r", Reward.XP, "", 5, ""));
        return goal;
    }
}
