package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Sent when a player wearing Echo Step boots presses jump again while airborne. */
public record EchoStepPayload() implements CustomPacketPayload {
    public static final EchoStepPayload INSTANCE = new EchoStepPayload();
    public static final Type<EchoStepPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "echo_step"));
    public static final StreamCodec<RegistryFriendlyByteBuf, EchoStepPayload> STREAM_CODEC = StreamCodec.unit(INSTANCE);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
