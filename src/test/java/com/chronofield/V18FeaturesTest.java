package com.chronofield;

import com.chronofield.block.PhaseBlock.Phase;
import com.chronofield.core.ChronoField;
import com.chronofield.core.FieldShape;
import com.chronofield.core.GateMath;
import com.chronofield.core.GateRecording;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.ReturnPearls;
import com.chronofield.feature.SyncLinks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

public class V18FeaturesTest {

    private static Vec3i sphere(double radius, int x, int y, int z) {
        return ChronoField.clampAnchorOffset(FieldShape.SPHERE, new Vec3i(x, y, z), radius, radius, radius);
    }

    private static Vec3i box(double halfX, double halfY, double halfZ, int x, int y, int z) {
        return ChronoField.clampAnchorOffset(FieldShape.BOX, new Vec3i(x, y, z), halfX, halfY, halfZ);
    }

    private static GateRecording.Pose pose(float x, float yRot, String item) {
        return new GateRecording.Pose(x, 1.0f, -2.0f, yRot, 30.0f, GateRecording.SPRINTING, item);
    }

    private static GateRecording gateRun(int duration) {
        GateRecording run = new GateRecording("Ada");
        for (int tick = 0; tick < duration; tick += 2) run.add(tick, pose(tick, 170.0f + tick, tick < 4 ? "" : "minecraft:stick"));
        run.add(duration, pose(duration, 170.0f + duration, "minecraft:clock"));
        return run;
    }

    @Test
    void gateRecordingSurvivesARoundTrip() {
        GateRecording back = GateRecording.decode(gateRun(301).encode());
        assertNotNull(back);
        assertEquals("Ada", back.runner());
        assertEquals(301, back.duration());
        assertEquals(152, back.frames());
        for (int tick : new int[]{0, 1, 3, 150, 300, 301}) assertEquals(tick, back.sample(tick).x(), 1e-4, "tick " + tick);
        assertEquals("", back.sample(2).item());
        assertEquals("minecraft:stick", back.sample(100).item());
        assertEquals("minecraft:clock", back.sample(301).item());
        assertEquals(GateRecording.SPRINTING, back.sample(100).flags());
        // Turning past 180 degrees goes the short way round
        assertEquals(1.0, Math.cos(Math.toRadians(back.sample(11).yRot() - 181.0f)), 1e-3);
    }

    @Test
    void gateRecordingGrowsUpToTenMinutes() {
        GateRecording run = new GateRecording("Ada");
        for (int tick = 0; tick <= GateRecording.MAX_TICKS; tick += 2) assertTrue(run.add(tick, pose(tick, 0, "")));
        assertEquals(GateRecording.MAX_FRAMES, run.frames());
        assertFalse(run.add(GateRecording.MAX_TICKS + 2, pose(0, 0, "")));
        assertTrue(run.encode().length < 120_000);
        assertNotNull(GateRecording.decode(run.encode()));
    }

    @Test
    void brokenGateRecordingsAreRejected() {
        byte[] good = gateRun(10).encode();
        assertNull(GateRecording.decode(new byte[0]));
        assertNull(GateRecording.decode(Arrays.copyOf(good, good.length - 1)));
        assertNull(GateRecording.decode(Arrays.copyOf(good, good.length + 1)));
        byte[] version = good.clone();
        version[0] = 9;
        assertNull(GateRecording.decode(version));
        byte[] duration = good.clone();
        duration[1] = 0x7F;
        assertNull(GateRecording.decode(duration));
        byte[] item = good.clone();
        item[item.length - 1] = 77;
        assertNull(GateRecording.decode(item));
        byte[] position = good.clone();
        // the x of the last frame becomes NaN
        position[position.length - 16] = 0x7F;
        position[position.length - 15] = (byte) 0xC0;
        assertNull(GateRecording.decode(position));
    }

    private static boolean through(Vec3 from, Vec3 to, int width) {
        return GateMath.crosses(from, to, new BlockPos(10, 64, 20), true, width);
    }

    @Test
    void gatePlaneIsCrossedFromBothSidesAtAnySpeed() {
        Vec3 west = new Vec3(9.0, 64.0, 20.5);
        Vec3 east = new Vec3(12.0, 64.0, 20.5);
        assertTrue(through(west, east, 3));
        assertTrue(through(east, west, 3));
        assertTrue(through(new Vec3(8.4, 66.0, 20.5), new Vec3(12.4, 66.0, 20.5), 1));
        assertFalse(through(west, new Vec3(10.4, 64.0, 20.5), 3));
        // Width, height and teleport limits
        assertTrue(through(west.add(0, 0, 1.4), east.add(0, 0, 1.4), 3));
        assertFalse(through(west.add(0, 0, 1.6), east.add(0, 0, 1.6), 3));
        assertTrue(through(west.add(0, 3.9, 0), east.add(0, 3.9, 0), 3));
        assertFalse(through(west.add(0, 4.1, 0), east.add(0, 4.1, 0), 3));
        assertFalse(through(west.add(0, -1, 0), east.add(0, -1, 0), 3));
        assertFalse(through(new Vec3(4.0, 64.0, 20.5), new Vec3(16.5, 64.0, 20.5), 3));
        // The other orientation
        assertTrue(GateMath.crosses(new Vec3(10.5, 64, 19), new Vec3(10.5, 64, 22), new BlockPos(10, 64, 20), false, 3));
    }

    @Test
    void gateTimesReadAsMinutesSecondsAndHundredths() {
        assertEquals("0:00.00", GateMath.formatTime(0));
        assertEquals("0:00.85", GateMath.formatTime(17));
        assertEquals("1:01.05", GateMath.formatTime(1221));
        assertEquals("10:00.00", GateMath.formatTime(GateRecording.MAX_TICKS));
    }

    @Test
    void linkLendsAbnormalTimeOnlyToSomeoneAtNormalSpeed() {
        assertEquals(0.0, SyncLinks.borrowedScale(1.0, 0.0));
        assertEquals(0.25, SyncLinks.borrowedScale(1.0, 0.25));
        assertEquals(3.0, SyncLinks.borrowedScale(1.005, 3.0));
        assertEquals(Double.NaN, SyncLinks.borrowedScale(1.0, 1.005));
        assertEquals(Double.NaN, SyncLinks.borrowedScale(0.0, 0.25));
        assertEquals(Double.NaN, SyncLinks.borrowedScale(2.0, 0.0));
        // Rewind and Rift chaos neither give nor take
        assertEquals(Double.NaN, SyncLinks.borrowedScale(Double.NaN, 0.0));
        assertEquals(Double.NaN, SyncLinks.borrowedScale(1.0, Double.NaN));
    }

    @Test
    void returnSearchesUpwardsBeforeSideways() {
        Vec3 origin = new Vec3(0.5, 64.0, 0.5);
        List<Vec3> tried = new ArrayList<>();
        assertNull(ReturnPearls.returnSpot(origin, spot -> {
            tried.add(spot);
            return false;
        }));
        assertEquals(12, tried.size());
        assertEquals(origin, tried.get(0));
        assertEquals(origin.add(0, 3, 0), tried.get(3));
        assertEquals(8, tried.subList(4, 12).stream()
                .filter(s -> s.y == origin.y && !s.equals(origin) && Math.abs(s.x - origin.x) <= 1 && Math.abs(s.z - origin.z) <= 1)
                .distinct().count());
        assertEquals(origin.add(0, 1, 0), ReturnPearls.returnSpot(origin, spot -> spot.y > origin.y));
    }

    @Test
    void phaseFollowsTheFlowOfTime() {
        assertEquals(Phase.STASIS, Phase.of(TimeMode.STASIS, 0.0));
        assertEquals(Phase.STASIS, Phase.of(TimeMode.PULSE, 0.0));
        assertEquals(Phase.SLOW, Phase.of(TimeMode.DILATION, 0.25));
        assertEquals(Phase.NORMAL, Phase.of(TimeMode.DILATION, 1.0));
        assertEquals(Phase.NORMAL, Phase.of(TimeMode.LOOP, 1.0));
        assertEquals(Phase.FAST, Phase.of(TimeMode.KINETIC, 2.0));
        assertEquals(Phase.REWIND, Phase.of(TimeMode.REWIND, -1.0));
    }

    @Test
    void sphereOffsetKeepsTheAnchorInside() {
        assertEquals(new Vec3i(0, 6, 0), sphere(8, 0, 6, 0));
        assertEquals(new Vec3i(0, 7, 0), sphere(8, 0, 8, 0));
        assertEquals(new Vec3i(0, -7, 0), sphere(8, 0, -20, 0));
    }

    @Test
    void sphereDiagonalShrinksTheWholeVectorTowardZero() {
        // length 8.66 -> scaled by 7 / 8.66 = 4.04 per axis
        assertEquals(new Vec3i(4, -4, 4), sphere(8, 5, -5, 5));
        assertEquals(new Vec3i(4, 5, 0), sphere(8, 4, 5, 0));
    }

    @Test
    void boxOffsetIsLimitedPerAxis() {
        assertEquals(new Vec3i(7, -3, 1), box(8, 4, 2.5, 20, -20, 5));
        assertEquals(new Vec3i(2, 3, -1), box(8, 4, 2.5, 2, 3, -1));
    }

    @Test
    void tinyOrBrokenSizesGiveNoOffset() {
        assertEquals(Vec3i.ZERO, sphere(0, 3, 3, 3));
        assertEquals(Vec3i.ZERO, sphere(1, 0, 1, 0));
        assertEquals(Vec3i.ZERO, box(0, 0.5, 1, 4, -4, 4));
        assertEquals(Vec3i.ZERO, sphere(0, 0, 0, 0));
        assertEquals(Vec3i.ZERO, sphere(Double.NaN, 3, 3, 3));
        assertEquals(Vec3i.ZERO, box(Double.NaN, Double.NaN, Double.NaN, 3, 3, 3));
    }
}
