package com.chronofield.core;

import net.minecraft.core.BlockPos;

/**
 * The box an Era Shifter swaps: {@code radius} blocks around it, {@code height} layers from {@code offset}
 * above it. Positions are numbered layer by layer from the bottom, which is also the sweep order.
 */
public record EraRegion(int radius, int height, int offset) {
    public static final int MIN_RADIUS = 1;
    public static final int MAX_RADIUS = 16;
    public static final int MIN_HEIGHT = 1;
    public static final int MAX_HEIGHT = 32;
    public static final int MAX_OFFSET = 16;
    public static final EraRegion DEFAULT = new EraRegion(4, 8, 0);

    public EraRegion {
        radius = Math.clamp(radius, MIN_RADIUS, MAX_RADIUS);
        height = Math.clamp(height, MIN_HEIGHT, MAX_HEIGHT);
        offset = Math.clamp(offset, -MAX_OFFSET, MAX_OFFSET);
    }

    public EraRegion limited(int maxRadius, int maxHeight) {
        return new EraRegion(Math.min(radius, maxRadius), Math.min(height, maxHeight), offset);
    }

    public int width() {
        return radius * 2 + 1;
    }

    public int layerArea() {
        return width() * width();
    }

    public int volume() {
        return layerArea() * height;
    }

    public BlockPos.MutableBlockPos position(BlockPos center, int index, BlockPos.MutableBlockPos result) {
        int width = width();
        return result.set(center.getX() - radius + index % width,
                center.getY() + offset + index / (width * width),
                center.getZ() - radius + index / width % width);
    }

    /** The number of a position, or -1 outside the box. */
    public int index(BlockPos center, BlockPos pos) {
        int x = pos.getX() - center.getX() + radius;
        int y = pos.getY() - center.getY() - offset;
        int z = pos.getZ() - center.getZ() + radius;
        if (x < 0 || x >= width() || y < 0 || y >= height || z < 0 || z >= width()) return -1;
        return (y * width() + z) * width() + x;
    }

    public boolean intersects(BlockPos center, EraRegion other, BlockPos otherCenter) {
        int reach = radius + other.radius;
        int bottom = center.getY() + offset;
        int otherBottom = otherCenter.getY() + other.offset;
        return Math.abs(center.getX() - otherCenter.getX()) <= reach
                && Math.abs(center.getZ() - otherCenter.getZ()) <= reach
                && bottom < otherBottom + other.height && otherBottom < bottom + height;
    }
}
