package com.chronofield;

import com.chronofield.block.PhaseBlock.Phase;
import com.chronofield.core.ChronoField;
import com.chronofield.core.FieldShape;
import com.chronofield.core.TimeMode;
import net.minecraft.core.Vec3i;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class V18FeaturesTest {

    private static Vec3i sphere(double radius, int x, int y, int z) {
        return ChronoField.clampAnchorOffset(FieldShape.SPHERE, new Vec3i(x, y, z), radius, radius, radius);
    }

    private static Vec3i box(double halfX, double halfY, double halfZ, int x, int y, int z) {
        return ChronoField.clampAnchorOffset(FieldShape.BOX, new Vec3i(x, y, z), halfX, halfY, halfZ);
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
