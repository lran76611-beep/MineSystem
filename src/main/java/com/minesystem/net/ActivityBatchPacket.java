package com.minesystem.net;

import com.minesystem.activity.ActivityEvent;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Server-authoritative, bounded facts for the subscribing connection only. */
public record ActivityBatchPacket(UUID token, long sequence, boolean incomplete, List<ActivityEvent> events) {
    public static final int MAX_EVENTS = 64;
    public static final int MAX_SUBJECT_UTF8 = ActivityEvent.MAX_SUBJECT * 3;

    public ActivityBatchPacket {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(events, "events");
        if (sequence < 1 || events.size() > MAX_EVENTS) throw new IllegalArgumentException("Invalid activity batch bounds");
        events = List.copyOf(events);
        for (ActivityEvent event : events) validateEvent(event);
    }

    private static void validateEvent(ActivityEvent event) {
        Objects.requireNonNull(event, "event");
        if (event.source() != ActivityEvent.Source.SERVER
                || event.subject().length() > ActivityEvent.MAX_SUBJECT
                || event.subject().getBytes(StandardCharsets.UTF_8).length > MAX_SUBJECT_UTF8) {
            throw new IllegalArgumentException("Invalid server activity fact");
        }
    }

    public static void encode(ActivityBatchPacket message, FriendlyByteBuf buffer) {
        Objects.requireNonNull(message, "message");
        buffer.writeUUID(message.token());
        buffer.writeLong(message.sequence());
        buffer.writeByte(message.incomplete() ? 1 : 0);
        buffer.writeByte(message.events().size());
        for (ActivityEvent event : message.events()) {
            validateEvent(event);
            buffer.writeByte(event.kind().ordinal());
            buffer.writeUtf(event.subject(), ActivityEvent.MAX_SUBJECT);
            buffer.writeLong(event.firstAt());
            buffer.writeLong(event.lastAt());
            buffer.writeLong(event.amount());
            buffer.writeLong(event.occurrences());
        }
    }

    public static ActivityBatchPacket decode(FriendlyByteBuf buffer) {
        UUID token = buffer.readUUID();
        long sequence = buffer.readLong();
        int incompleteValue = buffer.readUnsignedByte();
        if (incompleteValue > 1) throw new IllegalArgumentException("Invalid activity gap flag");
        int count = buffer.readUnsignedByte();
        if (count > MAX_EVENTS) throw new IllegalArgumentException("Too many activity facts");

        List<ActivityEvent> events = new ArrayList<>(count);
        ActivityEvent.Kind[] kinds = ActivityEvent.Kind.values();
        for (int i = 0; i < count; i++) {
            int kindIndex = buffer.readUnsignedByte();
            if (kindIndex >= kinds.length) throw new IllegalArgumentException("Invalid activity kind");
            String subject = buffer.readUtf(ActivityEvent.MAX_SUBJECT);
            if (subject.getBytes(StandardCharsets.UTF_8).length > MAX_SUBJECT_UTF8)
                throw new IllegalArgumentException("Activity subject is too large");
            long firstAt = buffer.readLong();
            long lastAt = buffer.readLong();
            long amount = buffer.readLong();
            long occurrences = buffer.readLong();
            events.add(new ActivityEvent(kinds[kindIndex], subject, firstAt, lastAt,
                    amount, occurrences, ActivityEvent.Source.SERVER));
        }
        return new ActivityBatchPacket(token, sequence, incompleteValue == 1, events);
    }

    public static void handle(ActivityBatchPacket message, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        Connection connection = context.getNetworkManager();
        context.enqueueWork(() -> ActivityNetwork.receive(connection, message));
        context.setPacketHandled(true);
    }
}
