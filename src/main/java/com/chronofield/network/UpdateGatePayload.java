package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import com.chronofield.core.GateSettings;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** C2S: new settings for the track of the gate at {@code pos}. */
public record UpdateGatePayload(BlockPos pos, GateSettings settings, boolean clearRecordings) implements CustomPacketPayload {

    public static final Type<UpdateGatePayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "update_gate"));

    public static final StreamCodec<RegistryFriendlyByteBuf, UpdateGatePayload> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeBlockPos(p.pos);
                writeSettings(buf, p.settings);
                buf.writeBoolean(p.clearRecordings);
            },
            buf -> new UpdateGatePayload(buf.readBlockPos(), readSettings(buf), buf.readBoolean()));

    static void writeSettings(RegistryFriendlyByteBuf buf, GateSettings settings) {
        buf.writeBoolean(settings.enabled());
        buf.writeBoolean(settings.recordOnRedstone());
        buf.writeBoolean(settings.replayOnRedstone());
        buf.writeBoolean(settings.repeat());
        buf.writeBoolean(settings.race());
        buf.writeVarInt(settings.width());
    }

    static GateSettings readSettings(RegistryFriendlyByteBuf buf) {
        return new GateSettings(buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                buf.readBoolean(), buf.readVarInt());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
