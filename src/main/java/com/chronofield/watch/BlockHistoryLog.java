package com.chronofield.watch;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What happened to blocks lately, for the Chrono Lens: who broke or placed them, and which ones an explosion
 * took. Kept in memory only, bounded, oldest positions forgotten first.
 */
public final class BlockHistoryLog {
    public enum Kind { BROKEN, PLACED, EXPLODED }

    public record Entry(Kind kind, Block block, @Nullable String actor, long gameTime) {}

    /** Positions remembered per dimension. */
    static final int MAX_POSITIONS = 16384;
    /** Events remembered per position. */
    static final int PER_POSITION = 4;
    /** Positions logged per explosion. */
    private static final int MAX_PER_EXPLOSION = 512;

    private static final Map<ResourceKey<Level>, LinkedHashMap<Long, ArrayDeque<Entry>>> LOGS = new HashMap<>();

    private BlockHistoryLog() {}

    public static void onBroken(ServerLevel level, BlockPos pos, BlockState state, @Nullable String actor) {
        if (!state.isAir()) record(level, pos, new Entry(Kind.BROKEN, state.getBlock(), actor, level.getGameTime()));
    }

    public static void onPlaced(ServerLevel level, BlockPos pos, BlockState state, @Nullable String actor) {
        if (!state.isAir()) record(level, pos, new Entry(Kind.PLACED, state.getBlock(), actor, level.getGameTime()));
    }

    public static void onExplosion(ServerLevel level, List<BlockPos> blocks) {
        long now = level.getGameTime();
        int logged = 0;
        for (BlockPos pos : blocks) {
            if (logged >= MAX_PER_EXPLOSION) break;
            BlockState state = level.getBlockState(pos);
            if (state.isAir()) continue;
            record(level, pos, new Entry(Kind.EXPLODED, state.getBlock(), null, now));
            logged++;
        }
    }

    /** Newest first. */
    public static List<Entry> history(ServerLevel level, BlockPos pos) {
        LinkedHashMap<Long, ArrayDeque<Entry>> log = LOGS.get(level.dimension());
        ArrayDeque<Entry> entries = log != null ? log.get(pos.asLong()) : null;
        if (entries == null) return Collections.emptyList();
        return List.copyOf(entries);
    }

    static int size(ServerLevel level) {
        LinkedHashMap<Long, ArrayDeque<Entry>> log = LOGS.get(level.dimension());
        return log != null ? log.size() : 0;
    }

    private static void record(ServerLevel level, BlockPos pos, Entry entry) {
        LinkedHashMap<Long, ArrayDeque<Entry>> log = LOGS.computeIfAbsent(level.dimension(), k -> newLog());
        long key = pos.asLong();
        ArrayDeque<Entry> entries = log.remove(key); // re-insert so busy positions are kept longest
        if (entries == null) entries = new ArrayDeque<>(PER_POSITION);
        entries.addFirst(entry);
        while (entries.size() > PER_POSITION) entries.removeLast();
        log.put(key, entries);
    }

    private static LinkedHashMap<Long, ArrayDeque<Entry>> newLog() {
        return new LinkedHashMap<>(256) {
            @Override
            protected boolean removeEldestEntry(java.util.Map.Entry<Long, ArrayDeque<BlockHistoryLog.Entry>> eldest) {
                return size() > MAX_POSITIONS;
            }
        };
    }

    public static void clear() {
        LOGS.clear();
    }
}
