package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * Batched S2C packet syncing compact LivingEntity animation state during Rewind playback
 * so clients render attack swings, Iron Golem arms, bow/shield drawing, hurt flashes,
 * body rotation, and walk cycles accurately.
 */
public record RewindEntityAnimPayload(List<Entry> entries) implements CustomPacketPayload {
    public static final int MAX_ENTRIES = 256;

    public record Entry(
            int entityId,
            float yBodyRot,
            float walkPos,
            float walkSpeed,
            byte hurtTime,
            byte animFlags,
            byte swingProgress,
            byte ironGolemAttackTick,
            short useItemRemaining
    ) {}

    public static final Type<RewindEntityAnimPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "rewind_entity_anim")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, RewindEntityAnimPayload> STREAM_CODEC =
            StreamCodec.of(RewindEntityAnimPayload::write, RewindEntityAnimPayload::read);

    private static void write(RegistryFriendlyByteBuf buf, RewindEntityAnimPayload payload) {
        List<Entry> list = payload.entries;
        int count = Math.min(MAX_ENTRIES, list.size());
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            Entry e = list.get(i);
            buf.writeVarInt(e.entityId);
            buf.writeFloat(e.yBodyRot);
            buf.writeFloat(e.walkPos);
            buf.writeFloat(e.walkSpeed);
            buf.writeByte(e.hurtTime);
            buf.writeByte(e.animFlags);
            buf.writeByte(e.swingProgress);
            buf.writeByte(e.ironGolemAttackTick);
            buf.writeShort(e.useItemRemaining);
        }
    }

    private static RewindEntityAnimPayload read(RegistryFriendlyByteBuf buf) {
        int count = Math.clamp(buf.readVarInt(), 0, MAX_ENTRIES);
        List<Entry> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int entityId = buf.readVarInt();
            float rawBodyRot = buf.readFloat();
            float rawWalkPos = buf.readFloat();
            float rawWalkSpeed = buf.readFloat();
            float yBodyRot = Float.isFinite(rawBodyRot) ? rawBodyRot : 0.0f;
            float walkPos = Float.isFinite(rawWalkPos) ? rawWalkPos : 0.0f;
            float walkSpeed = Float.isFinite(rawWalkSpeed) ? Math.clamp(rawWalkSpeed, 0.0f, 4.0f) : 0.0f;
            byte hurtTime = (byte) Math.clamp(buf.readByte(), 0, 127);
            byte animFlags = buf.readByte();
            byte swingProgress = (byte) Math.clamp(buf.readByte(), 0, 100);
            byte ironGolemAttackTick = (byte) Math.clamp(buf.readByte(), 0, 20);
            short useItemRemaining = (short) Math.clamp(buf.readShort(), 0, Short.MAX_VALUE);
            list.add(new Entry(entityId, yBodyRot, walkPos, walkSpeed, hurtTime, animFlags,
                    swingProgress, ironGolemAttackTick, useItemRemaining));
        }
        return new RewindEntityAnimPayload(list);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
