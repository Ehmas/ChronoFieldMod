package com.chronofield;

import com.chronofield.command.ChronoFieldCommand;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChunkFieldIndex;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ChronoFieldCoreTest {

    @Test
    void fractionalTickAccumulatorMatchesConfiguredRate() {
        // 0.25x -> exactly 1 tick every 4 server ticks (25 ticks in 100 server ticks)
        ChronoField slow = ChronoField.createSphere("slow", 1, new Vec3(0, 64, 0), 5.0, TimeMode.DILATION, 0.25);
        slow.setCreativeMode(true);
        int slowTicks = 0;
        for (int i = 0; i < 100; i++) {
            slow.advanceTickAccumulator();
            slowTicks += slow.getTicksToRunThisServerTick();
        }
        assertEquals(25, slowTicks, "0.25x field must tick 25 times per 100 server ticks");

        // 0.05x -> 5 ticks in 100 server ticks
        ChronoField ultraSlow = ChronoField.createSphere("ultra", 2, new Vec3(0, 64, 0), 5.0, TimeMode.DILATION, 0.05);
        ultraSlow.setCreativeMode(true);
        int ultraTicks = 0;
        for (int i = 0; i < 100; i++) {
            ultraSlow.advanceTickAccumulator();
            ultraTicks += ultraSlow.getTicksToRunThisServerTick();
        }
        assertEquals(5, ultraTicks, "0.05x field must tick 5 times per 100 server ticks");

        // 2.0x -> 200 ticks in 100 server ticks
        ChronoField fast = ChronoField.createSphere("fast", 3, new Vec3(0, 64, 0), 5.0, TimeMode.DILATION, 2.0);
        fast.setCreativeMode(true);
        int fastTicks = 0;
        for (int i = 0; i < 100; i++) {
            fast.advanceTickAccumulator();
            fastTicks += fast.getTicksToRunThisServerTick();
        }
        assertEquals(200, fastTicks, "2.0x field must tick 200 times per 100 server ticks");

        // Stasis (0.0x) -> 0 ticks
        ChronoField stasis = ChronoField.createSphere("stasis", 4, new Vec3(0, 64, 0), 5.0, TimeMode.STASIS, 0.0);
        stasis.setCreativeMode(true);
        for (int i = 0; i < 40; i++) {
            stasis.advanceTickAccumulator();
            assertEquals(0, stasis.getTicksToRunThisServerTick());
        }
    }

    @Test
    void chunkFieldIndexProvidesFastPartitioningAndCleanRemoval() {
        ChunkFieldIndex index = new ChunkFieldIndex();
        ChronoField sphere = ChronoField.createSphere("s1", 1, new Vec3(8, 64, 8), 5.0, TimeMode.DILATION, 0.5);
        ChronoField box = ChronoField.createBox("b1", 2, new AABB(100, 60, 100, 112, 72, 112), TimeMode.STASIS, 0.0);

        index.indexField(sphere);
        index.indexField(box);

        // O(1) empty chunk lookup returns null
        assertNull(index.getFieldsInChunk(50, 50));
        assertFalse(index.hasFieldsInChunk(50, 50));

        // Sphere contains center, excludes outside radius
        List<ChronoField> hits = index.queryPoint(8.0, 64.0, 8.0);
        assertEquals(1, hits.size());
        assertEquals("s1", hits.getFirst().getId());
        assertTrue(index.queryPoint(15.0, 64.0, 8.0).isEmpty());

        // Box hit
        List<ChronoField> boxHits = index.queryPoint(105.0, 65.0, 105.0);
        assertEquals(1, boxHits.size());
        assertEquals("b1", boxHits.getFirst().getId());

        // Removal clears index cleanly
        index.removeField(sphere);
        assertFalse(index.hasFieldsInChunk(0, 0));
        assertTrue(index.queryPoint(8.0, 64.0, 8.0).isEmpty());
    }

    @Test
    void analogRedstoneMapsSpeedAcrossFullRange() {
        ChronoField field = ChronoField.createSphere("analog", 1, new Vec3(0, 64, 0), 4.0, TimeMode.DILATION, 1.0);
        field.setCreativeMode(true);

        field.setRedstoneOverridePower(0);
        field.advanceTickAccumulator();
        assertEquals(0.05, field.getEffectiveTimeScale(), 0.01);

        field.setRedstoneOverridePower(7);
        field.advanceTickAccumulator();
        assertEquals(1.0, field.getEffectiveTimeScale(), 0.01);

        field.setRedstoneOverridePower(15);
        field.advanceTickAccumulator();
        assertEquals(4.0, field.getEffectiveTimeScale(), 0.01);
    }

    @Test
    void tpsBudgetOverloadThrottlesAcceleration() {
        ChronoField field = ChronoField.createSphere("fast_budget", 1, new Vec3(0, 64, 0), 4.0, TimeMode.DILATION, 4.0);
        field.setCreativeMode(true);

        // Simulate spending 12 ms (> default 4.0 ms budget)
        field.addNanosSpent(12_000_000L);
        field.advanceTickAccumulator();

        assertTrue(field.isOverloaded());
        assertEquals(2.0, field.getEffectiveTimeScale(), 0.01, "Overloaded 4x field should throttle to 2x");
    }

    @Test
    void rewindStepConsumptionMatchesNegativeSpeed() {
        ChronoField field = ChronoField.createSphere("rw", 1, new Vec3(0, 64, 0), 5.0, TimeMode.DILATION, 1.0);
        field.setCreativeMode(true);
        field.startRewind(10, -2.0);
        field.advanceTickAccumulator();

        int totalSteps = 0;
        for (int i = 0; i < 10; i++) {
            totalSteps += field.consumeRewindSteps();
        }
        assertEquals(20, totalSteps, "10 ticks at -2.0x rewind should step 20 recorded snapshots");
        assertEquals(0, field.getRewindRemainingTicks());
    }

    @Test
    void rewindPreservesPreviousDilationScaleAndNeverPersistsTransientRewindMode() {
        ChronoField field = ChronoField.createSphere("rw_restore", 1, new Vec3(0, 64, 0), 5.0, TimeMode.DILATION, 0.25);
        field.setCreativeMode(true);
        field.advanceTickAccumulator();

        field.startRewind(20, -1.5);
        assertEquals(TimeMode.REWIND, field.getMode());
        assertEquals(-1.5, field.getEffectiveTimeScale(), 1e-6, "startRewind must immediately update effectiveTimeScale");
        assertEquals(0, field.getTicksToRunThisServerTick(), "startRewind must immediately suppress forward ticks");

        // World save mid-rewind must persist the post-rewind Dilation mode/scale, not transient REWIND
        ChronoField reloaded = ChronoField.loadFromTag(field.saveToTag());
        assertEquals(TimeMode.DILATION, reloaded.getMode());
        assertEquals(0.25, reloaded.getConfiguredTimeScale(), 1e-6);

        // Finishing rewind restores prior 0.25x Dilation scale
        field.finishRewind();
        assertEquals(TimeMode.DILATION, field.getMode());
        assertEquals(0.25, field.getConfiguredTimeScale(), 1e-6);

        // Stasis -> Rewind -> finishRewind releases cleanly to normal 1.0x Dilation
        field.setMode(TimeMode.STASIS);
        field.startRewind(10, -1.0);
        field.finishRewind();
        assertEquals(TimeMode.DILATION, field.getMode());
        assertEquals(1.0, field.getConfiguredTimeScale(), 1e-6);
    }

    @Test
    void nbtSerializationRoundTripPreservesAllSettings() {
        ChronoField original = ChronoField.createBox("persist_test", 42L, new AABB(-10, 60, -5, 10, 80, 15), TimeMode.DILATION, 0.15);
        original.setCreativeMode(true);
        original.setPriority(3);
        original.setExemptionMode(ExemptionMode.ALL_PLAYERS);
        UUID playerId = UUID.randomUUID();
        original.addExemptPlayer(playerId);
        original.setAnchorPos(new BlockPos(1, 65, 2));
        original.setLinkedRedstoneFieldId("source_anchor");
        original.getLoopRecorder().setDurationTicks(300);
        original.getLoopRecorder().setMaxLayers(3);
        original.setMaxRewindTicks(1200);
        original.setRewindSpeed(-1.5);
        original.setAutoRewindOnExplosion(true);
        original.setVisibility(FieldVisibility.HIDDEN);
        original.setFilterMode(TargetFilterMode.WHITELIST);
        original.addFilteredEntityType(Identifier.parse("minecraft:zombie"));
        original.addFilteredEntityType(Identifier.parse("minecraft:arrow"));

        CompoundTag saved = original.saveToTag();
        ChronoField loaded = ChronoField.loadFromTag(saved);

        assertEquals("persist_test", loaded.getId());
        assertEquals(42L, loaded.getCreatedOrder());
        assertEquals(FieldShape.BOX, loaded.getShape());
        assertEquals(TimeMode.DILATION, loaded.getMode());
        assertEquals(0.15, loaded.getConfiguredTimeScale(), 1e-6);
        assertTrue(loaded.isCreativeMode());
        assertEquals(3, loaded.getPriority());
        assertEquals(ExemptionMode.ALL_PLAYERS, loaded.getExemptionMode());
        assertTrue(loaded.getExemptPlayers().contains(playerId));
        assertEquals(new BlockPos(1, 65, 2), loaded.getAnchorPos());
        assertEquals("source_anchor", loaded.getLinkedRedstoneFieldId());
        assertEquals(300, loaded.getLoopRecorder().getDurationTicks());
        assertEquals(3, loaded.getLoopRecorder().getMaxLayers());
        assertEquals(1200, loaded.getMaxRewindTicks());
        assertEquals(-1.5, loaded.getRewindSpeed(), 1e-6);
        assertTrue(loaded.isAutoRewindOnExplosion());
        assertEquals(FieldVisibility.HIDDEN, loaded.getVisibility());
        assertEquals(TargetFilterMode.WHITELIST, loaded.getFilterMode());
        assertEquals(2, loaded.getFilteredEntityTypes().size());
        assertTrue(loaded.getFilteredEntityTypes().contains(Identifier.parse("minecraft:zombie")));
        assertTrue(loaded.getFilteredEntityTypes().contains(Identifier.parse("minecraft:arrow")));
        assertFalse(loaded.affectsBlocks(), "WHITELIST filter mode must leave blocks unaffected");
    }

    @Test
    void targetFilterDefaultsToAllAndSupportsAddRemoveClear() {
        ChronoField field = ChronoField.createSphere("flt", 1, new Vec3(0, 64, 0), 6.0, TimeMode.STASIS, 0.0);
        assertEquals(TargetFilterMode.ALL, field.getFilterMode(), "Target filter must default to ALL");
        assertTrue(field.affectsBlocks());
        assertTrue(field.getFilteredEntityTypes().isEmpty());

        Identifier zombie = Identifier.parse("minecraft:zombie");
        Identifier creeper = Identifier.parse("minecraft:creeper");
        assertTrue(field.addFilteredEntityType(zombie));
        assertFalse(field.addFilteredEntityType(zombie), "Duplicate add must return false");
        assertTrue(field.addFilteredEntityType(creeper));
        assertEquals(2, field.getFilteredEntityTypes().size());

        assertTrue(field.removeFilteredEntityType(zombie));
        assertEquals(1, field.getFilteredEntityTypes().size());
        assertFalse(field.getFilteredEntityTypes().contains(zombie));

        field.setFilterMode(TargetFilterMode.BLACKLIST);
        assertTrue(field.affectsBlocks(), "BLACKLIST must still affect blocks");
        field.setFilterMode(TargetFilterMode.HOSTILES);
        assertFalse(field.affectsBlocks(), "HOSTILES must leave blocks unaffected");

        field.clearFilteredEntityTypes();
        assertTrue(field.getFilteredEntityTypes().isEmpty());
    }

    @Test
    void perFieldMaxRewindTicksAllowsLongerBuffersAndTrimsWhenLowered() {
        ChronoField field = ChronoField.createSphere("rw_buf", 1, new Vec3(0, 64, 0), 5.0, TimeMode.DILATION, 1.0);
        field.setMaxRewindTicks(1200); // 60 seconds
        assertEquals(1200, field.getCausalityRecorder().getMaxTicks());
        assertEquals(0, field.getCausalityRecorder().recordedTickCount(), "Newly placed field must have 0 recorded history");

        // Record 900 ticks (45s) — exceeds default 30s (600t), must keep all 900t!
        for (int t = 1; t <= 900; t++) {
            field.getCausalityRecorder().beginTick(t);
            field.getCausalityRecorder().recordExplosionEvent(new BlockPos(0, 64, 0));
            field.getCausalityRecorder().flushPendingSnapshot();
        }
        assertEquals(900, field.getCausalityRecorder().recordedTickCount());

        // Lowering maxRewindTicks to 300 (15s) immediately trims older snapshots
        field.setMaxRewindTicks(300);
        assertEquals(300, field.getCausalityRecorder().recordedTickCount());
    }

    @Test
    void temporaryPocketFieldCountsDownAndExpiresCleanly() {
        ChronoField temp = ChronoField.createSphere("orb_1", 10, new Vec3(0, 64, 0), 4.5, TimeMode.STASIS, 0.0);
        assertFalse(temp.isTemporary());
        temp.setTemporaryTicksRemaining(3);
        assertTrue(temp.isTemporary());
        assertFalse(temp.tickTemporaryLifetime()); // 2 left
        assertFalse(temp.tickTemporaryLifetime()); // 1 left
        assertTrue(temp.tickTemporaryLifetime());  // 0 -> expired!
    }

    @Test
    void autoRewindOnExplosionArmsWaitsTriggersAndRespectsToggle() {
        ChronoField field = ChronoField.createSphere("auto_rw", 1, new Vec3(0, 64, 0), 6.0, TimeMode.DILATION, 1.0);
        field.setCreativeMode(true);
        // Record 200 ticks of history
        for (int t = 1; t <= 200; t++) {
            field.getCausalityRecorder().beginTick(t);
            field.getCausalityRecorder().recordExplosionEvent(new BlockPos(0, 64, 0));
            field.getCausalityRecorder().flushPendingSnapshot();
        }

        // Disabled by default -> explosion must NOT arm auto-rewind
        assertFalse(field.isAutoRewindOnExplosion());
        field.notifyExplosionForAutoRewind(200L);
        assertFalse(field.hasPendingAutoRewind());

        // Enable -> arm -> toggle off cancels pending countdown cleanly
        field.setAutoRewindOnExplosion(true);
        field.notifyExplosionForAutoRewind(200L);
        assertTrue(field.hasPendingAutoRewind());
        field.setAutoRewindOnExplosion(false);
        assertFalse(field.hasPendingAutoRewind());

        // Re-enable -> arm -> after 40 ticks returns ~140 ticks of history to rewind (5s before blast + 2s delay)
        field.setAutoRewindOnExplosion(true);
        field.notifyExplosionForAutoRewind(200L);
        int triggeredHistory = 0;
        for (int t = 1; t <= 40; t++) {
            triggeredHistory = field.tickAutoRewind(200L + t);
            if (t < 40) {
                assertEquals(0, triggeredHistory, "Must wait full 40t delay before firing");
            }
        }
        assertEquals(140, triggeredHistory, "Auto-rewind must rewind 5s before explosion + 2s delay");
        assertFalse(field.hasPendingAutoRewind());
    }

    @Test
    void commandDurationParserSupportsTicksAndSeconds() throws Exception {
        assertEquals(200, ChronoFieldCommand.parseDurationTicks("200t"));
        assertEquals(300, ChronoFieldCommand.parseDurationTicks("15s"));
        assertEquals(10, ChronoFieldCommand.parseDurationTicks("0.5s"));
        assertEquals(40, ChronoFieldCommand.parseDurationTicks("40"));
        assertThrows(Exception.class, () -> ChronoFieldCommand.parseDurationTicks("0s"));
        assertThrows(Exception.class, () -> ChronoFieldCommand.parseDurationTicks("-5s"));
        assertThrows(Exception.class, () -> ChronoFieldCommand.parseDurationTicks("NaNs"));
        assertThrows(Exception.class, () -> ChronoFieldCommand.parseDurationTicks("Infinitys"));
        assertThrows(Exception.class, () -> ChronoFieldCommand.parseDurationTicks("-10t"));
        assertThrows(Exception.class, () -> ChronoFieldCommand.parseDurationTicks("0"));
        assertThrows(Exception.class, () -> ChronoFieldCommand.parseDurationTicks("9999999t"));
    }

    @Test
    void switchingModeAwayFromRewindClearsRewindState() {
        ChronoField field = ChronoField.createSphere("rw_clear", 1, new Vec3(0, 64, 0), 5.0, TimeMode.DILATION, 0.5);
        field.setCreativeMode(true);
        field.startRewind(40, -1.5);
        assertEquals(40, field.getRewindRemainingTicks());

        field.setMode(TimeMode.STASIS);
        assertEquals(0, field.getRewindRemainingTicks(), "Leaving REWIND via setMode must clear rewindRemainingTicks");
        assertEquals(0, field.consumeRewindSteps(), "Leaving REWIND must yield 0 rewind steps");
    }

    @Test
    void starvedDilationFieldStillComputesPositiveFluxCost() {
        ChronoField slow = ChronoField.createSphere("starved_slow", 1, new Vec3(0, 64, 0), 6.0, TimeMode.DILATION, 0.25);
        slow.setCreativeMode(false);
        slow.setStarvedOfFlux(true);
        slow.advanceTickAccumulator();
        assertEquals(1.0, slow.getEffectiveTimeScale(), 1e-6);
        assertTrue(slow.computeFluxCostPerTick() > 0.0, "Starved slow dilation field must keep positive flux cost");

        ChronoField fast = ChronoField.createSphere("starved_fast", 2, new Vec3(0, 64, 0), 6.0, TimeMode.DILATION, 4.0);
        fast.setCreativeMode(false);
        fast.setStarvedOfFlux(true);
        fast.advanceTickAccumulator();
        assertEquals(1.0, fast.getEffectiveTimeScale(), 1e-6);
        assertTrue(fast.computeFluxCostPerTick() > 0.0, "Starved accelerated dilation field must keep positive flux cost");
    }

    @Test
    void malformedNbtGeometrySanitizesSafely() {
        CompoundTag tag = new CompoundTag();
        tag.putString("Id", "corrupt");
        tag.putString("Shape", "sphere");
        tag.putDouble("Cx", Double.NaN);
        tag.putDouble("Cy", Double.POSITIVE_INFINITY);
        tag.putDouble("Cz", Double.NEGATIVE_INFINITY);
        tag.putDouble("Radius", Double.NaN);
        ChronoField loaded = ChronoField.loadFromTag(tag);
        assertTrue(Double.isFinite(loaded.getCenter().x));
        assertTrue(Double.isFinite(loaded.getCenter().y));
        assertTrue(Double.isFinite(loaded.getCenter().z));
        assertTrue(Double.isFinite(loaded.getRadius()) && loaded.getRadius() >= 1.0);
    }
}
