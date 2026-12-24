package com.chronofield;

import com.chronofield.block.TemporalBellBlockEntity;
import com.chronofield.block.TemporalSensorBlockEntity;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChunkFieldIndex;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.ChronophageSpawner;
import com.chronofield.feature.EchoVials;
import com.chronofield.feature.TimeBuffers;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class V17FeaturesTest {

    @Test
    void timeBufferSplitsAndDrainsSmoothly() {
        assertEquals(5.0f, TimeBuffers.computeBufferedAddition(0.0f, 5.0f), 0.001f);
        assertEquals(TimeBuffers.MAX_PENDING_DAMAGE, TimeBuffers.computeBufferedAddition(55.0f, 20.0f), 0.001f);
        assertEquals(1.0f, TimeBuffers.computeDrainSlice(8.0f, 80), 0.001f);
        assertEquals(2.0f, TimeBuffers.computeDrainSlice(4.0f, 20), 0.001f);
        assertEquals(3.5f, TimeBuffers.computeDrainSlice(3.5f, 0), 0.001f);
        assertEquals(0.0f, TimeBuffers.computeDrainSlice(0.0f, 40), 0.001f);
    }

    @Test
    void temporalBellEaseOutExpansionCurvesCleanly() {
        double r0 = ChronoField.computeExpandedRadius(0.5, 16.0, 0.0, 30);
        double rMid = ChronoField.computeExpandedRadius(0.5, 16.0, 15.0, 30);
        double rEnd = ChronoField.computeExpandedRadius(0.5, 16.0, 30.0, 30);
        assertEquals(0.5, r0, 0.001);
        assertEquals(16.0, rEnd, 0.001);
        // Ease-out cubic is well past linear midpoint at u=0.5 (1 - 0.125 = 0.875 -> 14.06)
        assertTrue(rMid > 12.0 && rMid < 15.5, "Expected fast-then-slow expansion at midpoint, got " + rMid);

        ChronoField bell = ChronoField.createSphere("bell_test", 1L, new Vec3(0, 64, 0), 0.5, TimeMode.STASIS, 0.0);
        bell.startExpansion(0.5, 16.0, 30);
        assertTrue(bell.isExpanding());
        for (int i = 0; i < 30; i++) {
            assertTrue(bell.advanceExpansion());
        }
        assertFalse(bell.isExpanding());
        assertEquals(16.0, bell.getRadius(), 0.001);

        assertEquals(TimeMode.STASIS, TemporalBellBlockEntity.modeForIndex(0));
        assertEquals(TimeMode.DILATION, TemporalBellBlockEntity.modeForIndex(1));
        assertEquals(0.2, TemporalBellBlockEntity.scaleForIndex(1), 0.001);
        assertEquals(3.0, TemporalBellBlockEntity.scaleForIndex(2), 0.001);
    }

    @Test
    void echoVialConcurrencyRulesMatchUserSpec() {
        // Empty: any 1..4 slot vial allowed
        assertTrue(EchoVials.canStartPlayback(List.of(), 1));
        assertTrue(EchoVials.canStartPlayback(List.of(), 4));
        assertFalse(EchoVials.canStartPlayback(List.of(), 5));
        assertFalse(EchoVials.canStartPlayback(List.of(), 0));

        // 1-clone vials can stack up to 4 active clones simultaneously
        assertTrue(EchoVials.canStartPlayback(List.of(1), 1));
        assertTrue(EchoVials.canStartPlayback(List.of(1, 1), 1));
        assertTrue(EchoVials.canStartPlayback(List.of(1, 1, 1), 1));
        assertFalse(EchoVials.canStartPlayback(List.of(1, 1, 1, 1), 1));

        // Multi-clone vial (>1) blocks ALL other vials while active
        assertFalse(EchoVials.canStartPlayback(List.of(2, 2), 1));
        assertFalse(EchoVials.canStartPlayback(List.of(2, 2), 2));
        assertFalse(EchoVials.canStartPlayback(List.of(3, 3, 3), 1));

        // Multi-clone vial (>1) cannot start while 1-clone vials are running
        assertFalse(EchoVials.canStartPlayback(List.of(1), 2));
        assertFalse(EchoVials.canStartPlayback(List.of(1, 1), 2));
    }

    @Test
    void pulseModeAlternatesDeterministicallyAndPersists() {
        ChronoField field = ChronoField.createSphere("pulse_test", 1L, new Vec3(0, 64, 0), 8.0, TimeMode.PULSE, 0.0);
        field.setPulseScaleA(0.0);
        field.setPulseScaleB(2.0);
        field.setPulseIntervalTicks(40);

        field.updatePulsePhase(0L);
        assertFalse(field.isPulseInPhaseB());
        assertEquals(0.0, field.getActivePulseScale(), 0.001);
        assertTrue(field.hasStasisPhase());
        assertEquals(15, TemporalSensorBlockEntity.signalFor(TimeMode.PULSE, 0.0));

        assertTrue(field.updatePulsePhase(40L));
        assertTrue(field.isPulseInPhaseB());
        assertEquals(2.0, field.getActivePulseScale(), 0.001);
        assertTrue(TemporalSensorBlockEntity.signalFor(TimeMode.PULSE, 2.0) >= 5);

        assertTrue(field.updatePulsePhase(80L));
        assertFalse(field.isPulseInPhaseB());

        // Persistence round-trip
        field.setEntityOnly(true);
        assertFalse(field.affectsBlocks());
        CompoundTag saved = field.saveToTag();
        ChronoField loaded = ChronoField.loadFromTag(saved);
        assertEquals(TimeMode.PULSE, loaded.getMode());
        assertEquals(0.0, loaded.getPulseScaleA(), 0.001);
        assertEquals(2.0, loaded.getPulseScaleB(), 0.001);
        assertEquals(40, loaded.getPulseIntervalTicks());
        assertTrue(loaded.isEntityOnly());
        assertFalse(loaded.affectsBlocks());
    }

    @Test
    void pulseZeroMapsResolvedStateToStasisAndStablePulseNotDistorted() {
        ChronoField pulse = ChronoField.createSphere("pulse_res", 2L, new Vec3(0, 64, 0), 8.0, TimeMode.PULSE, 0.0);
        pulse.setPulseScaleA(0.0);
        pulse.setPulseScaleB(2.0);
        pulse.setPulseIntervalTicks(40);
        pulse.updatePulsePhase(0L);
        pulse.syncPulseEffectiveScaleImmediate();
        assertTrue(pulse.isEffectivelyStasis());
        assertEquals(TimeMode.STASIS, pulse.getResolvedState().effectiveMode());
        assertEquals(0.0, pulse.getResolvedState().effectiveScale(), 0.001);
        assertTrue(ChronophageSpawner.isTimeDistorted(pulse));

        pulse.updatePulsePhase(40L);
        pulse.syncPulseEffectiveScaleImmediate();
        assertFalse(pulse.isEffectivelyStasis());
        assertEquals(TimeMode.PULSE, pulse.getResolvedState().effectiveMode());
        assertEquals(2.0, pulse.getResolvedState().effectiveScale(), 0.001);

        ChronoField stablePulse = ChronoField.createSphere("pulse_stable", 3L, new Vec3(0, 64, 0), 8.0, TimeMode.PULSE, 1.0);
        stablePulse.setPulseScaleA(1.0);
        stablePulse.setPulseScaleB(1.0);
        assertFalse(ChronophageSpawner.isTimeDistorted(stablePulse));
    }

    @Test
    void chunkFieldIndexRespectsExactChunkBoundaries() {
        ChunkFieldIndex index = new ChunkFieldIndex();
        ChronoField exact = ChronoField.createBox("exact_chunk", 1L, new AABB(0, 0, 0, 16, 16, 16), TimeMode.STASIS, 0.0);
        index.indexField(exact);
        assertTrue(index.hasFieldsInChunk(0, 0));
        assertFalse(index.hasFieldsInChunk(1, 0), "Box ending at x=16.0 must not bleed into chunk x=1");
        assertFalse(index.hasFieldsInChunk(0, 1), "Box ending at z=16.0 must not bleed into chunk z=1");
        assertFalse(index.hasFieldsInChunk(1, 1));
    }
}
