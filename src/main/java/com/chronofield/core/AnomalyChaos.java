package com.chronofield.core;

import java.util.UUID;

/**
 * Deterministic, zero-allocation chaotic per-entity temporal state resolver shared by server & client
 * for {@link TimeMode#ANOMALY} (Temporal Rift).
 * Each entity gets an independent time offset, switches mode every 1.0s..3.0s (20..60 ticks),
 * and never repeats the exact same mode twice in a row.
 */
public final class AnomalyChaos {
    public record AnomalyState(TimeMode mode, double scale, int ticksToRun, float fractionalAccumulator) {}

    private static final AnomalyState STASIS_STATE = new AnomalyState(TimeMode.STASIS, 0.0, 0, 1.0f);

    private static final int[][] SPLIT_PATTERNS = {
            {60},
            {20, 40},
            {30, 30},
            {40, 20},
            {20, 20, 20},
            {25, 35},
            {35, 25}
    };

    private static final double[] MODE_SCALES = {
            0.0,   // 0: STASIS
            0.12,  // 1: DEEP SLOW
            0.35,  // 2: SLOW
            2.0,   // 3: FAST
            3.2    // 4: HYPER
    };

    private AnomalyChaos() {}

    public static AnomalyState evaluate(long seed, UUID entityId, long anomalyTick) {
        long entityHash = mix64(seed ^ mix64(entityId.getMostSignificantBits()) ^ Long.rotateLeft(entityId.getLeastSignificantBits(), 23));
        long offset = Math.floorMod(entityHash, 600L);
        long t = Math.max(0L, anomalyTick) + offset;

        long window = Math.floorDiv(t, 60L);
        int inWindow = (int) Math.floorMod(t, 60L);

        int patternIdx = (int) Math.floorMod(mix64(entityHash ^ (window * 0x9E3779B97F4A7C15L)), SPLIT_PATTERNS.length);
        int[] pattern = SPLIT_PATTERNS[patternIdx];
        int subSeg = 0;
        int acc = 0;
        for (int i = 0; i < pattern.length; i++) {
            acc += pattern[i];
            if (inWindow < acc) {
                subSeg = i;
                break;
            }
        }

        long segId = window * 3L + subSeg;
        int bucket = pickDistinctBucket(entityHash, segId);
        double scale = MODE_SCALES[bucket];
        if (bucket == 0) {
            return STASIS_STATE;
        }

        double prevPhase = Math.floor(anomalyTick * scale);
        double nextPhase = Math.floor((anomalyTick + 1L) * scale);
        int ticks = Math.clamp((int) (nextPhase - prevPhase), 0, 4);
        float frac = (float) Math.clamp((anomalyTick * scale) - prevPhase, 0.0, 1.0);
        return new AnomalyState(TimeMode.DILATION, scale, ticks, frac);
    }

    private static int pickDistinctBucket(long entityHash, long segId) {
        int raw = (int) Math.floorMod(mix64(entityHash ^ (segId * 0xBF58476D1CE4E5B9L)), MODE_SCALES.length);
        if (segId <= 0L) return raw;
        int prevRaw = (int) Math.floorMod(mix64(entityHash ^ ((segId - 1L) * 0xBF58476D1CE4E5B9L)), MODE_SCALES.length);
        if (raw == prevRaw) {
            int shift = 1 + (int) Math.floorMod(mix64(entityHash ^ (segId * 0x94D049BB133111EBL)), MODE_SCALES.length - 1);
            return (raw + shift) % MODE_SCALES.length;
        }
        return raw;
    }

    public static final double MAX_RADIUS_DELTA = 1.5;
    private static final double RADIUS_SEGMENT_TICKS = 24.0;
    private static final double MIN_WAYPOINT_STEP = 0.45;

    /**
     * Smoothly (C1-continuous quintic smootherstep) interpolates between seeded random radius
     * offsets in [-1.5, +1.5], clamped to a minimum radius of 3.0 blocks.
     */
    public static double computePulsedRadius(long seed, double baseRadius, double anomalyTick) {
        double t = Math.max(0.0, anomalyTick);
        long seg = (long) Math.floor(t / RADIUS_SEGMENT_TICKS);
        double u = (t - seg * RADIUS_SEGMENT_TICKS) / RADIUS_SEGMENT_TICKS;
        double s = u * u * u * (u * (u * 6.0 - 15.0) + 10.0);
        double v0 = radiusWaypoint(seed, seg);
        double v1 = radiusWaypoint(seed, seg + 1L);
        double offset = v0 + (v1 - v0) * s;
        return Math.max(3.0, baseRadius + Math.clamp(offset, -MAX_RADIUS_DELTA, MAX_RADIUS_DELTA));
    }

    public static double computePulsedRadius(long seed, double baseRadius, long anomalyTick) {
        return computePulsedRadius(seed, baseRadius, (double) anomalyTick);
    }

    private static double radiusWaypoint(long seed, long seg) {
        if (seg <= 0L) return 0.0;
        double raw = rawRadiusOffset(seed, seg);
        double prev = rawRadiusOffset(seed, seg - 1L);
        if (Math.abs(raw - prev) >= MIN_WAYPOINT_STEP) {
            return raw;
        }
        double unit = hashUnitDouble(mix64(seed ^ (seg * 0x94D049BB133111EBL) ^ 0xA24BAED4963EE407L));
        if (prev >= 0.0) {
            double upper = prev - MIN_WAYPOINT_STEP;
            return -MAX_RADIUS_DELTA + unit * (upper + MAX_RADIUS_DELTA);
        } else {
            double lower = prev + MIN_WAYPOINT_STEP;
            return lower + unit * (MAX_RADIUS_DELTA - lower);
        }
    }

    private static double rawRadiusOffset(long seed, long seg) {
        if (seg <= 0L) return 0.0;
        double unit = hashUnitDouble(mix64(seed ^ (seg * 0xD1B54A32D192ED03L)));
        return (unit * 2.0 - 1.0) * MAX_RADIUS_DELTA;
    }

    private static double hashUnitDouble(long hash) {
        return ((hash >>> 11) * 0x1.0p-53);
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
