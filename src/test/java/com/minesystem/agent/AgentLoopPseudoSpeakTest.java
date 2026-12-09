package com.minesystem.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AgentLoopPseudoSpeakTest {

    @Test
    void storeReplyUnwrapsLiteralPseudoSpeakAndStripsOtherPseudoCalls() {
        String raw = "[调用工具 player_status({})]\n"
                + "[调用工具 speak({\"expression\":\"idle\",\"final\":true,\"text\":\"熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。\"})]";
        assertEquals("[e:idle] 熔炉做好了。背包里还有不少木头，能拿来烧刚才打到的肉。",
                AgentLoop.storeReply(raw));
    }

    @Test
    void storeReplyReturnsEmptyWhenOnlyNonSpeakPseudoCallWasEmitted() {
        assertEquals("", AgentLoop.storeReply("[调用工具 find_recipes({\"item\":\"furnace\"})]"));
    }
}
