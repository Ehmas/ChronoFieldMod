package com.chronofield;

import com.chronofield.core.FieldShape;
import com.chronofield.core.StasisEdge;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StasisEdgeTest {
    private static final AABB BOX = new AABB(-3, -3, -3, 3, 3, 3);

    private static double fraction(FieldShape shape, Vec3 from, Vec3 move) {
        return StasisEdge.stopFraction(shape, Vec3.ZERO, 3.0, BOX, from, move);
    }

    @Test
    void stopsJustInsideBothShapes() {
        for (FieldShape shape : FieldShape.values()) {
            double t = fraction(shape, new Vec3(0, 0, -4), new Vec3(0, 0, 3));
            assertEquals(-2.9, -4 + 3 * t, 1.0e-9, shape.name());
        }
    }

    @Test
    void stopsEvenWhenTheMoveWouldJumpTheWholeField() {
        for (FieldShape shape : FieldShape.values()) {
            double t = fraction(shape, new Vec3(0, 0, -4), new Vec3(0, 0, 20));
            assertEquals(-2.9, -4 + 20 * t, 1.0e-9, shape.name());
        }
    }

    @Test
    void leavesOtherMovesAlone() {
        for (FieldShape shape : FieldShape.values()) {
            assertEquals(1.0, fraction(shape, new Vec3(0, 0, -8), new Vec3(0, 0, 3)), "stops short");
            assertEquals(1.0, fraction(shape, new Vec3(0, 0, -4), new Vec3(0, 0, -3)), "flies away");
            assertEquals(1.0, fraction(shape, new Vec3(0, 5, -4), new Vec3(0, 0, 8)), "misses");
            assertEquals(1.0, fraction(shape, Vec3.ZERO, new Vec3(0, 0, 8)), "starts inside");
        }
    }
}
