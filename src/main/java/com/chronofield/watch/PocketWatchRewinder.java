package com.chronofield.watch;

import com.chronofield.config.ChronoFieldConfig;
import java.util.Set;
import java.util.HashSet;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Tracks the last 5 seconds of every player and, on demand, plays them backwards (Pocket Watch):
 * the player retraces their steps and the blocks they broke or placed are put back.
 * Mobs, projectiles and items the player threw are left alone.
 */
public final class PocketWatchRewinder {
    /** Recorded ticks replayed per server tick: the watch takes 2.5 s for 5 s, insurance 5 s for 10 s. */
    private static final int WATCH_SPEED = 2;
    private static final int INSURANCE_SPEED = 2;
    /** Damage immunity after Death Insurance pulled a player back. */
    private static final int GRACE_TICKS = 40;

    /** Snapshot saved by Sneak + Right-Click with the Pocket Watch (Temporal Bookmark / Time Lock). */
    private record Bookmark(
            ResourceKey<Level> dimension,
            double x, double y, double z,
            float yRot, float xRot,
            float health,
            int food,
            float saturation,
            int air,
            int fire,
            long expiresAtTick
    ) {}

    private static final class History {
        final PlayerTimeline timeline = new PlayerTimeline();
        final Deque<BlockAction> actions = new ArrayDeque<>();
        ResourceKey<Level> dimension;
        ServerPlayer player; // a respawned player is a new instance with a new past
        // Every item dropped by the actions of the running rewind: stacks of different actions merge
        final Set<UUID> drops = new HashSet<>();
        Bookmark bookmark;

        // Playback state; rewindLength == 0 means not rewinding
        int rewindLength;
        int rewound;
        int speed;
        int graceTicks;
        boolean savingFromDeath;

        void reset() {
            timeline.clear();
            actions.clear();
            drops.clear();
            bookmark = null;
            rewindLength = 0;
            rewound = 0;
            savingFromDeath = false;
        }
    }

    private static final Map<UUID, History> HISTORIES = new HashMap<>();
    private static final Pose[] FITTING_POSES = {Pose.STANDING, Pose.CROUCHING, Pose.SWIMMING};

    private PocketWatchRewinder() {}

    /** Called once at the end of every server tick. */
    public static void tick(MinecraftServer server) {
        BlockActionCapture.resetIfLeaked();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!player.isAlive() || player.isSpectator()) {
                HISTORIES.remove(player.getUUID());
                continue;
            }
            History history = HISTORIES.computeIfAbsent(player.getUUID(), id -> new History());
            ResourceKey<Level> dimension = player.level().dimension();
            if (history.dimension != dimension || history.player != player) {
                history.reset();
                ParadoxTwins.forgetActsFrom(player.getUUID(), 0);
                history.dimension = dimension;
                history.player = player;
            }
            if (history.graceTicks > 0) history.graceTicks--;
            if (history.bookmark != null && player.level().getGameTime() >= history.bookmark.expiresAtTick()) {
                history.bookmark = null;
                player.sendOverlayMessage(Component.translatable("message.chronofield.watch_bookmark_expired"));
            }
            if (history.rewindLength > 0) {
                stepBack(player, history);
            } else {
                record(player, history);
            }
        }
    }

    private static void record(ServerPlayer player, History history) {
        history.timeline.record(
                player.getX(), player.getY(), player.getZ(),
                player.getYRot(), player.getXRot(),
                player.getHealth(),
                player.getFoodData().getFoodLevel(),
                player.getFoodData().getSaturationLevel(),
                player.getAirSupply(),
                player.getRemainingFireTicks()
        );
        // Forget block actions that fell out of the rewind window
        long oldest = history.timeline.totalRecorded() - 1 - PlayerTimeline.MAX_TICKS;
        while (!history.actions.isEmpty() && history.actions.peekFirst().sequence <= oldest) {
            history.actions.removeFirst();
        }
    }

    /** Sequence number for a block action happening now, or -1 if it should not be remembered. */
    static long nextSequence(ServerPlayer player) {
        History history = HISTORIES.get(player.getUUID());
        if (history == null || history.rewindLength > 0 || history.dimension != player.level().dimension()) return -1;
        return history.timeline.totalRecorded();
    }

    static void remember(ServerPlayer player, BlockAction action) {
        History history = HISTORIES.get(player.getUUID());
        if (history != null) history.actions.addLast(action);
    }

    public static boolean isRewinding(UUID playerId) {
        History history = HISTORIES.get(playerId);
        return history != null && history.rewindLength > 0;
    }

    /** Nothing can hurt a player while rewinding, or just after being saved from death. */
    public static boolean isProtected(UUID playerId) {
        History history = HISTORIES.get(playerId);
        return history != null && (history.rewindLength > 0 || history.graceTicks > 0);
    }

    /** A player's newest recorded ticks, oldest first; sample {@code i} has sequence number {@code start + i}. */
    record Recent(long start, double[] x, double[] y, double[] z, float[] yRot, float[] xRot) {
        int length() {
            return x.length;
        }
    }

    /** The player's newest {@code ticks} samples, or null with less history or while it is being played back. */
    @Nullable
    static Recent recent(ServerPlayer player, int ticks) {
        History history = HISTORIES.get(player.getUUID());
        if (history == null || history.rewindLength > 0 || history.player != player
                || history.dimension != player.level().dimension()
                || history.timeline.rewindTicks(ticks, ticks) < ticks) {
            return null;
        }
        PlayerTimeline timeline = history.timeline;
        long start = timeline.totalRecorded() - ticks;
        Recent recent = new Recent(start, new double[ticks], new double[ticks], new double[ticks], new float[ticks], new float[ticks]);
        for (int i = 0; i < ticks; i++) {
            int slot = timeline.slot(start + i);
            recent.x[i] = timeline.x(slot);
            recent.y[i] = timeline.y(slot);
            recent.z[i] = timeline.z(slot);
            recent.yRot[i] = timeline.yRot(slot);
            recent.xRot[i] = timeline.xRot(slot);
        }
        return recent;
    }

    public static void forget(UUID playerId) {
        HISTORIES.remove(playerId);
    }

    public static void clearAll() {
        HISTORIES.clear();
    }

    public enum Result {
        STARTED,
        ALREADY_REWINDING,
        NO_HISTORY
    }

    public enum BookmarkResult {
        LOCKED,
        RETURNED,
        ALREADY_REWINDING
    }

    /**
     * Temporal Bookmark (Time Lock):
     * - First Sneak+Right-Click saves the player's current position and vitals for 15 seconds (configurable).
     * - Second Sneak+Right-Click within the window returns the player to that locked state.
     */
    public static BookmarkResult toggleBookmark(ServerPlayer player) {
        if (!player.isAlive() || player.isSpectator()) {
            return BookmarkResult.ALREADY_REWINDING;
        }
        ServerLevel level = player.level();
        History history = HISTORIES.computeIfAbsent(player.getUUID(), id -> new History());
        ResourceKey<Level> dim = level.dimension();
        if (history.dimension != dim || history.player != player) {
            history.reset();
            ParadoxTwins.forgetActsFrom(player.getUUID(), 0);
            history.dimension = dim;
            history.player = player;
        }
        if (history.rewindLength > 0) {
            return BookmarkResult.ALREADY_REWINDING;
        }

        long now = level.getGameTime();
        Bookmark existing = history.bookmark;
        if (existing != null && existing.dimension() == dim && now < existing.expiresAtTick()) {
            history.bookmark = null;
            Vec3 from = player.position();
            level.sendParticles(ParticleTypes.REVERSE_PORTAL, from.x, from.y + 1.0, from.z, 16, 0.3, 0.6, 0.3, 0.04);

            player.stopRiding();
            if (player.isSleeping()) player.stopSleeping();
            player.stopFallFlying();

            Vec3 dest = freeSpot(level, player, new Vec3(existing.x(), existing.y(), existing.z()));
            if (player.connection != null) {
                player.connection.resetFlyingTicks();
                player.connection.teleport(dest.x, dest.y, dest.z, existing.yRot(), existing.xRot());
            }
            player.setDeltaMovement(Vec3.ZERO);
            player.fallDistance = 0.0;
            player.setHealth(Math.max(1.0f, Math.min(player.getMaxHealth(), existing.health())));
            player.getFoodData().setFoodLevel(existing.food());
            player.getFoodData().setSaturation(existing.saturation());
            player.setAirSupply(existing.air());
            player.setRemainingFireTicks(existing.fire());
            history.graceTicks = Math.max(history.graceTicks, 10);
            com.chronofield.core.ChronoFieldManager.releaseStasisPlayerEverywhere(player.getUUID());
            com.chronofield.feature.RewindMarks.forget(player);
            com.chronofield.feature.TimeBuffers.clearOnRewind(player);

            level.sendParticles(ParticleTypes.END_ROD, dest.x, dest.y + 1.0, dest.z, 18, 0.35, 0.6, 0.35, 0.04);
            sound(level, dest);
            return BookmarkResult.RETURNED;
        }

        int duration = Math.clamp(ChronoFieldConfig.get().temporalBookmarkTicks, 20, 1200);
        history.bookmark = new Bookmark(
                dim,
                player.getX(), player.getY(), player.getZ(),
                player.getYRot(), player.getXRot(),
                player.getHealth(),
                player.getFoodData().getFoodLevel(),
                player.getFoodData().getSaturationLevel(),
                player.getAirSupply(),
                player.getRemainingFireTicks(),
                now + duration
        );
        level.sendParticles(ParticleTypes.END_ROD, player.getX(), player.getY() + 1.0, player.getZ(), 14, 0.35, 0.5, 0.35, 0.02);
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.7f, 1.35f);
        return BookmarkResult.LOCKED;
    }

    /** Returns true if the player currently has an active, unexpired Temporal Bookmark. */
    public static boolean hasActiveBookmark(UUID playerId, long currentGameTime) {
        History history = HISTORIES.get(playerId);
        return history != null && history.bookmark != null && currentGameTime < history.bookmark.expiresAtTick();
    }

    /** Predicted landing pose for Foresight Lens previews. */
    public record ForesightPose(ResourceKey<Level> dimension, double x, double y, double z, float yRot) {}

    /** O(1) read-only peek of where a 5s Pocket Watch rewind would send this player right now. */
    @Nullable
    public static ForesightPose peekRewindDestination(UUID playerId) {
        History history = HISTORIES.get(playerId);
        if (history == null || history.rewindLength > 0 || history.dimension == null) return null;
        int ticks = history.timeline.rewindTicks(PlayerTimeline.REWIND_TICKS, PlayerTimeline.MIN_TICKS);
        if (ticks == 0) return null;
        long targetSeq = history.timeline.totalRecorded() - 1 - ticks;
        int slot = history.timeline.slot(targetSeq);
        return new ForesightPose(history.dimension,
                history.timeline.x(slot), history.timeline.y(slot), history.timeline.z(slot),
                history.timeline.yRot(slot));
    }

    /** O(1) read-only peek of a player's active Time Lock bookmark for Foresight Lens previews. */
    @Nullable
    public static ForesightPose peekBookmark(UUID playerId, long currentGameTime) {
        History history = HISTORIES.get(playerId);
        if (history == null || history.bookmark == null || currentGameTime >= history.bookmark.expiresAtTick()) {
            return null;
        }
        Bookmark b = history.bookmark;
        return new ForesightPose(b.dimension(), b.x(), b.y(), b.z(), b.yRot());
    }

    /** Pocket Watch: 5 seconds back. */
    public static Result start(ServerPlayer player) {
        return start(player, PlayerTimeline.REWIND_TICKS, PlayerTimeline.MIN_TICKS, WATCH_SPEED, false);
    }

    /** Death Insurance: up to 10 seconds back, however little history there is. */
    public static Result startFromDeath(ServerPlayer player) {
        return start(player, PlayerTimeline.MAX_TICKS, 1, INSURANCE_SPEED, true);
    }

    private static Result start(ServerPlayer player, int limit, int minimum, int speed, boolean savingFromDeath) {
        if ((!savingFromDeath && !player.isAlive()) || player.isSpectator()) return Result.NO_HISTORY;
        History history = HISTORIES.get(player.getUUID());
        if (history == null || history.player != player || history.dimension != player.level().dimension()) return Result.NO_HISTORY;
        if (history.rewindLength > 0) return Result.ALREADY_REWINDING;
        int ticks = history.timeline.rewindTicks(limit, minimum);
        if (ticks == 0) return Result.NO_HISTORY;

        history.rewindLength = ticks;
        history.rewound = 0;
        history.speed = speed;
        history.savingFromDeath = savingFromDeath;
        history.drops.clear();
        for (BlockAction action : history.actions) {
            history.drops.addAll(action.drops.keySet());
        }
        player.stopRiding();
        if (player.isSleeping()) player.stopSleeping();
        player.stopFallFlying();
        com.chronofield.feature.RewindMarks.forget(player);
        com.chronofield.feature.TimeBuffers.clearOnRewind(player);
        sound(player.level(), player.position());
        return Result.STARTED;
    }

    private static void stepBack(ServerPlayer player, History history) {
        PlayerTimeline timeline = history.timeline;
        long newest = timeline.totalRecorded() - 1;
        long sequence = newest - history.rewound;
        for (int i = 0; i < history.speed && history.rewound < history.rewindLength; i++) {
            history.rewound++;
            sequence = newest - history.rewound;
            undoActionsAfter(player, history, sequence);
        }

        int slot = timeline.slot(sequence);
        Vec3 target = new Vec3(timeline.x(slot), timeline.y(slot), timeline.z(slot));
        boolean finished = history.rewound >= history.rewindLength;
        if (finished) {
            target = freeSpot(player.level(), player, target);
        }

        if (player.connection != null) {
            player.connection.resetFlyingTicks();
            player.connection.teleport(target.x, target.y, target.z, timeline.yRot(slot), timeline.xRot(slot));
        }
        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0.0;
        player.setHealth(Math.max(1.0f, Math.min(player.getMaxHealth(), timeline.health(slot))));
        player.getFoodData().setFoodLevel(timeline.food(slot));
        player.getFoodData().setSaturation(timeline.saturation(slot));
        player.setAirSupply(timeline.air(slot));
        player.setRemainingFireTicks(timeline.fire(slot));
        player.level().sendParticles(ParticleTypes.REVERSE_PORTAL, target.x, target.y + 1.0, target.z, 4, 0.2, 0.5, 0.2, 0.01);

        if (finished) {
            sound(player.level(), target);
            // The rewound samples never happened; what came before them is still good history
            timeline.truncate(history.rewound);
            ParadoxTwins.forgetActsFrom(player.getUUID(), timeline.totalRecorded());
            if (history.savingFromDeath) history.graceTicks = GRACE_TICKS;
            history.drops.clear();
            history.savingFromDeath = false;
            history.rewindLength = 0;
            history.rewound = 0;
        }
    }

    private static void undoActionsAfter(ServerPlayer player, History history, long sequence) {
        while (!history.actions.isEmpty() && history.actions.peekLast().sequence > sequence) {
            BlockActionUndo.undo(player, history.actions.removeLast(), history.drops);
        }
    }

    /** The recorded spot, or just above it if a block we could not undo is in the way. */
    private static Vec3 freeSpot(ServerLevel level, ServerPlayer player, Vec3 target) {
        for (int up = 0; up <= 3; up++) {
            Vec3 candidate = target.add(0.0, up, 0.0);
            if (fits(level, player, candidate)) return candidate;
        }
        return target;
    }

    /** Whether the player has room at {@code pos} in any pose they can be forced into. */
    public static boolean fits(ServerLevel level, ServerPlayer player, Vec3 pos) {
        for (Pose pose : FITTING_POSES) {
            if (level.noCollision(player, player.getDimensions(pose).makeBoundingBox(pos).deflate(1.0E-6))) return true;
        }
        return false;
    }

    private static void sound(ServerLevel level, Vec3 pos) {
        level.playSound(null, pos.x, pos.y, pos.z, SoundEvents.ENDERMAN_TELEPORT, SoundSource.PLAYERS, 0.5f, 1.6f);
    }
}
