package com.chronofield.core;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** Who may change an anchor's settings. */
public final class AnchorAccess {
    private AnchorAccess() {}

    /** Anchors without a known owner (placed before owners were stored, or by commands) are open to all. */
    public static boolean mayConfigure(@Nullable UUID owner, UUID player, boolean operator, boolean ownerOnly) {
        return !ownerOnly || owner == null || owner.equals(player) || operator;
    }
}
