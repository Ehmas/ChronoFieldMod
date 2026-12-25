package com.chronofield;

import com.chronofield.block.PhaseBlock.Phase;
import com.chronofield.core.ChronoField;
import com.chronofield.core.FieldShape;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.ReturnPearls;
import com.chronofield.feature.SyncLinks;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class V18FeaturesTest {

    private static Vec3i sphere(double radius, int x, int y, int z) {
        return ChronoField.clampAnchorOffset(FieldShape.SPHERE, new Vec3i(x, y, z), radius, radius, radius);
    }

    private static Vec3i box(double halfX, double halfY, double halfZ, int x, int y, int z) {
        return ChronoField.clampAnchorOffset(FieldShape.BOX, new Vec3i(x, y, z), halfX, halfY, halfZ);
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
