package com.minesystem.net;

import com.minesystem.recognize.Recognition;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Server-authored, small semantic gameplay fact; never a client assertion or a raw Forge event. */
public record GameplayEvidencePacket(UUID eventId, String type, String subject, String detail,
                                     String narration, String dimension, int delta, boolean once) {
    private static final int MAX_FIELD = 192;
    private static final Set<String> TYPES = Set.of("first_craft", "first_mod_use", "first_workstation",
            "first_dimension", "milestone", "first_login_day");
    private static final Set<String> DIMENSIONS = Set.of("", "regard", "curiosity", "familiarity");

    public GameplayEvidencePacket {
        if (eventId == null || !bounded(type) || !TYPES.contains(type) || !bounded(subject)
                || !bounded(detail) || !bounded(narration) || dimension == null || !DIMENSIONS.contains(dimension)
                || delta < -8 || delta > 8) throw new IllegalArgumentException("invalid gameplay evidence");
    }
    private static boolean bounded(String value) { return value != null && value.length() <= MAX_FIELD; }
    public static void encode(GameplayEvidencePacket p, FriendlyByteBuf b) {
        b.writeUUID(p.eventId); b.writeUtf(p.type, MAX_FIELD); b.writeUtf(p.subject, MAX_FIELD);
        b.writeUtf(p.detail, MAX_FIELD); b.writeUtf(p.narration, MAX_FIELD); b.writeUtf(p.dimension, 16);
        b.writeByte(p.delta); b.writeBoolean(p.once);
    }
    public static GameplayEvidencePacket decode(FriendlyByteBuf b) {
        return new GameplayEvidencePacket(b.readUUID(), b.readUtf(MAX_FIELD), b.readUtf(MAX_FIELD),
                b.readUtf(MAX_FIELD), b.readUtf(MAX_FIELD), b.readUtf(16), b.readByte(), b.readBoolean());
    }
    public void handle(Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context ctx = supplier.get();
        var connection = ctx.getNetworkManager();
        GameplayEvidenceNetwork.receive(connection, this);
        ctx.setPacketHandled(true);
    }
    public Recognition recognition() {
        if ("first_login_day".equals(type)) {
            String localDate = java.time.LocalDate.now(java.time.ZoneId.systemDefault()).toString();
            UUID daily = UUID.nameUUIDFromBytes(("aisys:login:" + localDate).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return Recognition.note(type, localDate, "", "今天第一次一起游玩")
                    .withAffinity("familiarity", 1)
                    .withAffinityEventId("familiarity", "recognition:first_login_day:" + localDate);
        }
        Recognition r = Recognition.note(type, subject, detail, narration);
        if (!dimension.isEmpty() && delta != 0) r = r.withAffinity(dimension, delta)
                .withAffinityEventId(dimension, semanticEventId());
        return once ? r.withOnce() : r;
    }
    private String semanticEventId() {
        if ("milestone".equals(type) || "first_dimension".equals(type) || "first_workstation".equals(type))
            return "recognition:" + type + ":" + subject;
        if ("first_mod_use".equals(type)) return "recognition:first_mod_play:" + subject;
        if ("first_craft".equals(type) && "curiosity".equals(dimension))
            return "recognition:first_mod_play:" + com.minesystem.recognize.GameplayEvidenceClassifier.modNamespace(subject);
        if ("first_craft".equals(type) && "regard".equals(dimension))
            return "recognition:equipment_progression:" + detail;
        return "gameplay-server:" + eventId;
    }
}
