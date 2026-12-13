package com.chronofield.watch;

/**
 * Fixed-size ring buffer of one player's recent states, one sample per server tick.
 * Backed by primitive arrays so that recording never allocates.
 */
public final class PlayerTimeline {
    /** How far the Pocket Watch rewinds (5 seconds). */
    public static final int REWIND_TICKS = 100;
    /** How far Death Insurance rewinds (10 seconds); this is all the history that is kept. */
    public static final int MAX_TICKS = 200;
    /** Shortest history the Pocket Watch bothers to rewind (1 second). */
    public static final int MIN_TICKS = 20;

    private static final int CAPACITY = MAX_TICKS + 1; // "now" plus MAX_TICKS into the past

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

    private long total = 0; // sequence number of the next sample; sample n lives in slot n % CAPACITY
    private int size = 0;   // how many samples before "total" are still valid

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
        if (size < CAPACITY) size++;
    }

    public void clear() {
        total = 0;
        size = 0;
    }

    /** Drops the newest samples after they have been rewound; older history stays usable. */
    public void truncate(int newest) {
        int removed = Math.min(newest, size);
        total -= removed;
        size -= removed;
    }

    /** Number of samples recorded; also the sequence number the next sample will get. */
    public long totalRecorded() {
        return total;
    }

    /** How many ticks a rewind limited to {@code limit} would go back, or 0 with less than {@code minimum}. */
    public int rewindTicks(int limit, int minimum) {
        int back = Math.min(limit, Math.max(0, size - 1));
        return back < minimum ? 0 : back;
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
