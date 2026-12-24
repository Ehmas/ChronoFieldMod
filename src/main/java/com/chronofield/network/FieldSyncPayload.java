package com.chronofield.network;

import com.chronofield.ChronoFieldMod;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.TemporalRiftSpawner;
import com.chronofield.loop.LoopRecorder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;

/**
 * S2C packet syncing a ChronoField's visual bounds, temporal mode, fractional tick accumulator,
 * and Phase Caliper HUD telemetry to nearby clients.
 */
public record FieldSyncPayload(
        ResourceKey<Level> dimension,
        String fieldId,
        FieldShape shape,
        double cx, double cy, double cz,
        double radius,
        double minX, double minY, double minZ,
        double maxX, double maxY, double maxZ,
        TimeMode mode,
        double configuredScale,
        double effectiveScale,
        double tickAccumulator,
        boolean active,
        boolean pausedUnloaded,
        boolean starvedOfFlux,
        boolean overloaded,
        float lastTickMs,
        double fluxCurrent,
        double fluxMax,
        int rewindRecordedTicks,
        int rewindMaxTicks,
        double rewindSpeed,
        boolean autoRewindOnExplosion,
        int rewindRemainingTicks,
        int priority,
        String loopState,
        float loopProgress,
        int loopRecordedLayers,
        int loopMaxLayers,
        ExemptionMode exemptionMode,
        boolean localPlayerExempt,
        boolean creativeMode,
        FieldVisibility visibility,
        TargetFilterMode filterMode,
        List<Identifier> filteredEntities,
        String linkedFieldId,
        int linkedFollowerCount,
        long anomalySeed,
        int anomalyTick,
        double anomalyBaseRadius,
        boolean isAnchorField,
        boolean suppressedByRift,
        boolean structurePowered,
        byte riftBlockedReason,
        float riftChancePerCheck,
        int riftRewindStacks,
        int riftCheckIntervalTicks,
        int riftTicksUntilCheck,
        boolean entityOnly,
        double pulseScaleA,
        double pulseScaleB,
        int pulseIntervalTicks,
        boolean pulseInPhaseB,
        int pulseTicksUntilSwitch,
        int expandElapsedTicks,
        int expandDurationTicks,
        float expandStartRadius,
        float expandTargetRadius
) implements CustomPacketPayload {

    public static final Type<FieldSyncPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "field_sync")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, FieldSyncPayload> STREAM_CODEC =
            StreamCodec.of(FieldSyncPayload::write, FieldSyncPayload::read);

    public static FieldSyncPayload fromField(ServerLevel level, ChronoField field, boolean localPlayerExempt,
                                             int linkedFollowerCount, int activeRifts) {
        TemporalRiftSpawner.RiftForecast forecast = field.getAnchorPos() != null
                ? TemporalRiftSpawner.evaluateForecast(level, field, activeRifts)
                : TemporalRiftSpawner.RiftForecast.NONE;
        return fromField(level.dimension(), field, localPlayerExempt, linkedFollowerCount, forecast);
    }

    public static FieldSyncPayload fromField(ResourceKey<Level> dimension, ChronoField field,
                                             boolean localPlayerExempt, int linkedFollowerCount,
                                             TemporalRiftSpawner.RiftForecast forecast) {
        AABB b = field.getBoundingBox();
        LoopRecorder loop = field.getLoopRecorder();
        return new FieldSyncPayload(
                dimension,
                field.getId(),
                field.getShape(),
                field.getCenter().x, field.getCenter().y, field.getCenter().z,
                field.getRadius(),
                b.minX, b.minY, b.minZ,
                b.maxX, b.maxY, b.maxZ,
                field.getMode(),
                field.getConfiguredTimeScale(),
                field.getEffectiveTimeScale(),
                field.getTickAccumulator(),
                field.isActive() && !field.isSuppressedByRift(),
                field.isPausedUnloadedChunk(),
                field.isStarvedOfFlux(),
                field.isOverloaded(),
                field.getLastTickMs(),
                field.getLastReportedFlux(),
                field.getLastReportedMaxFlux(),
                field.getCausalityRecorder().recordedTickCount(),
                field.getMaxRewindTicks(),
                field.getRewindSpeed(),
                field.isAutoRewindOnExplosion(),
                field.getRewindRemainingTicks(),
                field.getPriority(),
                loop.getState().name(),
                loop.getProgress(),
                loop.getRecordedLayerCount(),
                loop.getMaxLayers(),
                field.getExemptionMode(),
                localPlayerExempt,
                field.isCreativeMode(),
                field.getVisibility(),
                field.getFilterMode(),
                List.copyOf(field.getFilteredEntityTypes()),
                field.getLinkedRedstoneFieldId() != null ? field.getLinkedRedstoneFieldId() : "",
                linkedFollowerCount,
                field.getAnomalySeed(),
                field.getAnomalyTick(),
                field.getAnomalyBaseRadius(),
                field.getAnchorPos() != null,
                field.isSuppressedByRift(),
                field.isStructurePowered(),
                forecast.reason(),
                forecast.chancePerCheck(),
                forecast.rewindStacks(),
                forecast.checkIntervalTicks(),
                forecast.ticksUntilCheck(),
                field.isEntityOnly(),
                field.getPulseScaleA(),
                field.getPulseScaleB(),
                field.getPulseIntervalTicks(),
                field.isPulseInPhaseB(),
                field.getPulseTicksUntilSwitch(),
                field.getExpandElapsedTicks(),
                field.getExpandDurationTicks(),
                (float) field.getExpandStartRadius(),
                (float) field.getExpandTargetRadius()
        );
    }

    private static void write(RegistryFriendlyByteBuf buf, FieldSyncPayload p) {
        buf.writeResourceKey(p.dimension);
        buf.writeUtf(p.fieldId, 128);
        buf.writeEnum(p.shape);
        buf.writeDouble(p.cx);
        buf.writeDouble(p.cy);
        buf.writeDouble(p.cz);
        buf.writeDouble(p.radius);
        buf.writeDouble(p.minX);
        buf.writeDouble(p.minY);
        buf.writeDouble(p.minZ);
        buf.writeDouble(p.maxX);
        buf.writeDouble(p.maxY);
        buf.writeDouble(p.maxZ);
        buf.writeEnum(p.mode);
        buf.writeDouble(p.configuredScale);
        buf.writeDouble(p.effectiveScale);
        buf.writeDouble(p.tickAccumulator);
        buf.writeBoolean(p.active);
        buf.writeBoolean(p.pausedUnloaded);
        buf.writeBoolean(p.starvedOfFlux);
        buf.writeBoolean(p.overloaded);
        buf.writeFloat(p.lastTickMs);
        buf.writeDouble(p.fluxCurrent);
        buf.writeDouble(p.fluxMax);
        buf.writeVarInt(p.rewindRecordedTicks);
        buf.writeVarInt(p.rewindMaxTicks);
        buf.writeDouble(p.rewindSpeed);
        buf.writeBoolean(p.autoRewindOnExplosion);
        buf.writeVarInt(p.rewindRemainingTicks);
        buf.writeVarInt(p.priority);
        buf.writeUtf(p.loopState, 32);
        buf.writeFloat(p.loopProgress);
        buf.writeVarInt(p.loopRecordedLayers);
        buf.writeVarInt(p.loopMaxLayers);
        buf.writeEnum(p.exemptionMode);
        buf.writeBoolean(p.localPlayerExempt);
        buf.writeBoolean(p.creativeMode);
        buf.writeEnum(p.visibility);
        buf.writeEnum(p.filterMode);
        int count = Math.min(ChronoField.MAX_FILTERED_ENTITY_TYPES, p.filteredEntities.size());
        buf.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            buf.writeIdentifier(p.filteredEntities.get(i));
        }
        buf.writeUtf(p.linkedFieldId, 128);
        buf.writeVarInt(p.linkedFollowerCount);
        buf.writeLong(p.anomalySeed);
        buf.writeVarInt(p.anomalyTick);
        buf.writeDouble(p.anomalyBaseRadius);
        buf.writeBoolean(p.isAnchorField);
        buf.writeBoolean(p.suppressedByRift);
        buf.writeBoolean(p.structurePowered);
        buf.writeByte(p.riftBlockedReason);
        buf.writeFloat(p.riftChancePerCheck);
        buf.writeVarInt(p.riftRewindStacks);
        buf.writeVarInt(p.riftCheckIntervalTicks);
        buf.writeVarInt(p.riftTicksUntilCheck);
        buf.writeBoolean(p.entityOnly);
        buf.writeDouble(p.pulseScaleA);
        buf.writeDouble(p.pulseScaleB);
        buf.writeVarInt(p.pulseIntervalTicks);
        buf.writeBoolean(p.pulseInPhaseB);
        buf.writeVarInt(p.pulseTicksUntilSwitch);
        buf.writeVarInt(p.expandElapsedTicks);
        buf.writeVarInt(p.expandDurationTicks);
        buf.writeFloat(p.expandStartRadius);
        buf.writeFloat(p.expandTargetRadius);
    }

    private static FieldSyncPayload read(RegistryFriendlyByteBuf buf) {
        ResourceKey<Level> dim = buf.readResourceKey(Registries.DIMENSION);
        String id = buf.readUtf(128);
        FieldShape shape = buf.readEnum(FieldShape.class);
        double cx = buf.readDouble(), cy = buf.readDouble(), cz = buf.readDouble();
        double radius = buf.readDouble();
        double minX = buf.readDouble(), minY = buf.readDouble(), minZ = buf.readDouble();
        double maxX = buf.readDouble(), maxY = buf.readDouble(), maxZ = buf.readDouble();
        TimeMode mode = buf.readEnum(TimeMode.class);
        double cfgScale = buf.readDouble();
        double effScale = buf.readDouble();
        double acc = buf.readDouble();
        boolean active = buf.readBoolean();
        boolean paused = buf.readBoolean();
        boolean starved = buf.readBoolean();
        boolean overloaded = buf.readBoolean();
        float tickMs = buf.readFloat();
        double fluxCur = buf.readDouble();
        double fluxMax = buf.readDouble();
        int recTicks = buf.readVarInt();
        int maxRewTicks = buf.readVarInt();
        double rewSpeed = buf.readDouble();
        boolean autoRew = buf.readBoolean();
        int rewRem = buf.readVarInt();
        int prio = buf.readVarInt();
        String loopState = buf.readUtf(32);
        float loopProg = buf.readFloat();
        int loopRecLayers = buf.readVarInt();
        int loopMaxLayers = buf.readVarInt();
        ExemptionMode exempt = buf.readEnum(ExemptionMode.class);
        boolean localExempt = buf.readBoolean();
        boolean creative = buf.readBoolean();
        FieldVisibility vis = buf.readEnum(FieldVisibility.class);
        TargetFilterMode filterMode = buf.readEnum(TargetFilterMode.class);
        int filterCount = Math.clamp(buf.readVarInt(), 0, ChronoField.MAX_FILTERED_ENTITY_TYPES);
        List<Identifier> filtered = new ArrayList<>(filterCount);
        for (int i = 0; i < filterCount; i++) {
            filtered.add(buf.readIdentifier());
        }
        String linked = buf.readUtf(128);
        int linkedFollowers = buf.readVarInt();
        long anomalySeed = buf.readLong();
        int anomalyTick = buf.readVarInt();
        double anomalyBaseRadius = buf.readDouble();
        boolean isAnchorField = buf.readBoolean();
        boolean suppressedByRift = buf.readBoolean();
        boolean structurePowered = buf.readBoolean();
        byte riftBlockedReason = buf.readByte();
        if (riftBlockedReason < TemporalRiftSpawner.REASON_ELIGIBLE || riftBlockedReason > TemporalRiftSpawner.REASON_NO_SURVIVAL_PLAYER) {
            riftBlockedReason = TemporalRiftSpawner.REASON_INACTIVE;
        }
        float rawChance = buf.readFloat();
        float riftChancePerCheck = Float.isFinite(rawChance) ? Math.clamp(rawChance, 0.0f, 1.0f) : 0.0f;
        int riftRewindStacks = Math.clamp(buf.readVarInt(), 0, 5);
        int riftCheckIntervalTicks = Math.clamp(buf.readVarInt(), 1, 72000);
        int riftTicksUntilCheck = Math.clamp(buf.readVarInt(), 0, riftCheckIntervalTicks);
        boolean entityOnly = buf.readBoolean();
        double rawPulseA = buf.readDouble();
        double rawPulseB = buf.readDouble();
        double pulseScaleA = Double.isFinite(rawPulseA) ? Math.clamp(rawPulseA, 0.0, 4.0) : 0.0;
        double pulseScaleB = Double.isFinite(rawPulseB) ? Math.clamp(rawPulseB, 0.0, 4.0) : 2.0;
        int pulseIntervalTicks = Math.clamp(buf.readVarInt(), 20, 400);
        boolean pulseInPhaseB = buf.readBoolean();
        int pulseTicksUntilSwitch = Math.clamp(buf.readVarInt(), 0, pulseIntervalTicks);
        int expandElapsedTicks = Math.clamp(buf.readVarInt(), 0, 200);
        int expandDurationTicks = Math.clamp(buf.readVarInt(), 0, 200);
        float rawStartR = buf.readFloat();
        float rawTargetR = buf.readFloat();
        float expandStartRadius = Float.isFinite(rawStartR) ? Math.clamp(rawStartR, 0.5f, 64.0f) : 0.5f;
        float expandTargetRadius = Float.isFinite(rawTargetR) ? Math.clamp(rawTargetR, 0.5f, 64.0f) : 16.0f;
        return new FieldSyncPayload(
                dim, id, shape, cx, cy, cz, radius,
                minX, minY, minZ, maxX, maxY, maxZ,
                mode, cfgScale, effScale, acc,
                active, paused, starved, overloaded,
                tickMs, fluxCur, fluxMax, recTicks, maxRewTicks, rewSpeed, autoRew, rewRem, prio,
                loopState, loopProg, loopRecLayers, loopMaxLayers, exempt, localExempt, creative, vis,
                filterMode, filtered, linked, linkedFollowers, anomalySeed, anomalyTick, anomalyBaseRadius,
                isAnchorField, suppressedByRift, structurePowered, riftBlockedReason, riftChancePerCheck,
                riftRewindStacks, riftCheckIntervalTicks, riftTicksUntilCheck,
                entityOnly, pulseScaleA, pulseScaleB, pulseIntervalTicks, pulseInPhaseB, pulseTicksUntilSwitch,
                expandElapsedTicks, expandDurationTicks, expandStartRadius, expandTargetRadius
        );
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
