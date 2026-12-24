package com.chronofield.feature;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.FieldShape;
import com.chronofield.core.TimeMode;
import com.chronofield.entity.ChronophageEntity;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Survival-only chaotic Temporal Rift ({@link TimeMode#ANOMALY}) event spawner, closer, and read-only forecaster.
 * Chronophages only emerge when a Temporal Rift opens over a distorted Anchor field.
 * Never spawns in creative-only worlds or for creative fields.
 * Collapsing a Rift with a Phase Caliper drops Amethyst Shards, Echo Shards, and a ChronoField Enchanted Book.
 */
public final class TemporalRiftSpawner {
    public static final double BASE_SPAWN_CHANCE = 0.04;
    public static final double REWIND_STRESS_BONUS = 0.08;
    public static final double PLAYER_RANGE = 24.0;

    public static final byte REASON_ELIGIBLE = 0;
    public static final byte REASON_RIFT_ACTIVE = 1;
    public static final byte REASON_DISABLED = 2;
    public static final byte REASON_PEACEFUL_OR_NO_SPAWN = 3;
    public static final byte REASON_CAP_REACHED = 4;
    public static final byte REASON_INACTIVE = 5;
    public static final byte REASON_SAFE_FIELD = 6;
    public static final byte REASON_STABLE_TIME = 7;
    public static final byte REASON_NO_SURVIVAL_PLAYER = 8;

    public record RiftForecast(
            byte reason,
            float chancePerCheck,
            int rewindStacks,
            int checkIntervalTicks,
            int ticksUntilCheck
    ) {
        public static final RiftForecast NONE = new RiftForecast(REASON_INACTIVE, 0.0f, 0, 1200, 1200);
    }

    private static final List<ResourceKey<Enchantment>> REWARD_BOOKS = List.of(
            ModEnchantments.TEMPORAL_WARD,
            ModEnchantments.TIME_SIPHON,
            ModEnchantments.CHRONO_GUARD,
            ModEnchantments.TIME_DEBT,
            ModEnchantments.PARADOX
    );

    private TemporalRiftSpawner() {}

    public static int checkIntervalTicks() {
        return Math.max(200, ChronoFieldConfig.get().riftCheckIntervalTicks);
    }

    /** Exact eligibility check matching {@link #tick(ServerLevel)}. */
    public static boolean isFieldEligibleForRift(ChronoField field) {
        return !field.isTemporary()
                && !field.isCreativeMode()
                && !field.isStructurePowered()
                && field.isOperational()
                && !field.isSuppressedByRift()
                && field.getMode() != TimeMode.ANOMALY
                && ChronophageSpawner.isTimeDistorted(field);
    }

    public static double computeRiftChance(boolean eligible, int rewindsSinceChronophage) {
        if (!eligible) return 0.0;
        return Math.min(1.0, BASE_SPAWN_CHANCE + REWIND_STRESS_BONUS * Math.max(0, rewindsSinceChronophage));
    }

    public static double riftChance(ChronoField field) {
        return computeRiftChance(isFieldEligibleForRift(field), field.getRewindsSinceChronophage());
    }

    public static int ticksUntilNextCheck(long gameTime, int intervalTicks) {
        if (intervalTicks <= 0) return 0;
        long mod = Math.floorMod(gameTime, intervalTicks);
        int rem = (int) (intervalTicks - mod);
        return rem <= 0 ? intervalTicks : rem;
    }

    /** Expected wait time (in ticks) under a geometric distribution of opening checks. */
    public static long estimateExpectedTicks(double chancePerCheck, int intervalTicks, int ticksUntilNextCheck) {
        if (chancePerCheck <= 0.0 || intervalTicks <= 0) return -1L;
        double clampedP = Math.min(1.0, chancePerCheck);
        return Math.round(ticksUntilNextCheck + (1.0 / clampedP - 1.0) * intervalTicks);
    }

    /** Read-only forecast describing whether and with what probability a Rift can open on {@code field}. */
    public static RiftForecast evaluateForecast(ServerLevel level, ChronoField field, int activeRifts) {
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        int interval = checkIntervalTicks();
        int ticksUntil = ticksUntilNextCheck(level.getGameTime(), interval);
        int rewinds = field.getRewindsSinceChronophage();

        if (field.isSuppressedByRift()) {
            return new RiftForecast(REASON_RIFT_ACTIVE, 0.0f, rewinds, interval, ticksUntil);
        }
        if (!cfg.enableTemporalRifts || cfg.maxRiftsPerDimension <= 0) {
            return new RiftForecast(REASON_DISABLED, 0.0f, rewinds, interval, ticksUntil);
        }
        if (level.getDifficulty() == Difficulty.PEACEFUL || !level.getGameRules().get(GameRules.SPAWN_MONSTERS)) {
            return new RiftForecast(REASON_PEACEFUL_OR_NO_SPAWN, 0.0f, rewinds, interval, ticksUntil);
        }
        if (field.isCreativeMode() || field.isStructurePowered() || field.isTemporary()) {
            return new RiftForecast(REASON_SAFE_FIELD, 0.0f, rewinds, interval, ticksUntil);
        }
        if (!field.isOperational()) {
            return new RiftForecast(REASON_INACTIVE, 0.0f, rewinds, interval, ticksUntil);
        }
        if (field.getMode() == TimeMode.ANOMALY || !ChronophageSpawner.isTimeDistorted(field)) {
            return new RiftForecast(REASON_STABLE_TIME, 0.0f, rewinds, interval, ticksUntil);
        }
        if (activeRifts >= cfg.maxRiftsPerDimension) {
            return new RiftForecast(REASON_CAP_REACHED, 0.0f, rewinds, interval, ticksUntil);
        }
        if (survivalPlayerNear(level, field.getCenter(), field.getRadius() + PLAYER_RANGE) == null) {
            return new RiftForecast(REASON_NO_SURVIVAL_PLAYER, 0.0f, rewinds, interval, ticksUntil);
        }
        float chance = (float) computeRiftChance(true, rewinds);
        return new RiftForecast(REASON_ELIGIBLE, chance, rewinds, interval, ticksUntil);
    }

    public static void tick(ServerLevel level) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return;
        long gameTime = level.getGameTime();

        // Ambient chaotic particles inside active Temporal Rifts (every 4 ticks when players are nearby)
        if (gameTime % 4L == 0L && !level.players().isEmpty()) {
            for (ChronoField field : manager.getAllFields()) {
                if (field.getMode() != TimeMode.ANOMALY || !field.isOperational()) continue;
                emitRiftParticles(level, field);
            }
        }

        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        if (!cfg.enableTemporalRifts) return;
        if (gameTime % checkIntervalTicks() != 0L) return;
        if (level.getDifficulty() == Difficulty.PEACEFUL || !level.getGameRules().get(GameRules.SPAWN_MONSTERS)) return;

        int activeRifts = 0;
        for (ChronoField field : manager.getAllFields()) {
            if (field.getMode() == TimeMode.ANOMALY) activeRifts++;
        }
        if (activeRifts >= cfg.maxRiftsPerDimension) return;

        for (ChronoField field : manager.getAllFields()) {
            if (!isFieldEligibleForRift(field)) {
                continue;
            }
            ServerPlayer near = survivalPlayerNear(level, field.getCenter(), field.getRadius() + PLAYER_RANGE);
            if (near == null) continue;
            double chance = computeRiftChance(true, field.getRewindsSinceChronophage());
            if (level.getRandom().nextDouble() < chance) {
                double riftBaseRadius = Math.max(4.0, Math.min(8.0, field.getRadius() - 1.5));
                Vec3 riftCenter = pickRiftCenterInside(field, level.getRandom());
                openRift(level, riftCenter, riftBaseRadius, cfg.riftDurationTicks, field);
                break;
            }
        }
    }

    /** Picks a random center point strictly inside the given Anchor field (sphere or box). */
    public static Vec3 pickRiftCenterInside(ChronoField anchorField, RandomSource random) {
        Vec3 c = anchorField.getCenter();
        if (anchorField.getShape() == FieldShape.SPHERE) {
            double maxHoriz = Math.max(0.0, anchorField.getRadius() - 1.0);
            double angle = random.nextDouble() * (Math.PI * 2.0);
            double dist = Math.sqrt(random.nextDouble()) * maxHoriz;
            double maxDy = Math.min(2.0, Math.sqrt(Math.max(0.0, maxHoriz * maxHoriz - dist * dist)));
            double dy = (random.nextDouble() * 2.0 - 1.0) * maxDy;
            Vec3 candidate = new Vec3(c.x + Math.cos(angle) * dist, c.y + dy, c.z + Math.sin(angle) * dist);
            return anchorField.contains(candidate.x, candidate.y, candidate.z) ? candidate : c;
        }
        AABB box = anchorField.getBoundingBox();
        double mx = Math.min(0.5, box.getXsize() * 0.25);
        double my = Math.min(0.5, box.getYsize() * 0.25);
        double mz = Math.min(0.5, box.getZsize() * 0.25);
        double minX = box.minX + mx;
        double maxX = box.maxX - mx;
        double minZ = box.minZ + mz;
        double maxZ = box.maxZ - mz;
        double minY = Math.max(box.minY + my, c.y - 2.5);
        double maxY = Math.min(box.maxY - my, c.y + 2.5);
        if (minY > maxY) {
            minY = c.y;
            maxY = c.y;
        }
        double x = minX + random.nextDouble() * Math.max(0.0, maxX - minX);
        double y = minY + random.nextDouble() * Math.max(0.0, maxY - minY);
        double z = minZ + random.nextDouble() * Math.max(0.0, maxZ - minZ);
        Vec3 candidate = new Vec3(x, y, z);
        return anchorField.contains(candidate.x, candidate.y, candidate.z) ? candidate : c;
    }

    public static ChronoField openRift(ServerLevel level, Vec3 center, double baseRadius, int durationTicks) {
        return openRift(level, center, baseRadius, durationTicks, null);
    }

    public static ChronoField openRift(ServerLevel level, Vec3 center, double baseRadius, int durationTicks,
                                       @Nullable ChronoField sourceAnchorField) {
        if (sourceAnchorField != null) {
            sourceAnchorField.resetRewindsSinceChronophage();
        }
        ChronoField rift = ChronoFieldManager.get(level).createTemporalRift(center, baseRadius, durationTicks, sourceAnchorField);
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, center.x, center.y, center.z, 40, 2.5, 2.5, 2.5, 0.12);
        level.sendParticles(ParticleTypes.END_ROD, center.x, center.y, center.z, 25, 2.0, 2.0, 2.0, 0.08);
        level.playSound(null, center.x, center.y, center.z, SoundEvents.WITHER_SPAWN, SoundSource.HOSTILE, 0.8f, 1.6f);

        // Spawn 1 Enderman-scale Chronophage strictly inside the Rift on a spot with 3-block vertical headroom
        if (level.getDifficulty() != Difficulty.PEACEFUL && level.getGameRules().get(GameRules.SPAWN_MONSTERS)) {
            RandomSource rand = level.getRandom();
            ServerPlayer avoid = survivalPlayerNear(level, center, baseRadius + PLAYER_RANGE);
            var spot = ChronophageSpawner.findTallSpotInside(level, rift, avoid);
            if (spot == null && avoid != null) {
                spot = ChronophageSpawner.findTallSpotInside(level, rift, null);
            }
            ChronophageEntity mob = ModRegistry.CHRONOPHAGE_ENTITY.create(level, EntitySpawnReason.EVENT);
            if (mob != null) {
                double sx = spot != null ? spot.getX() + 0.5 : center.x;
                double sy = spot != null ? spot.getY() : center.y;
                double sz = spot != null ? spot.getZ() + 0.5 : center.z;
                mob.snapTo(sx, sy, sz, rand.nextFloat() * 360.0f, 0.0f);
                mob.finalizeSpawn(level, level.getCurrentDifficultyAt(mob.blockPosition()), EntitySpawnReason.EVENT, null);
                mob.setBoundFieldId(rift.getId());
                if (sourceAnchorField != null && sourceAnchorField.getAnchorPos() != null) {
                    mob.setAnchor(sourceAnchorField.getAnchorPos());
                }
                level.addFreshEntity(mob);
            }
        }

        double notifySq = 48.0 * 48.0;
        for (ServerPlayer player : level.players()) {
            if (!player.isCreative() && player.position().distanceToSqr(center) <= notifySq) {
                player.sendOverlayMessage(Component.translatable("message.chronofield.rift_opened"));
            }
        }
        return rift;
    }

    public static boolean tryCollapseRift(ServerLevel level, ServerPlayer player) {
        if (player.isSpectator()) return false;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return false;

        ChronoField target = null;
        double bestDistSq = 4.5 * 4.5;
        for (ChronoField field : manager.getAllFields()) {
            if (field.getMode() != TimeMode.ANOMALY) continue;
            double dSq = player.getEyePosition().distanceToSqr(field.getCenter());
            if (dSq <= bestDistSq) {
                bestDistSq = dSq;
                target = field;
            }
        }
        if (target == null) return false;

        Vec3 center = target.getCenter();
        manager.removeField(target.getId());

        level.sendParticles(ParticleTypes.EXPLOSION, center.x, center.y, center.z, 2, 0.4, 0.4, 0.4, 0.0);
        level.sendParticles(ParticleTypes.END_ROD, center.x, center.y, center.z, 35, 1.5, 1.5, 1.5, 0.1);
        level.playSound(null, center.x, center.y, center.z, SoundEvents.BEACON_DEACTIVATE, SoundSource.PLAYERS, 1.0f, 1.3f);

        // Survival reward drops
        RandomSource rand = level.getRandom();
        spawnDrop(level, center, new ItemStack(Items.AMETHYST_SHARD, 4 + rand.nextInt(5)));
        spawnDrop(level, center, new ItemStack(Items.ECHO_SHARD, 1 + rand.nextInt(2)));
        ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
        ResourceKey<Enchantment> picked = REWARD_BOOKS.get(rand.nextInt(REWARD_BOOKS.size()));
        var reg = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        Holder<Enchantment> holder = reg.getOrThrow(picked);
        book.enchant(holder, 1);
        spawnDrop(level, center, book);

        player.sendOverlayMessage(Component.translatable("message.chronofield.rift_collapsed"));
        return true;
    }

    private static void spawnDrop(ServerLevel level, Vec3 pos, ItemStack stack) {
        ItemEntity item = new ItemEntity(level, pos.x, pos.y, pos.z, stack);
        item.setDeltaMovement((level.getRandom().nextDouble() - 0.5) * 0.2, 0.25, (level.getRandom().nextDouble() - 0.5) * 0.2);
        level.addFreshEntity(item);
    }

    private static void emitRiftParticles(ServerLevel level, ChronoField field) {
        Vec3 c = field.getCenter();
        boolean near = false;
        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(c) <= 48.0 * 48.0) {
                near = true;
                break;
            }
        }
        if (!near) return;
        double r = field.getRadius() * 0.7;
        RandomSource rand = level.getRandom();
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, c.x, c.y, c.z, 6, r * 0.5, r * 0.5, r * 0.5, 0.05);
        if (rand.nextBoolean()) {
            level.sendParticles(ParticleTypes.ELECTRIC_SPARK, c.x, c.y, c.z, 3, 0.6, 0.6, 0.6, 0.08);
        }
        level.sendParticles(ParticleTypes.END_ROD, c.x, c.y, c.z, 1, 0.25, 0.25, 0.25, 0.02);
    }

    @Nullable
    private static ServerPlayer survivalPlayerNear(ServerLevel level, Vec3 center, double range) {
        double rangeSq = range * range;
        for (ServerPlayer player : level.players()) {
            if (!player.isCreative() && !player.isSpectator() && player.distanceToSqr(center) <= rangeSq) {
                return player;
            }
        }
        return null;
    }
}
