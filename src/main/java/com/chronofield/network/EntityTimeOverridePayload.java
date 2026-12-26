package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C payload syncing per-entity temporal overrides to nearby clients:
 * - remainingTicks <= 0: clear override
 * - scale == -1.0f: mob has Temporal Immunity potion active (treat as normal outside ANOMALY)
 * - scale == 0.0f: local stasis
 * - scale > 0.0f: per-entity dilation override (e.g. Time Siphon slow/haste)
 * - linked: the time comes from a Sync Arrow link; it replaces whatever fields would do (scale 0 = frozen)
 */
public record EntityTimeOverridePayload(int entityId, float scale, int remainingTicks, boolean linked) implements CustomPacketPayload {
    public static final Type<EntityTimeOverridePayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "entity_time_override")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, EntityTimeOverridePayload> STREAM_CODEC =
            StreamCodec.of(
                    (buf, p) -> {
                        buf.writeVarInt(p.entityId);
                        buf.writeFloat(p.scale);
                        buf.writeVarInt(p.remainingTicks);
                        buf.writeBoolean(p.linked);
                    },
                    buf -> {
                        int entityId = buf.readVarInt();
                        float raw = buf.readFloat();
                        float scale = Float.isFinite(raw) ? Math.clamp(raw, -1.0f, 4.0f) : 1.0f;
                        int remainingTicks = buf.readVarInt();
                        boolean linked = buf.readBoolean();
                        return new EntityTimeOverridePayload(entityId, scale, remainingTicks, linked);
                    }
            );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
