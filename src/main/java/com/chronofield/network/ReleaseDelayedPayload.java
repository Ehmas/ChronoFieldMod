package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** The release key was pressed: let the arrows of a Delay bow go. */
public record ReleaseDelayedPayload() implements CustomPacketPayload {
    public static final ReleaseDelayedPayload INSTANCE = new ReleaseDelayedPayload();
    public static final Type<ReleaseDelayedPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "release_delayed"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ReleaseDelayedPayload> STREAM_CODEC = StreamCodec.unit(INSTANCE);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
