package com.chronofield.core;

public enum ExemptionMode {
    NONE("none"),
    LISTED_ONLY("listed_only"),
    ALL_PLAYERS("all_players");

    private final String serializedName;

    ExemptionMode(String serializedName) {
        this.serializedName = serializedName;
    }

    public String getSerializedName() {
        return serializedName;
    }

    public ExemptionMode next() {
        ExemptionMode[] vals = values();
        return vals[(ordinal() + 1) % vals.length];
    }

    public static ExemptionMode byName(String name) {
        for (ExemptionMode m : values()) {
            if (m.serializedName.equalsIgnoreCase(name)) {
                return m;
            }
        }
        return LISTED_ONLY;
    }
}
