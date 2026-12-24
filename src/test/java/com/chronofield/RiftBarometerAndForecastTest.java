package com.chronofield;

import com.chronofield.core.ChronoField;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.TemporalRiftSpawner;
import com.chronofield.feature.TimeDebts;
import com.chronofield.network.FieldSyncPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RiftBarometerAndForecastTest {

    @Test
    void eligibilityAndRiftChanceMatchSpawnerRules() {
        ChronoField field = ChronoField.createSphere("anchor_0_64_0", 1L, new Vec3(0.5, 64.5, 0.5), 10.0, TimeMode.DILATION, 1.0);
        assertFalse(TemporalRiftSpawner.isFieldEligibleForRift(field), "1.0x Dilation must not be eligible");
        assertEquals(0.0, TemporalRiftSpawner.riftChance(field), 1e-9);

        // Stasis, slow-mo, accel, and loop are all distorted modes
        field.setMode(TimeMode.STASIS);
        assertTrue(TemporalRiftSpawner.isFieldEligibleForRift(field));
        assertEquals(0.04, TemporalRiftSpawner.riftChance(field), 1e-9);

        field.setMode(TimeMode.DILATION);
        field.setConfiguredTimeScale(0.25);
        field.advanceTickAccumulator();
        assertTrue(TemporalRiftSpawner.isFieldEligibleForRift(field));

        field.setConfiguredTimeScale(2.5);
        field.advanceTickAccumulator();
        assertTrue(TemporalRiftSpawner.isFieldEligibleForRift(field));

        field.setMode(TimeMode.LOOP);
        assertTrue(TemporalRiftSpawner.isFieldEligibleForRift(field));

        // Disqualifiers
        field.setCreativeMode(true);
        assertFalse(TemporalRiftSpawner.isFieldEligibleForRift(field));
        assertEquals(0.0, TemporalRiftSpawner.riftChance(field), 1e-9);
        field.setCreativeMode(false);

        field.setStructurePowered(true);
        assertFalse(TemporalRiftSpawner.isFieldEligibleForRift(field));
        field.setStructurePowered(false);

        field.setTemporaryTicksRemaining(100);
        assertFalse(TemporalRiftSpawner.isFieldEligibleForRift(field));
        field.setTemporaryTicksRemaining(-1);

        field.setSuppressedByRiftId("rift_9");
        assertFalse(TemporalRiftSpawner.isFieldEligibleForRift(field));
        field.setSuppressedByRiftId(null);

        field.setActive(false);
        assertFalse(TemporalRiftSpawner.isFieldEligibleForRift(field));
        field.setActive(true);

        field.setMode(TimeMode.ANOMALY);
        assertFalse(TemporalRiftSpawner.isFieldEligibleForRift(field));
        field.setMode(TimeMode.STASIS);

        // Rewind stack progression (0..5)
        double[] expected = {0.04, 0.12, 0.20, 0.28, 0.36, 0.44};
        for (int i = 0; i <= 5; i++) {
            assertEquals(expected[i], TemporalRiftSpawner.computeRiftChance(true, i), 1e-9,
                    "Unexpected rift chance for rewind stack " + i);
        }
        assertEquals(0.0, TemporalRiftSpawner.computeRiftChance(false, 5), 1e-9);
    }

    @Test
    void rewindStartIncreasesAndResetClearsStacks() {
        ChronoField field = ChronoField.createSphere("anchor_1_64_1", 2L, new Vec3(1.5, 64.5, 1.5), 8.0, TimeMode.STASIS, 0.0);
        assertEquals(0, field.getRewindsSinceChronophage());
        field.startRewind(20, -1.0);
        assertEquals(1, field.getRewindsSinceChronophage());
        assertTrue(field.getTemporalStress() > 0.0);

        field.resetRewindsSinceChronophage();
        assertEquals(0, field.getRewindsSinceChronophage());
        assertEquals(0.0, field.getTemporalStress(), 1e-9);
    }

    @Test
    void ticksUntilNextCheckAndExpectedWaitFollowGeometricDistribution() {
        assertEquals(1200, TemporalRiftSpawner.ticksUntilNextCheck(0L, 1200));
        assertEquals(1199, TemporalRiftSpawner.ticksUntilNextCheck(1L, 1200));
        assertEquals(1, TemporalRiftSpawner.ticksUntilNextCheck(1199L, 1200));
        assertEquals(1200, TemporalRiftSpawner.ticksUntilNextCheck(1200L, 1200));
        assertEquals(1199, TemporalRiftSpawner.ticksUntilNextCheck(1201L, 1200));

        assertEquals(-1L, TemporalRiftSpawner.estimateExpectedTicks(0.0, 1200, 600));
        assertEquals(600L, TemporalRiftSpawner.estimateExpectedTicks(1.0, 1200, 600));
        assertEquals(1800L, TemporalRiftSpawner.estimateExpectedTicks(0.5, 1200, 600));
        assertEquals(29400L, TemporalRiftSpawner.estimateExpectedTicks(0.04, 1200, 600));
    }

    @Test
    void fieldSyncPayloadRoundTripsRiftForecastFields() {
        FieldSyncPayload original = new FieldSyncPayload(
                Level.OVERWORLD,
                "anchor_10_64_10",
                FieldShape.SPHERE,
                10.5, 64.5, 10.5,
                12.0,
                -1.5, 52.5, -1.5,
                22.5, 76.5, 22.5,
                TimeMode.STASIS,
                0.0, 0.0, 0.0,
                true, false, false, false,
                0.25f, 1500.0, 20000.0,
                40, 600, -1.0, false, 0,
                3, "IDLE", 0.0f, 0, 4,
                ExemptionMode.LISTED_ONLY, false, false,
                FieldVisibility.FULL, TargetFilterMode.ALL,
                List.of(Identifier.withDefaultNamespace("zombie")),
                "anchor_0_64_0", 2,
                123456789L, 42, 8.0,
                true, false, false,
                TemporalRiftSpawner.REASON_ELIGIBLE,
                0.20f, 2, 1200, 745,
                false, 0.0, 2.0, 60, false, 60, 0, 0, 0.5f, 16.0f
        );

        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            FieldSyncPayload.STREAM_CODEC.encode(buf, original);
            FieldSyncPayload decoded = FieldSyncPayload.STREAM_CODEC.decode(buf);

            assertEquals(original, decoded);
            assertEquals(0, buf.readableBytes(), "All bytes must be consumed by decoder");
        } finally {
            buf.release();
        }
    }

    @Test
    void fieldSyncPayloadClampsInvalidRiftForecastValuesOnRead() {
        FieldSyncPayload malformed = new FieldSyncPayload(
                Level.OVERWORLD,
                "anchor_bad",
                FieldShape.BOX,
                0.0, 64.0, 0.0,
                4.0,
                -4.0, 60.0, -4.0,
                4.0, 68.0, 4.0,
                TimeMode.DILATION,
                1.0, 1.0, 0.0,
                false, false, false, false,
                0.0f, 0.0, 0.0,
                0, 100, -1.0, false, 0,
                0, "IDLE", 0.0f, 0, 1,
                ExemptionMode.NONE, false, false,
                FieldVisibility.OUTLINE, TargetFilterMode.ALL,
                List.of(),
                "", 0,
                0L, 0, 4.0,
                true, true, false,
                (byte) 99, 9.5f, 99, 500, 999,
                true, 0.0, 3.0, 40, true, 12, 5, 30, 0.5f, 16.0f
        );

        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), null);
        try {
            FieldSyncPayload.STREAM_CODEC.encode(buf, malformed);
            FieldSyncPayload decoded = FieldSyncPayload.STREAM_CODEC.decode(buf);

            assertEquals(TemporalRiftSpawner.REASON_INACTIVE, decoded.riftBlockedReason());
            assertEquals(1.0f, decoded.riftChancePerCheck(), 1e-6f);
            assertEquals(5, decoded.riftRewindStacks());
            assertEquals(500, decoded.riftCheckIntervalTicks());
            assertEquals(500, decoded.riftTicksUntilCheck());
            assertTrue(decoded.isAnchorField());
            assertTrue(decoded.suppressedByRift());
        } finally {
            buf.release();
        }
    }

    @Test
    void fieldSyncPayloadFromPrecomputedForecastPreservesFields() {
        ChronoField field = ChronoField.createSphere("anchor_5_64_5", 7L, new Vec3(5.5, 64.5, 5.5), 9.0, TimeMode.STASIS, 0.0);
        field.setAnchorPos(new net.minecraft.core.BlockPos(5, 64, 5));
        TemporalRiftSpawner.RiftForecast forecast = new TemporalRiftSpawner.RiftForecast(
                TemporalRiftSpawner.REASON_ELIGIBLE, 0.28f, 3, 1200, 420);

        FieldSyncPayload payload = FieldSyncPayload.fromField(Level.OVERWORLD, field, true, 2, forecast);
        assertTrue(payload.isAnchorField());
        assertTrue(payload.localPlayerExempt());
        assertEquals(2, payload.linkedFollowerCount());
        assertEquals(TemporalRiftSpawner.REASON_ELIGIBLE, payload.riftBlockedReason());
        assertEquals(0.28f, payload.riftChancePerCheck(), 1e-6f);
        assertEquals(3, payload.riftRewindStacks());
        assertEquals(1200, payload.riftCheckIntervalTicks());
        assertEquals(420, payload.riftTicksUntilCheck());

        // Safe no-op forget call on empty/unknown UUID
        TimeDebts.forget(java.util.UUID.randomUUID());
        assertEquals(0, TimeDebts.hitsOn(java.util.UUID.randomUUID()));
    }
}
