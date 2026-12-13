package com.chronofield.watch;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Tracks the last 5 seconds of every player and rewinds one on demand (Pocket Watch).
 * Only the player's own state goes back; inventory and world are left untouched, so nothing can be duplicated.
 */
public final class PocketWatchRewinder {
    private static final class History {
        final PlayerTimeline timeline = new PlayerTimeline();
        ResourceKey<Level> dimension;
    }

    private static final Map<UUID, History> HISTORIES = new HashMap<>();
    private static final Pose[] FITTING_POSES = {Pose.STANDING, Pose.CROUCHING, Pose.SWIMMING};

    private PocketWatchRewinder() {}

    /** Called once at the end of every server tick. */
    public static void tick(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!player.isAlive() || player.isSpectator()) {
                HISTORIES.remove(player.getUUID());
                continue;
            }
            History history = HISTORIES.computeIfAbsent(player.getUUID(), id -> new History());
            ResourceKey<Level> dimension = player.level().dimension();
            if (history.dimension != dimension) {
                history.timeline.clear();
                history.dimension = dimension;
            }
            history.timeline.record(
                    player.getX(), player.getY(), player.getZ(),
                    player.getYRot(), player.getXRot(),
                    player.getHealth(),
                    player.getFoodData().getFoodLevel(),
                    player.getFoodData().getSaturationLevel(),
                    player.getAirSupply(),
                    player.getRemainingFireTicks()
            );
        }
    }

    public static void forget(UUID playerId) {
        HISTORIES.remove(playerId);
    }

    public static void clearAll() {
        HISTORIES.clear();
    }

    public enum Result {
        REWOUND,
        NO_HISTORY,
        BLOCKED
    }

    public static Result rewind(ServerPlayer player) {
        History history = HISTORIES.get(player.getUUID());
        ServerLevel level = player.level();
        if (history == null || history.dimension != level.dimension()) return Result.NO_HISTORY;
        PlayerTimeline timeline = history.timeline;
        int slot = timeline.rewindSlot();
        if (slot < 0) return Result.NO_HISTORY;

        Vec3 target = new Vec3(timeline.x(slot), timeline.y(slot), timeline.z(slot));
        if (!fits(level, player, target)) return Result.BLOCKED;

        effects(level, player.position());
        player.stopRiding();
        if (player.isSleeping()) player.stopSleeping();
        player.stopFallFlying();

        player.connection.teleport(target.x, target.y, target.z, timeline.yRot(slot), timeline.xRot(slot));
        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0.0;
        player.setHealth(Math.min(player.getMaxHealth(), timeline.health(slot)));
        player.getFoodData().setFoodLevel(timeline.food(slot));
        player.getFoodData().setSaturation(timeline.saturation(slot));
        player.setAirSupply(timeline.air(slot));
        player.setRemainingFireTicks(timeline.fire(slot));
        effects(level, target);

        timeline.clear();
        return Result.REWOUND;
    }

    /** Refuses to put the player inside blocks that appeared there in the meantime. */
    private static boolean fits(ServerLevel level, ServerPlayer player, Vec3 target) {
        for (Pose pose : FITTING_POSES) {
            if (level.noCollision(player, player.getDimensions(pose).makeBoundingBox(target).deflate(1.0E-6))) {
                return true;
            }
        }
        return false;
    }

    private static void effects(ServerLevel level, Vec3 pos) {
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, pos.x, pos.y + 1.0, pos.z, 24, 0.3, 0.6, 0.3, 0.02);
        level.playSound(null, pos.x, pos.y, pos.z, SoundEvents.ENDERMAN_TELEPORT, SoundSource.PLAYERS, 0.5f, 1.6f);
    }
}
