package com.minesystem.net;

import com.minesystem.activity.ActivityEnvironmentSample;
import com.minesystem.activity.ActivityEvent;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** Bounded server-captured sample for one opt-in owner's current session. */
public record ActivityEnvironmentPacket(UUID token, long sequence, ActivityEnvironmentSample sample) {
    public static final int MAX_WIRE_BYTES = 4_096;

    public ActivityEnvironmentPacket {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(sample, "sample");
        if (sequence < 1 || sample.source() != ActivityEvent.Source.SERVER
                || sample.structures().size() > ActivityEnvironmentSample.MAX_STRUCTURES)
            throw new IllegalArgumentException("Invalid server environment packet");
    }

    public static void encode(ActivityEnvironmentPacket message, FriendlyByteBuf buffer) {
        Objects.requireNonNull(message, "message");
        buffer.writeUUID(message.token());
        buffer.writeLong(message.sequence());
        ActivityEnvironmentSample sample = message.sample();
        buffer.writeLong(sample.observedAt());
        buffer.writeUtf(sample.dimension(), ActivityEnvironmentSample.MAX_ID);
        buffer.writeUtf(sample.biome(), ActivityEnvironmentSample.MAX_ID);
        buffer.writeDouble(sample.x());
        buffer.writeDouble(sample.y());
        buffer.writeDouble(sample.z());
        buffer.writeUtf(sample.footBlock(), ActivityEnvironmentSample.MAX_ID);
        buffer.writeByte(sample.sky().ordinal());
        buffer.writeByte(sample.structureStatus().ordinal());
        buffer.writeByte(sample.discontinuity() ? 1 : 0);
        buffer.writeByte(sample.structures().size());
        for (String structure : sample.structures())
            buffer.writeUtf(structure, ActivityEnvironmentSample.MAX_ID);
    }

    public static ActivityEnvironmentPacket decode(FriendlyByteBuf buffer) {
        if (buffer.readableBytes() > MAX_WIRE_BYTES)
            throw new IllegalArgumentException("Environment packet exceeds wire limit");
        UUID token = buffer.readUUID();
        long sequence = buffer.readLong();
        long observedAt = buffer.readLong();
        String dimension = buffer.readUtf(ActivityEnvironmentSample.MAX_ID);
        String biome = buffer.readUtf(ActivityEnvironmentSample.MAX_ID);
        double x = buffer.readDouble();
        double y = buffer.readDouble();
        double z = buffer.readDouble();
        String footBlock = buffer.readUtf(ActivityEnvironmentSample.MAX_ID);
        ActivityEnvironmentSample.Sky[] skies = ActivityEnvironmentSample.Sky.values();
        ActivityEnvironmentSample.StructureStatus[] statuses = ActivityEnvironmentSample.StructureStatus.values();
        int skyIndex = buffer.readUnsignedByte();
        int statusIndex = buffer.readUnsignedByte();
        int discontinuity = buffer.readUnsignedByte();
        int count = buffer.readUnsignedByte();
        if (skyIndex >= skies.length || statusIndex >= statuses.length || discontinuity > 1
                || count > ActivityEnvironmentSample.MAX_STRUCTURES)
            throw new IllegalArgumentException("Invalid environment packet enum or count");
        List<String> structures = new ArrayList<>(count);
        for (int i = 0; i < count; i++) structures.add(buffer.readUtf(ActivityEnvironmentSample.MAX_ID));
        if (buffer.isReadable()) throw new IllegalArgumentException("Trailing environment packet data");
        ActivityEnvironmentSample sample = new ActivityEnvironmentSample(observedAt, dimension, biome,
                x, y, z, footBlock, skies[skyIndex], statuses[statusIndex], structures,
                ActivityEvent.Source.SERVER, discontinuity == 1);
        return new ActivityEnvironmentPacket(token, sequence, sample);
    }

    public static void handle(ActivityEnvironmentPacket message, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        Connection connection = context.getNetworkManager();
        context.enqueueWork(() -> ActivityEnvironmentNetwork.receive(connection, message));
        context.setPacketHandled(true);
    }
}
