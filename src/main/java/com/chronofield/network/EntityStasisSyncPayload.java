package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C packet syncing Phase Caliper single-entity local Stasis to nearby clients
 * so client-side physics prediction freezes in lockstep with the server.
 */
public record EntityStasisSyncPayload(int entityId, int remainingTicks) implements CustomPacketPayload {
    public static final Type<EntityStasisSyncPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "entity_stasis_sync")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, EntityStasisSyncPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buf, p) -> {
                        buf.writeVarInt(p.entityId);
                        buf.writeVarInt(p.remainingTicks);
                    },
                    buf -> new EntityStasisSyncPayload(buf.readVarInt(), buf.readVarInt())
            );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
