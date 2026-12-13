package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C visual/audio pulse emitted during Rewind playback so clients render reverse-implosion
 * violet particles and temporal rewind cues without transmitting full delta buffers.
 */
public record RewindEffectPayload(String fieldId, double x, double y, double z, int particleCount)
        implements CustomPacketPayload {
    public static final Type<RewindEffectPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "rewind_fx")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, RewindEffectPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buf, p) -> {
                        buf.writeUtf(p.fieldId, 128);
                        buf.writeDouble(p.x);
                        buf.writeDouble(p.y);
                        buf.writeDouble(p.z);
                        buf.writeVarInt(p.particleCount);
                    },
                    buf -> new RewindEffectPayload(
                            buf.readUtf(128),
                            buf.readDouble(), buf.readDouble(), buf.readDouble(),
                            buf.readVarInt()
                    )
            );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
