package com.chronofield.core;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;

/** Trigger plane and clock of the Chronometer Gate. */
public final class GateMath {
    public static final int HEIGHT = 4;
    /** A longer step in one tick is a teleport, not a passage. */
    public static final double MAX_STEP = 12.0;

    private GateMath() {}

    /**
     * Whether moving from {@code from} to {@code to} goes through the vertical plane standing on {@code gate}.
     *
     * @param alongX the plane's normal is the X axis
     * @param width  blocks, centred on the gate
     */
    public static boolean crosses(Vec3 from, Vec3 to, BlockPos gate, boolean alongX, int width) {
        double plane = (alongX ? gate.getX() : gate.getZ()) + 0.5;
        double before = (alongX ? from.x : from.z) - plane;
        double after = (alongX ? to.x : to.z) - plane;
        if ((before < 0.0) == (after < 0.0) || from.distanceToSqr(to) > MAX_STEP * MAX_STEP) return false;
        double t = before / (before - after);
        double side = alongX ? from.z + (to.z - from.z) * t - gate.getZ() - 0.5
                : from.x + (to.x - from.x) * t - gate.getX() - 0.5;
        double up = from.y + (to.y - from.y) * t - gate.getY();
        return Math.abs(side) <= width / 2.0 && up >= -0.1 && up <= HEIGHT;
    }

    /** Ticks as m:ss.cc. */
    public static String formatTime(int ticks) {
        int centis = ticks * 5;
        return String.format(Locale.ROOT, "%d:%02d.%02d", centis / 6000, centis / 100 % 60, centis % 100);
    }
}
