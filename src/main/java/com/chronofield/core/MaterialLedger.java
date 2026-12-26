package com.chronofield.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Counted materials that can never go below zero. */
public final class MaterialLedger<K> {
    private final Map<K, Integer> counts = new LinkedHashMap<>();

    public int count(K key) {
        return counts.getOrDefault(key, 0);
    }

    public void add(K key, int amount) {
        if (amount > 0) counts.merge(key, amount, Integer::sum);
    }

    /** Takes in {@code gain} and pays {@code cost} at once; changes nothing and returns false if it cannot pay. */
    public boolean trade(Map<K, Integer> gain, Map<K, Integer> cost) {
        for (Map.Entry<K, Integer> entry : cost.entrySet()) {
            int amount = entry.getValue();
            if (amount <= 0) continue;
            if (count(entry.getKey()) + gain.getOrDefault(entry.getKey(), 0) < amount) return false;
        }
        gain.forEach(this::add);
        cost.forEach((key, amount) -> {
            if (amount <= 0) return;
            counts.merge(key, -amount, (have, taken) -> have + taken == 0 ? null : have + taken);
        });
        return true;
    }

    public Map<K, Integer> entries() {
        return Collections.unmodifiableMap(counts);
    }

    public boolean isEmpty() {
        return counts.isEmpty();
    }

    public void clear() {
        counts.clear();
    }

    /**
     * Plans a series of trades: keeps the running {@code balance} of one more trade and raises {@code needed}
     * to what has to be in the ledger beforehand so that none of them fails.
     */
    public static <K> void plan(Map<K, Integer> balance, Map<K, Integer> needed,
                                Map<K, Integer> gain, Map<K, Integer> cost) {
        gain.forEach((key, amount) -> balance.merge(key, amount, Integer::sum));
        cost.forEach((key, amount) -> {
            int now = balance.merge(key, -amount, Integer::sum);
            if (now < 0) needed.merge(key, -now, Math::max);
        });
    }
}
