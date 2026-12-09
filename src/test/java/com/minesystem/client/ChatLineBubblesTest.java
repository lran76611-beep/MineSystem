package com.minesystem.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A turn's terminal text is the whole turn; bubbles that already hold its first lines are not repeated. */
class ChatLineBubblesTest {
    @Test void theTerminalTextLosesTheLinesAlreadyShown() {
        assertEquals("[e:idle] 一\n二\n三", AisysChatScreen.afterLines("[e:idle] 一\n二\n三", 0));
        assertEquals("二\n三", AisysChatScreen.afterLines("[e:idle] 一\n二\n三", 1));
        assertEquals("三", AisysChatScreen.afterLines("[e:idle] 一\n二\n三", 2));
        assertEquals("", AisysChatScreen.afterLines("一\n二\n", 2));
        assertEquals("二", AisysChatScreen.afterLines("一\n二", 5), "fewer lines than bubbles keeps the last");
    }
}
