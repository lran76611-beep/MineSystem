package com.minesystem.chat;

import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CardShareLinkTest {
    @Test void onlyOpaqueTokenEntersTheRunnableLink() {
        UUID token = UUID.randomUUID();
        Component message = CardShareLink.message("Player", "title\n/kill @a", token);
        Component link = message.getSiblings().get(message.getSiblings().size() - 1);
        assertNotNull(link.getStyle().getClickEvent());
        assertEquals(ClickEvent.Action.RUN_COMMAND, link.getStyle().getClickEvent().getAction());
        assertEquals("/minesystemcard receive " + token, link.getStyle().getClickEvent().getValue());
        assertNotNull(link.getStyle().getHoverEvent());
        assertNull(message.getStyle().getClickEvent(), "ordinary text is not a save trigger");
    }

    @Test void onlyCanonicalExactReceiveCommandsAuthorizeLocalClicks() {
        UUID token = UUID.randomUUID();
        assertEquals(token, CardShareLink.tokenFromCommand(CardShareLink.command(token)));
        for (String invalid : new String[] { "", "/minesystemcard receive 1-1-1-1-1", "/minesystemcard receive " + token + " extra",
                "/minesystemcard receive " + token + "\n", "minesystemcard receive " + token, "/other receive " + token }) {
            assertNull(CardShareLink.tokenFromCommand(invalid), invalid);
        }
        assertNull(CardShareLink.tokenFromCommand(null));
    }

    @Test void productionRoutesPublishChatOnlyAndDeliverOnlyToTheClickingPlayer() throws Exception {
        String server = Files.readString(Path.of("src/main/java/com/minesystem/server/CardSharing.java"));
        String publish = server.substring(server.indexOf("public static boolean publish"), server.indexOf("@SubscribeEvent"));
        assertTrue(publish.contains("broadcastSystemMessage(CardShareLink.message("));
        assertFalse(publish.contains("ReceiveCardPacket"));
        assertFalse(publish.contains("CardStore"));
        assertTrue(server.contains("Commands.literal(\"receive\")"));
        assertTrue(server.contains("context.getSource().getPlayer()"));
        assertTrue(server.contains("PacketDistributor.PLAYER.with(() -> player), new ReceiveCardPacket(token, offer.json())"));
        assertFalse(server.contains(".requires("), "receiving must not require operator privileges");
        assertTrue(server.contains("REGISTRIES.remove(event.getServer())"));
        String client = Files.readString(Path.of("src/main/java/com/minesystem/client/ClientCardSharing.java"));
        assertTrue(client.contains("minecraft.getConnection().getConnection() != connection"));
        assertTrue(client.contains("ScreenEvent.MouseButtonPressed.Pre event"));
        assertTrue(client.contains("event.getButton() != 0"));
        assertTrue(client.contains("event.getScreen() instanceof ChatScreen"));
        assertTrue(client.contains("Screen.hasShiftDown()"));
        assertTrue(client.contains("getClickedComponentStyleAt(event.getMouseX(), event.getMouseY())"));
        assertTrue(client.contains("click.getAction() != ClickEvent.Action.RUN_COMMAND"));
        assertTrue(client.contains("CardShareLink.tokenFromCommand(click.getValue())"));
        assertTrue(client.contains("INTENTS.begin(minecraft.getConnection().getConnection(), token,"));
        int guard = client.indexOf("!INTENTS.consume(connection, token,");
        assertTrue(guard >= 0 && guard < client.indexOf("CardStore.receiveShared(json)"));
        assertTrue(client.contains("public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event)"));
        assertTrue(client.contains("INTENTS.clear();"));
        assertTrue(client.contains("PUBLISH_REQUESTS.cancel();"));
        assertFalse(client.contains("ChatStore"));
        assertFalse(client.contains("recordReference"));
        assertFalse(client.contains("sendCommand"));
    }
}
