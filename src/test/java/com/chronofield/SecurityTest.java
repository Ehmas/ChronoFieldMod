package com.chronofield;

import com.chronofield.core.AnchorAccess;
import com.chronofield.network.RateLimiter;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SecurityTest {

    @Test
    void onlyOwnerAndOperatorsConfigureAnAnchor() {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        assertTrue(AnchorAccess.mayConfigure(owner, owner, false, true));
        assertFalse(AnchorAccess.mayConfigure(owner, other, false, true));
        assertTrue(AnchorAccess.mayConfigure(owner, other, true, true));
        assertTrue(AnchorAccess.mayConfigure(null, other, false, true));
        assertTrue(AnchorAccess.mayConfigure(owner, other, false, false));
    }

    @Test
    void floodsAreCutOff() {
        RateLimiter limiter = new RateLimiter(3, 20);
        UUID player = UUID.randomUUID();
        for (int i = 0; i < 3; i++) assertTrue(limiter.allow(player, 100));
        assertFalse(limiter.allow(player, 119));
        assertTrue(limiter.allow(UUID.randomUUID(), 119));
        assertTrue(limiter.allow(player, 120));
        assertTrue(limiter.allow(player, 5), "a restarted server counts from zero again");
        for (int i = 0; i < 2; i++) assertTrue(limiter.allow(player, 5));
        assertFalse(limiter.allow(player, 5));
        limiter.forget(player);
        assertTrue(limiter.allow(player, 5), "forgetting a disconnected player resets their window");
    }
}
