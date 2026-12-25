package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import com.chronofield.core.EraRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** S2C: open the Era Shifter screen. */
public record OpenEraScreenPayload(BlockPos pos, EraRegion region, boolean outline, boolean hasEra, boolean sweeping,
                                   int maxRadius, int maxHeight) implements CustomPacketPayload {

    public static final Type<OpenEraScreenPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "open_era_screen"));

    public static final StreamCodec<RegistryFriendlyByteBuf, OpenEraScreenPayload> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeBlockPos(p.pos);
                UpdateEraPayload.writeRegion(buf, p.region);
                buf.writeBoolean(p.outline);
                buf.writeBoolean(p.hasEra);
                buf.writeBoolean(p.sweeping);
                buf.writeVarInt(p.maxRadius);
                buf.writeVarInt(p.maxHeight);
            },
            buf -> new OpenEraScreenPayload(buf.readBlockPos(), UpdateEraPayload.readRegion(buf), buf.readBoolean(),
                    buf.readBoolean(), buf.readBoolean(), buf.readVarInt(), buf.readVarInt()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
