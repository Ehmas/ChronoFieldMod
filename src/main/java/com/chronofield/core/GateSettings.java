package com.chronofield.core;

/** What a Chronometer Gate track is set to do; kept by its start gate. */
public record GateSettings(boolean enabled, boolean recordOnRedstone, boolean replayOnRedstone, boolean repeat,
                           boolean race, int width) {
    public static final int MIN_WIDTH = 1;
    public static final int MAX_WIDTH = 9;
    public static final GateSettings DEFAULT = new GateSettings(true, false, false, true, true, 3);

    public GateSettings {
        width = Math.clamp(width, MIN_WIDTH, MAX_WIDTH);
    }

    public GateSettings withWidth(int newWidth) {
        return new GateSettings(enabled, recordOnRedstone, replayOnRedstone, repeat, race, newWidth);
    }
}
