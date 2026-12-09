package com.minesystem.net;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PanelNavigationPacketTest {
    @Test
    void exactGoalLineAndNodeSurviveTheServerRelay() {
        var original = new OpenPanelPacket("goals", "node \"one\"", "pack:chapter two");
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            OpenPanelPacket.encode(original, buffer);
            assertEquals(original, OpenPanelPacket.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test
    void legacyEntryConstructorKeepsAnEmptyGoalLine() {
        var original = new OpenPanelPacket("cards", "card_1");
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            OpenPanelPacket.encode(original, buffer);
            var decoded = OpenPanelPacket.decode(buffer);
            assertEquals("cards", decoded.panel());
            assertEquals("card_1", decoded.id());
            assertEquals("", decoded.goalSetId());
        } finally {
            buffer.release();
        }
    }
}
