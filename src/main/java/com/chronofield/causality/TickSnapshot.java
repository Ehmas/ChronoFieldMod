package com.chronofield.causality;

import java.util.ArrayList;
import java.util.List;

/**
 * Single tick slice stored inside the circular Delta-RingBuffer.
 */
public final class TickSnapshot {
    private long gameTime;
    private final List<BlockDelta> blockDeltas = new ArrayList<>();
    private final List<EntityFrame> entityFrames = new ArrayList<>();
    private final List<WorldEventDelta> worldEvents = new ArrayList<>();
    private final List<ItemMerge> itemMerges = new ArrayList<>(0);
    private int estimatedBytes = 64;

    public TickSnapshot(long gameTime) {
        this.gameTime = gameTime;
    }

    public long gameTime() {
        return gameTime;
    }

    public void setGameTime(long gameTime) {
        this.gameTime = gameTime;
    }

    public void addBlockDelta(BlockDelta delta) {
        blockDeltas.add(delta);
        estimatedBytes += delta.estimatedBytes();
    }

    public void addEntityFrame(EntityFrame frame) {
        entityFrames.add(frame);
        estimatedBytes += frame.estimatedBytes();
    }

    public void addWorldEvent(WorldEventDelta event) {
        worldEvents.add(event);
        estimatedBytes += event.estimatedBytes();
    }

    public void addItemMerge(ItemMerge merge) {
        itemMerges.add(merge);
        estimatedBytes += 48;
    }

    public List<ItemMerge> itemMerges() {
        return itemMerges;
    }

    public List<BlockDelta> blockDeltas() {
        return blockDeltas;
    }

    public List<EntityFrame> entityFrames() {
        return entityFrames;
    }

    public List<WorldEventDelta> worldEvents() {
        return worldEvents;
    }

    public int estimatedBytes() {
        return estimatedBytes;
    }

    public boolean isEmpty() {
        return blockDeltas.isEmpty() && entityFrames.isEmpty() && worldEvents.isEmpty() && itemMerges.isEmpty();
    }
}
