package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import com.chronofield.core.GateSettings;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** S2C: open the Chronometer Gate screen; times are in ticks, 0 for none. */
public record OpenGateScreenPayload(BlockPos pos, GateSettings settings, int lastTime, int bestTime)
        implements CustomPacketPayload {

    public static final Type<OpenGateScreenPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "open_gate_screen"));

    public static final StreamCodec<RegistryFriendlyByteBuf, OpenGateScreenPayload> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeBlockPos(p.pos);
                UpdateGatePayload.writeSettings(buf, p.settings);
                buf.writeVarInt(p.lastTime);
                buf.writeVarInt(p.bestTime);
            },
            buf -> new OpenGateScreenPayload(buf.readBlockPos(), UpdateGatePayload.readSettings(buf),
                    buf.readVarInt(), buf.readVarInt()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
