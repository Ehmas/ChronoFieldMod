package com.chronofield.feature;

import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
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
 * Brings Chronophages to anchored fields that run on Temporal Flux, every {@link #CHECK_INTERVAL} ticks
 * with a small chance that grows with each Rewind used there since the last one came. Only while a
 * survival or adventure player is near the field: a creative player never meets one.
 */
public final class ChronophageSpawner {
    public static final int CHECK_INTERVAL = 600;
    static final double BASE_CHANCE = 0.03;
    static final double CHANCE_PER_REWIND = 0.12;
    private static final int MAX_NEAR_FIELD = 3;
    private static final double PLAYER_RANGE = 16.0;
    private static final int SPAWN_TRIES = 10;

    private ChronophageSpawner() {}

    public static double chance(int rewinds) {
        return BASE_CHANCE + CHANCE_PER_REWIND * rewinds;
    }

    public static void tick(ServerLevel level) {
        if (level.getGameTime() % CHECK_INTERVAL != 0L) return;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return;
        if (level.getDifficulty() == Difficulty.PEACEFUL || !level.getGameRules().get(GameRules.SPAWN_MONSTERS)) return;
        for (ChronoField field : manager.getAllFields()) {
            if (level.getRandom().nextDouble() >= chance(field.getRewindsSinceChronophage())) continue;
            trySpawnFor(level, field);
        }
    }

    /** @return the Chronophage that came, or null if the field does not call one now */
    @Nullable
    public static ChronophageEntity trySpawnFor(ServerLevel level, ChronoField field) {
        BlockPos anchor = field.getAnchorPos();
        if (anchor == null || field.isTemporary() || field.isCreativeMode() || !field.isOperational()) return null;
        Vec3 center = field.getCenter();
        ServerPlayer near = survivalPlayerNear(level, center, field.getRadius() + PLAYER_RANGE);
        if (near == null) return null;
        if (level.getEntitiesOfClass(ChronophageEntity.class, field.getBoundingBox().inflate(PLAYER_RANGE)).size() >= MAX_NEAR_FIELD) {
            return null;
        }
        BlockPos at = findSpot(level, anchor, Math.min(field.getRadius(), 8.0), near, level.getRandom());
        if (at == null) return null;
        ChronophageEntity mob = ModRegistry.CHRONOPHAGE_ENTITY.create(level, EntitySpawnReason.EVENT);
        if (mob == null) return null;
        mob.snapTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, level.getRandom().nextFloat() * 360.0f, 0.0f);
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(at), EntitySpawnReason.EVENT, null);
        mob.setAnchor(anchor);
        level.addFreshEntity(mob);
        field.resetRewindsSinceChronophage();
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, mob.getX(), mob.getY() + 0.3, mob.getZ(), 20, 0.3, 0.3, 0.3, 0.05);
        level.playSound(null, at, SoundEvents.ENDERMITE_AMBIENT, SoundSource.HOSTILE, 1.0f, 0.6f);
        return mob;
    }

    @Nullable
    private static ServerPlayer survivalPlayerNear(ServerLevel level, Vec3 center, double range) {
        for (ServerPlayer player : level.players()) {
            if (!player.isCreative() && !player.isSpectator() && player.distanceToSqr(center) <= range * range) return player;
        }
        return null;
    }

    /** Open floor around the anchor, at least four blocks from the player. */
    @Nullable
    private static BlockPos findSpot(ServerLevel level, BlockPos anchor, double radius, ServerPlayer player, RandomSource random) {
        for (int i = 0; i < SPAWN_TRIES; i++) {
            int x = anchor.getX() + (int) Math.round((random.nextDouble() * 2.0 - 1.0) * radius);
            int z = anchor.getZ() + (int) Math.round((random.nextDouble() * 2.0 - 1.0) * radius);
            for (int y = anchor.getY() + 3; y >= anchor.getY() - 3; y--) {
                BlockPos pos = new BlockPos(x, y, z);
                if (!level.isLoaded(pos)) break;
                if (level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP)
                        && level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                        && level.getBlockState(pos.above()).getCollisionShape(level, pos.above()).isEmpty()
                        && level.getFluidState(pos).isEmpty()) {
                    if (player.distanceToSqr(Vec3.atBottomCenterOf(pos)) >= 16.0) return pos;
                    break;
                }
            }
        }
        return null;
    }
}
