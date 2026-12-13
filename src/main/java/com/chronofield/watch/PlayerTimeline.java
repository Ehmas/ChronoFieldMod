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

    private int head = 0; // next slot to write
    private int size = 0;

    public void record(double px, double py, double pz, float yaw, float pitch,
                       float hp, int foodLevel, float sat, int airSupply, int fireTicks) {
        x[head] = px;
        y[head] = py;
        z[head] = pz;
        yRot[head] = yaw;
        xRot[head] = pitch;
        health[head] = hp;
        food[head] = foodLevel;
        saturation[head] = sat;
        air[head] = airSupply;
        fire[head] = fireTicks;
        head = (head + 1) % CAPACITY;
        if (size < CAPACITY) size++;
    }

    public void clear() {
        head = 0;
        size = 0;
    }

    /** Number of ticks we can currently go back. */
    public int availableTicks() {
        return Math.max(0, size - 1);
    }

    /**
     * Slot index of the sample {@code REWIND_TICKS} ago (or the oldest one we have),
     * or -1 when there is less than {@code MIN_TICKS} of history.
     */
    public int rewindSlot() {
        int back = Math.min(REWIND_TICKS, availableTicks());
        if (back < MIN_TICKS) return -1;
        return Math.floorMod(head - 1 - back, CAPACITY);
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
