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

    /** Oscillates smoothly across [baseRadius - 3.0, baseRadius + 3.0] with a minimum radius of 3.0 blocks. */
    public static double computePulsedRadius(double baseRadius, long anomalyTick) {
        double wave = 2.1 * Math.sin(anomalyTick * 0.075) + 0.9 * Math.sin(anomalyTick * 0.19 + 1.3);
        return Math.max(3.0, baseRadius + Math.clamp(wave, -3.0, 3.0));
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
