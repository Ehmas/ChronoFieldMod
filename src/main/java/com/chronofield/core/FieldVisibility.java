package com.chronofield.core;

/**
 * Controls how a ChronoField's 3D boundary is rendered on the client:
 * - FULL: translucent refractive shell + animated rings/wireframe
 * - OUTLINE: clean wireframe/rings only (no translucent shell)
 * - HIDDEN: completely invisible boundary (zero render cost)
 */
public enum FieldVisibility {
    FULL("full", "Full"),
    OUTLINE("outline", "Line"),
    HIDDEN("hidden", "Off");

    private final String serializedName;
    private final String shortLabel;

    FieldVisibility(String serializedName, String shortLabel) {
        this.serializedName = serializedName;
        this.shortLabel = shortLabel;
    }

    public String getSerializedName() {
        return serializedName;
    }

    public String getShortLabel() {
        return shortLabel;
    }

    public FieldVisibility next() {
        FieldVisibility[] vals = values();
        return vals[(ordinal() + 1) % vals.length];
    }

    public static FieldVisibility byName(String name) {
        for (FieldVisibility v : values()) {
            if (v.serializedName.equalsIgnoreCase(name)) {
                return v;
            }
        }
        return FULL;
    }
}
