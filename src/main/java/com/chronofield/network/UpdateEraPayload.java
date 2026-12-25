package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import com.chronofield.core.EraRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** C2S: a button of the screen of the Era Shifter at {@code pos}. */
public record UpdateEraPayload(BlockPos pos, Action action, EraRegion region, boolean outline)
        implements CustomPacketPayload {

    /** APPLY stores region and outline, SAVE does so and then saves the era, SHIFT only starts a sweep. */
    public enum Action {
        APPLY, SAVE, SHIFT
    }

    public static final Type<UpdateEraPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "update_era"));

    public static final StreamCodec<RegistryFriendlyByteBuf, UpdateEraPayload> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeBlockPos(p.pos);
                buf.writeEnum(p.action);
                writeRegion(buf, p.region);
                buf.writeBoolean(p.outline);
            },
            buf -> new UpdateEraPayload(buf.readBlockPos(), buf.readEnum(Action.class), readRegion(buf), buf.readBoolean()));

    static void writeRegion(RegistryFriendlyByteBuf buf, EraRegion region) {
        buf.writeVarInt(region.radius());
        buf.writeVarInt(region.height());
        buf.writeVarInt(region.offset());
    }

    static EraRegion readRegion(RegistryFriendlyByteBuf buf) {
        return new EraRegion(buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
