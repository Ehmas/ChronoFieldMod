package com.chronofield;

import com.chronofield.block.ChronoRuneBlock;
import com.chronofield.block.ChronoRuneBlockEntity;
import com.chronofield.block.EchoPlatformBlockEntity;
import com.chronofield.block.KineticBufferBlockEntity;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.EchoSteps;
import com.chronofield.feature.ProjectileHistory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class NewFeaturesTest {

    @Test
    void echoStepPlacementAndStages() {
        assertEquals(new BlockPos(5, 63, 10), EchoSteps.computeTargetPos(5.4, 64.0, 10.2));
        assertEquals(new BlockPos(5, 64, 10), EchoSteps.computeTargetPos(5.4, 64.85, 10.2));
        assertEquals(new BlockPos(5, 63, 10), EchoSteps.computeTargetPos(5.4, 64.74, 10.2));

        assertEquals(0, EchoPlatformBlockEntity.stageFor(40));
        assertEquals(0, EchoPlatformBlockEntity.stageFor(31));
        assertEquals(1, EchoPlatformBlockEntity.stageFor(30));
        assertEquals(2, EchoPlatformBlockEntity.stageFor(15));
        assertEquals(3, EchoPlatformBlockEntity.stageFor(1));
    }

    @Test
    void kineticBufferThresholdsAndSixDirections() {
        // Walking / tiny bumps are rejected
        assertEquals(0.0, KineticBufferBlockEntity.speedFromFall(0.5));
        assertEquals(0.0, KineticBufferBlockEntity.speedFromFall(0.65));
        assertEquals(0.0, KineticBufferBlockEntity.speedFromProjectile(0.1));
        assertEquals(0.0, KineticBufferBlockEntity.speedFromItem(0.05));

        // Real jumps/falls/throws scale & clamp properly
        double smallJump = KineticBufferBlockEntity.speedFromFall(1.2);
        double towerFall = KineticBufferBlockEntity.speedFromFall(15.0);
        double hugeFall = KineticBufferBlockEntity.speedFromFall(200.0);
        assertTrue(smallJump >= KineticBufferBlockEntity.MIN_STORED_SPEED);
        assertTrue(towerFall > smallJump);
        assertEquals(KineticBufferBlockEntity.MAX_STORED_SPEED, hugeFall);

        // Horizontal launch adds slight upward lift so floor friction doesn't swallow it
        Vec3 northLaunch = KineticBufferBlockEntity.computeLaunchVector(Direction.NORTH, 1.5);
        assertEquals(-1.5, northLaunch.z, 1e-6);
        assertTrue(northLaunch.y >= 0.28);

        // Vertical UP launch goes straight up
        Vec3 upLaunch = KineticBufferBlockEntity.computeLaunchVector(Direction.UP, 1.4);
        assertEquals(0.0, upLaunch.x, 1e-6);
        assertEquals(1.4, upLaunch.y, 1e-6);
        assertEquals(0.0, upLaunch.z, 1e-6);

        // Detection box extends 0.30 blocks past each face (reaches through carpet at 0.0625)
        BlockPos p = new BlockPos(0, 64, 0);
        AABB upBox = KineticBufferBlockEntity.computeDetectionBox(p, Direction.UP);
        assertEquals(65.0, upBox.minY, 1e-6);
        assertEquals(65.30, upBox.maxY, 1e-6);
        AABB downBox = KineticBufferBlockEntity.computeDetectionBox(p, Direction.DOWN);
        assertEquals(63.70, downBox.minY, 1e-6);
        assertEquals(64.0, downBox.maxY, 1e-6);
    }

    @Test
    void projectileHistoryRingBufferReversesAndDeduplicates() {
        ProjectileHistory.Trail trail = new ProjectileHistory.Trail(UUID.randomUUID(), 0, 10, 0, false);
        assertEquals(1, trail.frameCount());

        // Stationary frames do not push duplicates
        assertFalse(trail.push(0.0, 10.0, 0.0, 0.0));
        assertEquals(1, trail.frameCount());

        // Push more than MAX_FRAMES; oldest wrap cleanly and pop in exact reverse LIFO order
        for (int i = 1; i <= ProjectileHistory.MAX_FRAMES + 20; i++) {
            assertTrue(trail.push(i, 10.0, 0.0, 2.0));
        }
        assertEquals(ProjectileHistory.MAX_FRAMES, trail.frameCount());

        double[] out = new double[3];
        assertTrue(trail.popLatest(out));
        assertEquals(ProjectileHistory.MAX_FRAMES + 20, out[0], 1e-6);
        assertTrue(trail.popLatest(out));
        assertEquals(ProjectileHistory.MAX_FRAMES + 19, out[0], 1e-6);

        int remaining = 0;
        while (trail.popLatest(out)) remaining++;
        assertEquals(ProjectileHistory.MAX_FRAMES - 2, remaining);
        assertFalse(trail.popLatest(out));
    }

    @Test
    void chronoRuneSpecsAndDeterministicFieldId() {
        var stasis = ChronoRuneBlockEntity.specFor(ChronoRuneBlock.MODE_STASIS);
        assertEquals(TimeMode.STASIS, stasis.mode());
        assertEquals(0.0, stasis.scale(), 1e-6);
        assertTrue(stasis.fluxCost() > 0.0);

        var slow = ChronoRuneBlockEntity.specFor(ChronoRuneBlock.MODE_SLOW);
        assertEquals(TimeMode.DILATION, slow.mode());
        assertEquals(0.15, slow.scale(), 1e-6);

        var accel = ChronoRuneBlockEntity.specFor(ChronoRuneBlock.MODE_ACCEL);
        assertEquals(TimeMode.DILATION, accel.mode());
        assertEquals(3.0, accel.scale(), 1e-6);

        assertEquals(
                ChronoRuneBlockEntity.fieldIdFor(new BlockPos(10, 64, -3)),
                ChronoRuneBlockEntity.fieldIdFor(new BlockPos(10, 64, -3))
        );
        assertTrue(ChronoRuneBlockEntity.fieldIdFor(new BlockPos(1, 2, 3)).startsWith(ChronoFieldManager.RUNE_PREFIX));
    }

    @Test
    void kineticModeMultiPlayerBlendingAndPersistence() {
        // 0 players -> 0.05x
        assertEquals(0.05, ChronoFieldManager.computeKineticTargetScale(List.of(), 1.5), 1e-6);

        // 1 player still -> 0.05x; sprinting (~0.28 b/t) -> peak
        assertEquals(0.05, ChronoFieldManager.computeKineticTargetScale(List.of(0.0), 1.5), 1e-6);
        assertEquals(1.5, ChronoFieldManager.computeKineticTargetScale(List.of(0.28), 1.5), 1e-6);

        // 2 players: both still -> 0.05x; one sprinting & one still -> 0.85 blended (NOT frozen!)
        assertEquals(0.05, ChronoFieldManager.computeKineticTargetScale(List.of(0.0, 0.0), 1.5), 1e-6);
        double mixed = ChronoFieldManager.computeKineticTargetScale(List.of(0.28, 0.0), 1.5);
        assertEquals(0.05 + 0.85 * 1.45, mixed, 1e-6);
        assertTrue(mixed > 1.0 && mixed < 1.5);

        // Both sprinting -> full peak
        assertEquals(1.5, ChronoFieldManager.computeKineticTargetScale(List.of(0.28, 0.32), 1.5), 1e-6);

        // Field smoothing & NBT save/load round-trip
        ChronoField field = ChronoField.createSphere("kin_test", 1L, new Vec3(0, 64, 0), 8.0, TimeMode.KINETIC, 1.5);
        field.updateKineticScale(1.5);
        assertTrue(field.getKineticEffectiveScale() > 0.05 && field.getKineticEffectiveScale() < 1.5);
        field.advanceTickAccumulator();
        assertEquals(field.getKineticEffectiveScale(), field.getEffectiveTimeScale(), 1e-6);

        CompoundTag saved = field.saveToTag();
        ChronoField loaded = ChronoField.loadFromTag(saved);
        assertEquals(TimeMode.KINETIC, loaded.getMode());
        assertEquals(1.5, loaded.getConfiguredTimeScale(), 1e-6);
    }
}
