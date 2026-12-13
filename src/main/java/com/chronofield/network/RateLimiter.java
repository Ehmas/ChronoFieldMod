package com.chronofield.network;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** At most {@code limit} requests per player within one window of ticks. */
public final class RateLimiter {
    private record Window(long start, int used) {}

    private final int limit;
    private final int windowTicks;
    private final Map<UUID, Window> windows = new HashMap<>();

    public RateLimiter(int limit, int windowTicks) {
        this.limit = limit;
        this.windowTicks = windowTicks;
    }

    public boolean allow(UUID player, long tick) {
        Window window = windows.get(player);
        if (window == null || tick - window.start() >= windowTicks || tick < window.start()) {
            window = new Window(tick, 0);
        }
        if (window.used() >= limit) return false;
        windows.put(player, new Window(window.start(), window.used() + 1));
        return true;
    }

    public void forget(UUID player) {
        windows.remove(player);
    }

    public void clear() {
        windows.clear();
    }
}
