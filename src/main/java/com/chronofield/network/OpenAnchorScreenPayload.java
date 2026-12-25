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
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * S2C packet instructing the client to open the Chrono Anchor configuration screen.
 */
public record OpenAnchorScreenPayload(
        BlockPos pos,
        String fieldId,
        TimeMode mode,
        FieldShape shape,
        double radius,
        double timeScale,
        ExemptionMode exemptionMode,
        boolean selfExempt,
        int redstoneMode,
        boolean active,
        boolean creativeMode,
        int loopDurationTicks,
        double fluxCurrent,
        double fluxMax,
        int recordedRewindTicks,
        int maxRewindTicks,
        double rewindSpeed,
        boolean autoRewindOnExplosion,
        int priority,
        int loopRecordedLayers,
        int loopMaxLayers,
        String loopState,
        FieldVisibility visibility,
        TargetFilterMode filterMode,
        List<Identifier> filteredEntities,
        String linkedFieldId,
        int linkedFollowerCount,
        boolean ghostWorkers,
        int maxRadius,
        double pulseScaleA,
        double pulseScaleB,
        int pulseIntervalTicks,
        Vec3i offset
) implements CustomPacketPayload {

    public static final Type<OpenAnchorScreenPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "open_anchor_screen")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, OpenAnchorScreenPayload> STREAM_CODEC =
            StreamCodec.of(
                    (buf, p) -> {
                        buf.writeBlockPos(p.pos);
                        buf.writeUtf(p.fieldId, 128);
                        buf.writeEnum(p.mode);
                        buf.writeEnum(p.shape);
                        buf.writeDouble(p.radius);
                        buf.writeDouble(p.timeScale);
                        buf.writeEnum(p.exemptionMode);
                        buf.writeBoolean(p.selfExempt);
                        buf.writeVarInt(p.redstoneMode);
                        buf.writeBoolean(p.active);
                        buf.writeBoolean(p.creativeMode);
                        buf.writeVarInt(p.loopDurationTicks);
                        buf.writeDouble(p.fluxCurrent);
                        buf.writeDouble(p.fluxMax);
                        buf.writeVarInt(p.recordedRewindTicks);
                        buf.writeVarInt(p.maxRewindTicks);
                        buf.writeDouble(p.rewindSpeed);
                        buf.writeBoolean(p.autoRewindOnExplosion);
                        buf.writeVarInt(p.priority);
                        buf.writeVarInt(p.loopRecordedLayers);
                        buf.writeVarInt(p.loopMaxLayers);
                        buf.writeUtf(p.loopState, 32);
                        buf.writeEnum(p.visibility);
                        buf.writeEnum(p.filterMode);
                        int count = Math.min(ChronoField.MAX_FILTERED_ENTITY_TYPES, p.filteredEntities.size());
                        buf.writeVarInt(count);
                        for (int i = 0; i < count; i++) {
                            buf.writeIdentifier(p.filteredEntities.get(i));
                        }
                        buf.writeUtf(p.linkedFieldId, 128);
                        buf.writeVarInt(p.linkedFollowerCount);
                        buf.writeBoolean(p.ghostWorkers);
                        buf.writeVarInt(p.maxRadius);
                        buf.writeDouble(p.pulseScaleA);
                        buf.writeDouble(p.pulseScaleB);
                        buf.writeVarInt(p.pulseIntervalTicks);
                        UpdateAnchorPayload.writeOffset(buf, p.offset);
                    },
                    buf -> {
                        BlockPos pos = buf.readBlockPos();
                        String fieldId = buf.readUtf(128);
                        TimeMode mode = buf.readEnum(TimeMode.class);
                        FieldShape shape = buf.readEnum(FieldShape.class);
                        double radius = buf.readDouble();
                        double timeScale = buf.readDouble();
                        ExemptionMode exemptionMode = buf.readEnum(ExemptionMode.class);
                        boolean selfExempt = buf.readBoolean();
                        int redstoneMode = buf.readVarInt();
                        boolean active = buf.readBoolean();
                        boolean creativeMode = buf.readBoolean();
                        int loopDurationTicks = buf.readVarInt();
                        double fluxCurrent = buf.readDouble();
                        double fluxMax = buf.readDouble();
                        int recordedRewindTicks = buf.readVarInt();
                        int maxRewindTicks = buf.readVarInt();
                        double rewindSpeed = buf.readDouble();
                        boolean autoRewindOnExplosion = buf.readBoolean();
                        int priority = buf.readVarInt();
                        int loopRecordedLayers = buf.readVarInt();
                        int loopMaxLayers = buf.readVarInt();
                        String loopState = buf.readUtf(32);
                        FieldVisibility visibility = buf.readEnum(FieldVisibility.class);
                        TargetFilterMode filterMode = buf.readEnum(TargetFilterMode.class);
                        int filterCount = Math.clamp(buf.readVarInt(), 0, ChronoField.MAX_FILTERED_ENTITY_TYPES);
                        List<Identifier> filtered = new ArrayList<>(filterCount);
                        for (int i = 0; i < filterCount; i++) {
                            filtered.add(buf.readIdentifier());
                        }
                        String linkedFieldId = buf.readUtf(128);
                        int linkedFollowerCount = buf.readVarInt();
                        boolean ghostWorkers = buf.readBoolean();
                        int maxRadius = Math.clamp(buf.readVarInt(), 3, 256);
                        double pulseScaleA = buf.readDouble();
                        double pulseScaleB = buf.readDouble();
                        int pulseIntervalTicks = Math.clamp(buf.readVarInt(), 20, 400);
                        return new OpenAnchorScreenPayload(
                                pos, fieldId, mode, shape, radius, timeScale, exemptionMode, selfExempt,
                                redstoneMode, active, creativeMode, loopDurationTicks, fluxCurrent, fluxMax,
                                recordedRewindTicks, maxRewindTicks, rewindSpeed, autoRewindOnExplosion,
                                priority, loopRecordedLayers, loopMaxLayers, loopState, visibility,
                                filterMode, filtered, linkedFieldId, linkedFollowerCount, ghostWorkers, maxRadius,
                                Double.isFinite(pulseScaleA) ? Math.clamp(pulseScaleA, 0.0, 4.0) : 0.0,
                                Double.isFinite(pulseScaleB) ? Math.clamp(pulseScaleB, 0.0, 4.0) : 2.0,
                                pulseIntervalTicks, UpdateAnchorPayload.readOffset(buf)
                        );
                    }
            );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
