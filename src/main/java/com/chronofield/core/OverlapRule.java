package com.chronofield.core;

public enum OverlapRule {
    PRIORITY_MULTIPLICATIVE("priority_multiplicative"),
    MIN_SPEED("min_speed"),
    MAX_SPEED("max_speed"),
    NEWEST("newest");

    private final String serializedName;

    OverlapRule(String serializedName) {
        this.serializedName = serializedName;
    }

    public String getSerializedName() {
        return serializedName;
    }

    public static OverlapRule byName(String name) {
        for (OverlapRule r : values()) {
            if (r.serializedName.equalsIgnoreCase(name)) {
                return r;
            }
        }
        return PRIORITY_MULTIPLICATIVE;
    }
}
