package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight S2C preview payload sent ONLY to players holding or wearing a Foresight Lens.
 * Contains predicted Rewind start points and Pocket Watch / Time Lock return destinations.
 */
public record ForesightSyncPayload(List<Marker> markers) implements CustomPacketPayload {
    public static final int MAX_MARKERS = 32;

    public static final byte KIND_REWIND_MOB = 0;
    public static final byte KIND_REWIND_PLAYER = 1;
    public static final byte KIND_WATCH_PLAYER = 2;
    public static final byte KIND_WATCH_SELF = 3;
    public static final byte KIND_BOOKMARK_SELF = 4;

    public record Marker(
            byte kind,
            int entityId,
            double x, double y, double z,
            float yRot,
            float width, float height
    ) {}

    public static final Type<ForesightSyncPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "foresight_sync")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, ForesightSyncPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buf, p) -> {
                        int count = Math.min(MAX_MARKERS, p.markers.size());
                        buf.writeVarInt(count);
                        for (int i = 0; i < count; i++) {
                            Marker m = p.markers.get(i);
                            buf.writeByte(m.kind);
                            buf.writeVarInt(m.entityId);
                            buf.writeDouble(m.x);
                            buf.writeDouble(m.y);
                            buf.writeDouble(m.z);
                            buf.writeFloat(m.yRot);
                            buf.writeFloat(m.width);
                            buf.writeFloat(m.height);
                        }
                    },
                    buf -> {
                        int count = Math.clamp(buf.readVarInt(), 0, MAX_MARKERS);
                        List<Marker> markers = new ArrayList<>(count);
                        for (int i = 0; i < count; i++) {
                            byte kind = buf.readByte();
                            int entityId = buf.readVarInt();
                            double x = buf.readDouble();
                            double y = buf.readDouble();
                            double z = buf.readDouble();
                            float yRot = buf.readFloat();
                            float width = buf.readFloat();
                            float height = buf.readFloat();
                            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) continue;
                            if (!Float.isFinite(yRot)) yRot = 0.0f;
                            if (!Float.isFinite(width) || width < 0.1f) width = 0.6f;
                            if (!Float.isFinite(height) || height < 0.1f) height = 1.8f;
                            markers.add(new Marker(kind, entityId, x, y, z, yRot,
                                    Math.min(width, 4.0f), Math.min(height, 4.0f)));
                        }
                        return new ForesightSyncPayload(markers);
                    }
            );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
