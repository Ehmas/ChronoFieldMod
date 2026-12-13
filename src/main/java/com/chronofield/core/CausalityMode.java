package com.chronofield.core;

public enum CausalityMode {
    STRICT("strict"),
    SOFT("soft");

    private final String serializedName;

    CausalityMode(String serializedName) {
        this.serializedName = serializedName;
    }

    public String getSerializedName() {
        return serializedName;
    }

    public static CausalityMode byName(String name) {
        for (CausalityMode m : values()) {
            if (m.serializedName.equalsIgnoreCase(name)) {
                return m;
            }
        }
        return SOFT;
    }
}
