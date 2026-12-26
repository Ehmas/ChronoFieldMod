package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * C2S packet sent from ChronoAnchorScreen to update anchor configuration or trigger Rewind/Loop actions.
 */
public record UpdateAnchorPayload(
        BlockPos pos,
        TimeMode mode,
        FieldShape shape,
        double radius,
        double timeScale,
        ExemptionMode exemptionMode,
        int redstoneMode,
        boolean active,
        int loopDurationTicks,
        int maxRewindTicks,
        double rewindSpeed,
        boolean autoRewindOnExplosion,
        int priority,
        int loopMaxLayers,
        FieldVisibility visibility,
        TargetFilterMode filterMode,
        List<Identifier> filteredEntities,
        double pulseScaleA,
        double pulseScaleB,
        int pulseIntervalTicks,
        Vec3i offset,
        Action action
) implements CustomPacketPayload {

    public enum Action {
        APPLY_SETTINGS,
        TRIGGER_REWIND,
        CLEAR_REWIND_HISTORY,
        LOOP_RECORD,
        LOOP_PLAY,
        LOOP_STOP,
        TOGGLE_SELF_EXEMPT,
        TOGGLE_GHOST_WORKERS
    }

    public static final Type<UpdateAnchorPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "update_anchor")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, UpdateAnchorPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buf, p) -> {
                        buf.writeBlockPos(p.pos);
                        buf.writeEnum(p.mode);
                        buf.writeEnum(p.shape);
                        buf.writeDouble(p.radius);
                        buf.writeDouble(p.timeScale);
                        buf.writeEnum(p.exemptionMode);
                        buf.writeVarInt(p.redstoneMode);
                        buf.writeBoolean(p.active);
                        buf.writeVarInt(p.loopDurationTicks);
                        buf.writeVarInt(p.maxRewindTicks);
                        buf.writeDouble(p.rewindSpeed);
                        buf.writeBoolean(p.autoRewindOnExplosion);
                        buf.writeVarInt(p.priority);
                        buf.writeVarInt(p.loopMaxLayers);
                        buf.writeEnum(p.visibility);
                        buf.writeEnum(p.filterMode);
                        int count = Math.min(ChronoField.MAX_FILTERED_ENTITY_TYPES, p.filteredEntities.size());
                        buf.writeVarInt(count);
                        for (int i = 0; i < count; i++) {
                            buf.writeIdentifier(p.filteredEntities.get(i));
                        }
                        buf.writeDouble(p.pulseScaleA);
                        buf.writeDouble(p.pulseScaleB);
                        buf.writeVarInt(p.pulseIntervalTicks);
                        writeOffset(buf, p.offset);
                        buf.writeEnum(p.action);
                    },
                    buf -> {
                        BlockPos pos = buf.readBlockPos();
                        TimeMode mode = buf.readEnum(TimeMode.class);
                        FieldShape shape = buf.readEnum(FieldShape.class);
                        double radius = buf.readDouble();
                        double timeScale = buf.readDouble();
                        ExemptionMode exemptionMode = buf.readEnum(ExemptionMode.class);
                        int redstoneMode = buf.readVarInt();
                        boolean active = buf.readBoolean();
                        int loopDurationTicks = buf.readVarInt();
                        int maxRewindTicks = buf.readVarInt();
                        double rewindSpeed = buf.readDouble();
                        boolean autoRewindOnExplosion = buf.readBoolean();
                        int priority = buf.readVarInt();
                        int loopMaxLayers = buf.readVarInt();
                        FieldVisibility visibility = buf.readEnum(FieldVisibility.class);
                        TargetFilterMode filterMode = buf.readEnum(TargetFilterMode.class);
                        int filterCount = Math.clamp(buf.readVarInt(), 0, ChronoField.MAX_FILTERED_ENTITY_TYPES);
                        List<Identifier> filtered = new ArrayList<>(filterCount);
                        for (int i = 0; i < filterCount; i++) {
                            Identifier parsed = Identifier.tryParse(buf.readUtf(256));
                            if (parsed != null) {
                                filtered.add(parsed);
                            }
                        }
                        double pulseScaleA = buf.readDouble();
                        double pulseScaleB = buf.readDouble();
                        int pulseIntervalTicks = Math.clamp(buf.readVarInt(), 20, 400);
                        Vec3i offset = readOffset(buf);
                        Action action = buf.readEnum(Action.class);
                        return new UpdateAnchorPayload(
                                pos, mode, shape, radius, timeScale, exemptionMode, redstoneMode,
                                active, loopDurationTicks, maxRewindTicks, rewindSpeed, autoRewindOnExplosion,
                                priority, loopMaxLayers, visibility, filterMode, filtered,
                                Double.isFinite(pulseScaleA) ? Math.clamp(pulseScaleA, 0.0, 4.0) : 0.0,
                                Double.isFinite(pulseScaleB) ? Math.clamp(pulseScaleB, 0.0, 4.0) : 2.0,
                                pulseIntervalTicks, offset, action
                        );
                    }
            );

    static void writeOffset(FriendlyByteBuf buf, Vec3i offset) {
        buf.writeVarInt(offset.getX());
        buf.writeVarInt(offset.getY());
        buf.writeVarInt(offset.getZ());
    }

    static Vec3i readOffset(FriendlyByteBuf buf) {
        return new Vec3i(
                Math.clamp(buf.readVarInt(), -256, 256),
                Math.clamp(buf.readVarInt(), -256, 256),
                Math.clamp(buf.readVarInt(), -256, 256));
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
