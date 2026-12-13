package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

public record FieldRemovePayload(ResourceKey<Level> dimension, String fieldId) implements CustomPacketPayload {
    public static final Type<FieldRemovePayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "field_remove")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, FieldRemovePayload> STREAM_CODEC =
            StreamCodec.of(
                    (buf, p) -> {
                        buf.writeResourceKey(p.dimension);
                        buf.writeUtf(p.fieldId, 128);
                    },
                    buf -> new FieldRemovePayload(buf.readResourceKey(Registries.DIMENSION), buf.readUtf(128))
            );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
