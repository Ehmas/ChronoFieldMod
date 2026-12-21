package com.chronofield.feature;

import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TimeMode;
import com.chronofield.entity.ChronophageEntity;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Rarely summons an Enderman-scale Chronophage to survival Chrono Anchors that distort time
 * (Stasis, Slow-Motion, Acceleration, Rewind, Loop, or Anomaly). Normal 1.0x Dilation Anchors
 * never accumulate stress or summon Chronophages.
 */
public final class ChronophageSpawner {
    public static final int CHECK_INTERVAL = 800;
    static final double BASE_CHANCE = 0.01;
    static final double CHANCE_PER_REWIND = 0.06;
    private static final int MAX_NEAR_FIELD = 1;
    private static final double PLAYER_RANGE = 16.0;

    private ChronophageSpawner() {}

    /** Monotonic chance helper keyed by rewind count. */
    public static double chance(int rewinds) {
        return BASE_CHANCE + CHANCE_PER_REWIND * Math.max(0, rewinds);
    }

    /** Returns false for safe 1.0x Dilation fields; true for any mode that distorts time. */
    public static boolean isTimeDistorted(ChronoField field) {
        if (field.getMode() == TimeMode.DILATION
                && Math.abs(field.getEffectiveTimeScale() - 1.0) <= 0.02
                && Math.abs(field.getConfiguredTimeScale() - 1.0) <= 0.02) {
            return false;
        }
        return true;
    }

    /** Rare spawn probability weighted by accumulated temporal stress and rewind count. */
    public static double spawnChance(ChronoField field) {
        if (!isTimeDistorted(field)) return 0.0;
        double stress = field.getTemporalStress();
        int rewinds = field.getRewindsSinceChronophage();
        if (stress < 8.0 && rewinds <= 0) return 0.0;
        double normalized = Math.max(0.0, Math.min(1.0, (stress - 8.0) / 92.0));
        return Math.min(0.38, 0.04 + 0.18 * normalized + 0.06 * rewinds);
    }

    public static void tick(ServerLevel level) {
        if (level.getGameTime() % CHECK_INTERVAL != 0L) return;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return;
        if (level.getDifficulty() == Difficulty.PEACEFUL || !level.getGameRules().get(GameRules.SPAWN_MONSTERS)) return;
        for (ChronoField field : manager.getAllFields()) {
            double c = spawnChance(field);
            if (c <= 0.0 || level.getRandom().nextDouble() >= c) continue;
            trySpawnFor(level, field);
        }
    }

    /** @return the Chronophage that came, or null if the field does not call one now */
    @Nullable
    public static ChronophageEntity trySpawnFor(ServerLevel level, ChronoField field) {
        BlockPos anchor = field.getAnchorPos();
        if (anchor == null || field.isTemporary() || field.isCreativeMode() || field.isStructurePowered() || !field.isOperational()) return null;
        if (!isTimeDistorted(field)) return null;
        Vec3 center = field.getCenter();
        ServerPlayer near = survivalPlayerNear(level, center, field.getRadius() + PLAYER_RANGE);
        if (near == null) return null;
        if (level.getEntitiesOfClass(ChronophageEntity.class, field.getBoundingBox().inflate(PLAYER_RANGE)).size() >= MAX_NEAR_FIELD) {
            return null;
        }
        // Spawn strictly inside the Anchor field so the Chronophage arrives active rather than immediately frozen.
        BlockPos at = findTallSpotInside(level, field, near);
        if (at == null) return null;

        ChronophageEntity mob = ModRegistry.CHRONOPHAGE_ENTITY.create(level, EntitySpawnReason.EVENT);
        if (mob == null) return null;
        mob.snapTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, level.getRandom().nextFloat() * 360.0f, 0.0f);
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(at), EntitySpawnReason.EVENT, null);
        mob.setAnchor(anchor);
        mob.setBoundFieldId(field.getId());
        level.addFreshEntity(mob);
        field.resetRewindsSinceChronophage();
        field.resetTemporalStress();
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, mob.getX(), mob.getY() + 1.4, mob.getZ(), 32, 0.4, 1.1, 0.4, 0.06);
        level.playSound(null, at, SoundEvents.ENDERMAN_STARE, SoundSource.HOSTILE, 0.9f, 0.5f);
        return mob;
    }

    @Nullable
    private static ServerPlayer survivalPlayerNear(ServerLevel level, Vec3 center, double range) {
        for (ServerPlayer player : level.players()) {
            if (!player.isCreative() && !player.isSpectator() && player.distanceToSqr(center) <= range * range) return player;
        }
        return null;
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

        // Pass 2: deterministic scan for small fields (radius <= 5.5) so tight anchors still find valid spots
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

    /** Open floor with 3-block vertical headroom for the Enderman-scale Chronophage. */
    @Nullable
    public static BlockPos findTallSpot(ServerLevel level, BlockPos center, double radius, @Nullable ServerPlayer avoidPlayer) {
        return findTallSpot(level, center, radius, avoidPlayer, 20);
    }

    @Nullable
    private static BlockPos findTallSpot(ServerLevel level, BlockPos center, double radius, @Nullable ServerPlayer avoidPlayer, int tries) {
        RandomSource random = level.getRandom();
        for (int i = 0; i < tries; i++) {
            int x = center.getX() + (int) Math.round((random.nextDouble() * 2.0 - 1.0) * radius);
            int z = center.getZ() + (int) Math.round((random.nextDouble() * 2.0 - 1.0) * radius);
            for (int y = center.getY() + 3; y >= center.getY() - 3; y--) {
                BlockPos pos = new BlockPos(x, y, z);
                if (!level.isLoaded(pos)) break;
                if (hasTallClearance(level, pos)) {
                    if (avoidPlayer == null || avoidPlayer.distanceToSqr(Vec3.atBottomCenterOf(pos)) >= 16.0) {
                        return pos;
                    }
                    break;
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
