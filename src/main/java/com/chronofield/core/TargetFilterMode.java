package com.chronofield.core;

/**
 * Controls which entities and blocks are affected by a ChronoField:
 * - ALL: default — affects all entities (subject to player exemptions) and blocks
 * - WHITELIST ("Only"): affects ONLY entities whose EntityType is in the filter list (blocks unaffected)
 * - BLACKLIST ("Excl"): affects blocks and all entities EXCEPT those in the filter list
 * - HOSTILES ("Host"): affects hostile mobs (Enemy), projectiles, and PrimedTnt (blocks & passive mobs unaffected)
 */
public enum TargetFilterMode {
    ALL("all"),
    WHITELIST("whitelist"),
    BLACKLIST("blacklist"),
    HOSTILES("hostiles");

    private final String serializedName;

    TargetFilterMode(String serializedName) {
        this.serializedName = serializedName;
    }

    public String getSerializedName() {
        return serializedName;
    }

    public TargetFilterMode next() {
        TargetFilterMode[] vals = values();
        return vals[(ordinal() + 1) % vals.length];
    }

    public static TargetFilterMode byName(String name) {
        for (TargetFilterMode m : values()) {
            if (m.serializedName.equalsIgnoreCase(name)) {
                return m;
            }
        }
        return ALL;
    }
}
