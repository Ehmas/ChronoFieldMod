package com.chronofield.core;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Spatial Partitioning Index (ChunkFieldIndex):
 * Maps each ChunkPos (packed as long) to the small list of ChronoFields intersecting that chunk.
 * - O(1) null check when a chunk contains no ChronoFields -> near-zero overhead across the rest of the world!
 * - Also supports chunk-unload safety: if any chunk overlapping a field is unloaded, the field is paused safely.
 */
public final class ChunkFieldIndex {
    private record ChunkBounds(int minCx, int maxCx, int minCz, int maxCz) {}

    private final Long2ObjectOpenHashMap<List<ChronoField>> chunkMap = new Long2ObjectOpenHashMap<>();
    private final Map<String, LongOpenHashSet> fieldChunks = new HashMap<>();
    private final Map<String, ChunkBounds> fieldBounds = new HashMap<>();

    public void rebuild(Collection<ChronoField> fields) {
        chunkMap.clear();
        fieldChunks.clear();
        fieldBounds.clear();
        for (ChronoField field : fields) {
            indexField(field);
        }
    }

    public boolean indexField(ChronoField field) {
        AABB box = field.getBoundingBox();
        int minCx = Mth.floor(box.minX) >> 4;
        int maxCx = Math.max(minCx, Mth.floor(Math.nextDown(box.maxX)) >> 4);
        int minCz = Mth.floor(box.minZ) >> 4;
        int maxCz = Math.max(minCz, Mth.floor(Math.nextDown(box.maxZ)) >> 4);

        ChunkBounds prev = fieldBounds.get(field.getId());
        if (prev != null && prev.minCx == minCx && prev.maxCx == maxCx && prev.minCz == minCz && prev.maxCz == maxCz) {
            return false;
        }

        removeField(field);
        LongOpenHashSet chunks = new LongOpenHashSet();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                long key = ChunkPos.pack(cx, cz);
                chunks.add(key);
                chunkMap.computeIfAbsent(key, k -> new ArrayList<>(2)).add(field);
            }
        }
        fieldChunks.put(field.getId(), chunks);
        fieldBounds.put(field.getId(), new ChunkBounds(minCx, maxCx, minCz, maxCz));
        return true;
    }

    public void removeField(ChronoField field) {
        fieldBounds.remove(field.getId());
        LongOpenHashSet chunks = fieldChunks.remove(field.getId());
        if (chunks != null) {
            chunks.forEach((long key) -> {
                List<ChronoField> list = chunkMap.get(key);
                if (list != null) {
                    list.remove(field);
                    if (list.isEmpty()) {
                        chunkMap.remove(key);
                    }
                }
            });
            return;
        }
        // Fallback linear cleanup if bounding box changed before removeField was called
        var it = chunkMap.long2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            var entry = it.next();
            entry.getValue().remove(field);
            if (entry.getValue().isEmpty()) {
                it.remove();
            }
        }
    }

    /**
     * O(1) fast check whether a chunk has any ChronoField touching it.
     */
    public boolean hasFieldsInChunk(int chunkX, int chunkZ) {
        return chunkMap.containsKey(ChunkPos.pack(chunkX, chunkZ));
    }

    /**
     * Returns raw list of candidate fields in the chunk, or null if none (zero allocation fast path).
     */
    @Nullable
    public List<ChronoField> getFieldsInChunk(int chunkX, int chunkZ) {
        return chunkMap.get(ChunkPos.pack(chunkX, chunkZ));
    }

    @Nullable
    public List<ChronoField> getFieldsAtChunkOf(BlockPos pos) {
        return chunkMap.get(ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4));
    }

    @Nullable
    public List<ChronoField> getFieldsAtChunkOf(double x, double z) {
        return chunkMap.get(ChunkPos.pack(Mth.floor(x) >> 4, Mth.floor(z) >> 4));
    }

    /**
     * Returns all operational fields containing the exact (x, y, z) point.
     */
    public List<ChronoField> queryPoint(double x, double y, double z) {
        List<ChronoField> candidates = getFieldsAtChunkOf(x, z);
        if (candidates == null || candidates.isEmpty()) {
            return Collections.emptyList();
        }
        List<ChronoField> hits = null;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (f.isOperational() && f.contains(x, y, z)) {
                if (hits == null) hits = new ArrayList<>(2);
                hits.add(f);
            }
        }
        return hits == null ? Collections.emptyList() : hits;
    }

    /**
     * Verifies all chunks intersecting the field are currently loaded on the server.
     * Prevents partial rewind or corrupted structures across chunk load boundaries.
     */
    public boolean areAllFieldChunksLoaded(ServerLevel level, ChronoField field) {
        AABB box = field.getBoundingBox();
        int minCx = Mth.floor(box.minX) >> 4;
        int maxCx = Math.max(minCx, Mth.floor(Math.nextDown(box.maxX)) >> 4);
        int minCz = Mth.floor(box.minZ) >> 4;
        int maxCz = Math.max(minCz, Mth.floor(Math.nextDown(box.maxZ)) >> 4);

        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!level.hasChunk(cx, cz)) {
                    return false;
                }
            }
        }
        return true;
    }

    public void clear() {
        chunkMap.clear();
        fieldChunks.clear();
    }
}
