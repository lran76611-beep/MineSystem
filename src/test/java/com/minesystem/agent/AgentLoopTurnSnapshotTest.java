package com.minesystem.agent;

import org.junit.jupiter.api.Test;
import java.lang.reflect.Method;
import static org.junit.jupiter.api.Assertions.*;

class AgentLoopTurnSnapshotTest {
    private static AgentLoop loop() { return new AgentLoop(null, null, null); }
    private static AgentLoop.TurnSnapshot start(AgentLoop loop) throws Exception {
        Method method = AgentLoop.class.getDeclaredMethod("newTurnSnapshot");
        method.setAccessible(true);
        Object mutable = method.invoke(loop);
        var exposed = mutable.getClass().getDeclaredField("exposed");
        exposed.setAccessible(true);
        exposed.setBoolean(mutable, true);
        Method snapshot = mutable.getClass().getDeclaredMethod("snapshot");
        snapshot.setAccessible(true);
        return (AgentLoop.TurnSnapshot) snapshot.invoke(mutable);
    }
    private static void publish(Object loop, long id, String field, Object value) throws Exception {
        var mapField = AgentLoop.class.getDeclaredField("turnSnapshots");
        mapField.setAccessible(true);
        Object mutable = ((java.util.Map<?, ?>) mapField.get(loop)).get(id);
        var target = mutable.getClass().getDeclaredField(field);
        target.setAccessible(true);
        target.set(mutable, value);
    }

    @Test
    void completedAttachedTurnRemainsItsOwnSnapshotWhenNextTurnStarts() throws Exception {
        AgentLoop loop = loop();
        AgentLoop.TurnSnapshot first = start(loop);
        publish(loop, first.id(), "text", "first complete answer");
        publish(loop, first.id(), "outcome", new AgentLoop.TurnOutcome(
                AgentLoop.TurnStatus.COMPLETE, "first complete answer", null));
        AgentLoop.TurnSnapshot second = start(loop);
        publish(loop, second.id(), "text", "second turn partial");
        assertNotEquals(first.id(), second.id());
        AgentLoop.TurnSnapshot settled = loop.turnSnapshot(first.id());
        assertEquals("first complete answer", settled.streamingText());
        assertEquals(AgentLoop.TurnStatus.COMPLETE, settled.outcome().status());
        assertEquals("second turn partial", loop.currentTurnSnapshot().streamingText());
    }

    @Test
    void retainedSnapshotsAreBounded() throws Exception {
        AgentLoop loop = loop();
        long first = start(loop).id();
        for (int i = 0; i < 9; i++) start(loop);
        assertNull(loop.turnSnapshot(first));
    }

    @Test
    void screenHandleSurvivesMapEvictionUntilConversationBindingChanges() throws Exception {
        AgentLoop loop = loop();
        AgentLoop.TurnSnapshot first = start(loop);
        AgentLoop.TurnHandle handle = loop.turnHandle(first.id());
        publish(loop, first.id(), "text", "attached screen still owns this turn");
        for (int i = 0; i < 9; i++) start(loop);
        assertEquals("attached screen still owns this turn", handle.snapshot().streamingText());
    }
    @Test
    void clearingConversationInvalidatesScreenRetainedHandle() throws Exception {
        AgentLoop loop = loop();
        AgentLoop.TurnSnapshot first = start(loop);
        AgentLoop.TurnHandle handle = loop.turnHandle(first.id());
        loop.forgetConversation();
        assertNull(handle.snapshot());
    }
}
