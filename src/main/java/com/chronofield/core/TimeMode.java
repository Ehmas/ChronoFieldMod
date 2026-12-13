package com.chronofield.core;

public enum TimeMode {
    DILATION("dilation", 0xFF38BDF8),
    STASIS("stasis", 0xFFE2E8F0),
    REWIND("rewind", 0xFFC084FC),
    LOOP("loop", 0xFF34D399);

    private final String serializedName;
    private final int defaultColor;

    TimeMode(String serializedName, int defaultColor) {
        this.serializedName = serializedName;
        this.defaultColor = defaultColor;
    }

    public String getSerializedName() {
        return serializedName;
    }

    public int getDefaultColor() {
        return defaultColor;
    }

    public TimeMode next() {
        TimeMode[] vals = values();
        return vals[(ordinal() + 1) % vals.length];
    }

    public static TimeMode byName(String name) {
        for (TimeMode mode : values()) {
            if (mode.serializedName.equalsIgnoreCase(name)) {
                return mode;
            }
        }
        return DILATION;
    }
}
