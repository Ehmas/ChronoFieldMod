package com.chronofield.watch;

/**
 * Fixed-size ring buffer of one player's recent states, one sample per server tick.
 * Backed by primitive arrays so that recording never allocates.
 */
public final class PlayerTimeline {
    /** How far the Pocket Watch rewinds (5 seconds). */
    public static final int REWIND_TICKS = 100;
    /** Shortest history worth rewinding (1 second). */
    public static final int MIN_TICKS = 20;

    private static final int CAPACITY = REWIND_TICKS + 1; // "now" plus REWIND_TICKS into the past

    private final double[] x = new double[CAPACITY];
    private final double[] y = new double[CAPACITY];
    private final double[] z = new double[CAPACITY];
    private final float[] yRot = new float[CAPACITY];
    private final float[] xRot = new float[CAPACITY];
    private final float[] health = new float[CAPACITY];
    private final float[] saturation = new float[CAPACITY];
    private final int[] food = new int[CAPACITY];
    private final int[] air = new int[CAPACITY];
    private final int[] fire = new int[CAPACITY];

    private long total = 0; // samples recorded since the last clear; sample n lives in slot n % CAPACITY

    public void record(double px, double py, double pz, float yaw, float pitch,
                       float hp, int foodLevel, float sat, int airSupply, int fireTicks) {
        int slot = (int) (total % CAPACITY);
        x[slot] = px;
        y[slot] = py;
        z[slot] = pz;
        yRot[slot] = yaw;
        xRot[slot] = pitch;
        health[slot] = hp;
        food[slot] = foodLevel;
        saturation[slot] = sat;
        air[slot] = airSupply;
        fire[slot] = fireTicks;
        total++;
    }

    public void clear() {
        total = 0;
    }

    /** Number of samples recorded; also the sequence number the next sample will get. */
    public long totalRecorded() {
        return total;
    }

    /** How many ticks a rewind would go back now, or 0 when there is less than {@code MIN_TICKS} of history. */
    public int rewindTicks() {
        int back = (int) Math.min(REWIND_TICKS, Math.max(0, total - 1));
        return back < MIN_TICKS ? 0 : back;
    }

    /** Slot of the sample with the given sequence number (must be among the newest {@code CAPACITY}). */
    public int slot(long sequence) {
        return (int) (sequence % CAPACITY);
    }

    public double x(int slot) { return x[slot]; }
    public double y(int slot) { return y[slot]; }
    public double z(int slot) { return z[slot]; }
    public float yRot(int slot) { return yRot[slot]; }
    public float xRot(int slot) { return xRot[slot]; }
    public float health(int slot) { return health[slot]; }
    public int food(int slot) { return food[slot]; }
    public float saturation(int slot) { return saturation[slot]; }
    public int air(int slot) { return air[slot]; }
    public int fire(int slot) { return fire[slot]; }
}
