package com.chronofield.feature;

import com.chronofield.core.ChronoField;
import com.chronofield.core.TimeMode;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Shared placement and time-distortion helpers for Chronophages.
 * Chronophages never spawn standalone at Chrono Anchors; they only emerge from
 * Temporal Rifts opened by {@link TemporalRiftSpawner}.
 */
public final class ChronophageSpawner {
    private ChronophageSpawner() {}

    /** Returns false for safe 1.0x Dilation fields; true for any mode that distorts time. */
    public static boolean isTimeDistorted(ChronoField field) {
        if (field.getMode() == TimeMode.DILATION
                && Math.abs(field.getEffectiveTimeScale() - 1.0) <= 0.02
                && Math.abs(field.getConfiguredTimeScale() - 1.0) <= 0.02) {
            return false;
        }
        if (field.getMode() == TimeMode.PULSE
                && Math.abs(field.getPulseScaleA() - 1.0) <= 0.02
                && Math.abs(field.getPulseScaleB() - 1.0) <= 0.02) {
            return false;
        }
        return true;
    }

    /** Open floor with 3-block vertical headroom strictly inside {@code field}. */
    @Nullable
    public static BlockPos findTallSpotInside(ServerLevel level, ChronoField field, @Nullable ServerPlayer avoidPlayer) {
        Vec3 center = field.getCenter();
        BlockPos centerPos = BlockPos.containing(center);
        double maxR = Math.min(field.getRadius(), 10.0);
        RandomSource random = level.getRandom();
        var box = field.getBoundingBox();
        int minY = Math.max(level.getMinY() + 1, (int) Math.floor(Math.max(box.minY, center.y - 3.0)));
        int maxY = Math.min(level.getMaxY() - 3, (int) Math.ceil(Math.min(box.maxY, center.y + 3.0)));

        // Pass 1: random probes strictly inside the field bounds
        for (int i = 0; i < 32; i++) {
            int x = centerPos.getX() + (int) Math.round((random.nextDouble() * 2.0 - 1.0) * maxR);
            int z = centerPos.getZ() + (int) Math.round((random.nextDouble() * 2.0 - 1.0) * maxR);
            for (int y = maxY; y >= minY; y--) {
                BlockPos pos = new BlockPos(x, y, z);
                if (!level.isLoaded(pos)) break;
                if (!field.contains(pos.getX() + 0.5, pos.getY() + 1.45, pos.getZ() + 0.5)) continue;
                if (hasTallClearance(level, pos)) {
                    if (avoidPlayer == null || avoidPlayer.distanceToSqr(Vec3.atBottomCenterOf(pos)) >= 16.0) {
                        return pos;
                    }
                    break;
                }
            }
        }

        // Pass 2: deterministic scan for small fields (radius <= 5.5) so tight rifts still find valid spots
        if (field.getRadius() <= 5.5) {
            int scanR = (int) Math.ceil(field.getRadius());
            for (int dx = -scanR; dx <= scanR; dx++) {
                for (int dz = -scanR; dz <= scanR; dz++) {
                    int x = centerPos.getX() + dx;
                    int z = centerPos.getZ() + dz;
                    for (int y = maxY; y >= minY; y--) {
                        BlockPos pos = new BlockPos(x, y, z);
                        if (!level.isLoaded(pos)) break;
                        if (!field.contains(pos.getX() + 0.5, pos.getY() + 1.45, pos.getZ() + 0.5)) continue;
                        if (hasTallClearance(level, pos)) {
                            if (avoidPlayer == null || avoidPlayer.distanceToSqr(Vec3.atBottomCenterOf(pos)) >= 16.0) {
                                return pos;
                            }
                            break;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static boolean hasTallClearance(ServerLevel level, BlockPos pos) {
        if (!level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)) return false;
        BlockPos p1 = pos.above();
        BlockPos p2 = pos.above(2);
        if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()) return false;
        if (!level.getBlockState(p1).getCollisionShape(level, p1).isEmpty()) return false;
        if (!level.getBlockState(p2).getCollisionShape(level, p2).isEmpty()) return false;
        if (!level.getFluidState(pos).isEmpty() || !level.getFluidState(p1).isEmpty() || !level.getFluidState(p2).isEmpty()) {
            return false;
        }
        return level.noCollision(ModRegistry.CHRONOPHAGE_ENTITY.getSpawnAABB(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5));
    }
}
