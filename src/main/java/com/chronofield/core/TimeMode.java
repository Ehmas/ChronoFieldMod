package com.chronofield.core;

public enum TimeMode {
    DILATION("dilation"),
    STASIS("stasis"),
    REWIND("rewind"),
    LOOP("loop"),
    ANOMALY("anomaly"),
    KINETIC("kinetic"),
    PULSE("pulse");

    private final String serializedName;

    TimeMode(String serializedName) {
        this.serializedName = serializedName;
    }

    public String getSerializedName() {
        return serializedName;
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
