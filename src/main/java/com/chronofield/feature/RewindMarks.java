package com.chronofield.feature;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.watch.PocketWatchRewinder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Rewind Arrow: records a struck creature or player for {@link #RECORD_TICKS} ticks (5 s),
 * then plays them back step by step ({@link #PLAYBACK_SPEED} frames per tick) to the hit moment.
 */
public final class RewindMarks {
    public static final int RECORD_TICKS = 100;
    public static final int REWIND_TICKS = RECORD_TICKS;
    public static final int PLAYBACK_SPEED = 2;
    private static final int MAX_MARKS = 128;
    private static final Pose[] FITTING_POSES = {Pose.STANDING, Pose.CROUCHING, Pose.SWIMMING};

    public enum Phase {
        RECORDING,
        REWINDING
    }

    /** Per-tick state snapshot of a marked mob or player. */
    public record Frame(Vec3 pos, float yRot, float xRot, float yHeadRot, float health, int fireTicks, int airSupply) {
        public static Frame of(LivingEntity entity) {
            return new Frame(
                    entity.position(),
                    entity.getYRot(),
                    entity.getXRot(),
                    entity.getYHeadRot(),
                    entity.getHealth(),
                    entity.getRemainingFireTicks(),
                    entity.getAirSupply()
            );
        }
    }

    private static final class Track {
        final ResourceKey<Level> dimension;
        final List<Frame> frames = new ArrayList<>(RECORD_TICKS + 2);
        int recordTicksRemaining = RECORD_TICKS;
        int playbackIndex;
        Phase phase = Phase.RECORDING;
        boolean originalNoGravity;
        boolean originalNoAi;
        boolean flagsApplied;

        Track(ResourceKey<Level> dimension, Frame initial) {
            this.dimension = dimension;
            this.frames.add(initial);
        }

        void restoreFlags(LivingEntity entity) {
            if (!flagsApplied) return;
            entity.setNoGravity(originalNoGravity);
            if (entity instanceof Mob mob) {
                mob.setNoAi(originalNoAi);
            }
            flagsApplied = false;
        }
    }

    private static final Map<UUID, Track> MARKS = new LinkedHashMap<>();

    private RewindMarks() {}

    /** Pure helper computing the next backward playback frame index. */
    public static int nextPlaybackIndex(int currentIndex, int speed) {
        return Math.max(0, currentIndex - Math.max(1, speed));
    }

    /** Clamps restored health safely within [1.0, maxHealth] when positive. */
    public static float clampRestoredHealth(float recordedHealth, float maxHealth) {
        if (recordedHealth <= 0.0f) return Math.max(1.0f, maxHealth);
        return Math.max(1.0f, Math.min(recordedHealth, maxHealth));
    }

    public static void mark(ServerLevel level, LivingEntity entity, Frame initial) {
        if (ModEnchantments.hasTemporalProtection(entity)) return;
        if (entity instanceof ServerPlayer sp && sp.isSpectator()) return;
        UUID id = entity.getUUID();
        if (MARKS.size() >= MAX_MARKS || MARKS.containsKey(id)) return;
        if (entity instanceof ServerPlayer && PocketWatchRewinder.isRewinding(id)) return;
        MARKS.put(id, new Track(level.dimension(), initial));
        level.playSound(null, entity.getX(), entity.getY(), entity.getZ(),
                SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.PLAYERS, 0.8f, 1.4f);
    }

    public static boolean isMarked(UUID entityId) {
        return MARKS.containsKey(entityId);
    }

    public static boolean isRewinding(UUID entityId) {
        Track track = MARKS.get(entityId);
        return track != null && track.phase == Phase.REWINDING;
    }

    public static void forget(LivingEntity entity) {
        Track track = MARKS.remove(entity.getUUID());
        if (track != null) {
            track.restoreFlags(entity);
        }
    }

    public static void forget(UUID entityId) {
        MARKS.remove(entityId);
    }

    public static void tick(MinecraftServer server) {
        if (MARKS.isEmpty()) return;
        boolean showOrigin = server.getTickCount() % 10 == 0;
        Iterator<Map.Entry<UUID, Track>> it = MARKS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Track> entry = it.next();
            UUID id = entry.getKey();
            Track track = entry.getValue();
            ServerLevel level = server.getLevel(track.dimension);
            if (level == null) {
                it.remove();
                continue;
            }
            LivingEntity entity = resolveEntity(server, level, id);
            if (entity == null || !entity.isAlive()
                    || entity.level().dimension() != track.dimension
                    || ModEnchantments.hasTemporalProtection(entity)
                    || (entity instanceof ServerPlayer sp && (sp.isSpectator() || PocketWatchRewinder.isRewinding(id)))) {
                if (entity != null) track.restoreFlags(entity);
                it.remove();
                continue;
            }

            // Pause recording/playback while entity is frozen inside Stasis so both systems cooperate cleanly
            ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
            if (mgr != null) {
                var resolved = mgr.resolveAt(entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ(), entity);
                if (mgr.isEntityInLocalStasis(id)
                        || resolved.effectiveScale() == 0.0
                        || resolved.effectiveMode() == com.chronofield.core.TimeMode.REWIND) {
                    continue;
                }
            }

            if (track.phase == Phase.RECORDING) {
                track.frames.add(Frame.of(entity));
                if (showOrigin) {
                    Vec3 origin = track.frames.getFirst().pos();
                    level.sendParticles(ParticleTypes.REVERSE_PORTAL, origin.x, origin.y + 0.5, origin.z,
                            3, 0.2, 0.4, 0.2, 0.0);
                }
                track.recordTicksRemaining--;
                if (track.recordTicksRemaining <= 0) {
                    beginPlayback(level, entity, track, mgr);
                }
            } else {
                if (stepPlayback(level, entity, track)) {
                    it.remove();
                }
            }
        }
    }

    private static LivingEntity resolveEntity(MinecraftServer server, ServerLevel level, UUID id) {
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        if (player != null) return player;
        return level.getEntity(id) instanceof LivingEntity living ? living : null;
    }

    private static void beginPlayback(ServerLevel level, LivingEntity entity, Track track, ChronoFieldManager mgr) {
        track.phase = Phase.REWINDING;
        track.playbackIndex = track.frames.size() - 1;
        entity.ejectPassengers();
        entity.stopRiding();
        if (entity instanceof ServerPlayer player) {
            if (player.isSleeping()) player.stopSleeping();
            player.stopFallFlying();
        }
        track.originalNoGravity = mgr != null
                ? mgr.getPhaseShiftPhysics().getOriginalNoGravity(entity)
                : entity.isNoGravity();
        entity.setNoGravity(true);
        if (entity instanceof Mob mob) {
            track.originalNoAi = mob.isNoAi();
            mob.setNoAi(true);
        }
        track.flagsApplied = true;
        level.playSound(null, entity.getX(), entity.getY(), entity.getZ(),
                SoundEvents.ENDERMAN_TELEPORT, SoundSource.NEUTRAL, 0.6f, 1.5f);
    }

    private static boolean stepPlayback(ServerLevel level, LivingEntity entity, Track track) {
        track.playbackIndex = nextPlaybackIndex(track.playbackIndex, PLAYBACK_SPEED);
        Frame f = track.frames.get(track.playbackIndex);
        boolean finished = track.playbackIndex == 0;
        Vec3 dest = finished ? freeSpot(level, entity, f.pos()) : f.pos();

        if (entity instanceof ServerPlayer player) {
            if (player.connection != null) {
                player.connection.resetFlyingTicks();
                player.connection.teleport(dest.x, dest.y, dest.z, f.yRot(), f.xRot());
            }
        } else {
            entity.snapTo(dest.x, dest.y, dest.z, f.yRot(), f.xRot());
            entity.setYHeadRot(f.yHeadRot());
            entity.setYBodyRot(f.yRot());
            entity.needsSync = true;
        }
        entity.setDeltaMovement(Vec3.ZERO);
        entity.resetFallDistance();
        if (f.health() > 0.0f) {
            entity.setHealth(clampRestoredHealth(f.health(), entity.getMaxHealth()));
        }
        entity.setRemainingFireTicks(f.fireTicks());
        entity.setAirSupply(f.airSupply());
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, dest.x, dest.y + entity.getBbHeight() * 0.5,
                dest.z, 4, 0.2, 0.4, 0.2, 0.02);

        if (finished) {
            track.restoreFlags(entity);
            level.sendParticles(ParticleTypes.REVERSE_PORTAL, dest.x, dest.y + entity.getBbHeight() * 0.5,
                    dest.z, 18, 0.3, 0.5, 0.3, 0.05);
            level.playSound(null, dest.x, dest.y, dest.z,
                    SoundEvents.CHORUS_FRUIT_TELEPORT, SoundSource.NEUTRAL, 0.8f, 0.7f);
            return true;
        }
        return false;
    }

    private static Vec3 freeSpot(ServerLevel level, LivingEntity entity, Vec3 target) {
        for (int up = 0; up <= 3; up++) {
            Vec3 candidate = target.add(0.0, up, 0.0);
            for (Pose pose : FITTING_POSES) {
                if (level.noCollision(entity, entity.getDimensions(pose).makeBoundingBox(candidate).deflate(1.0E-6))) {
                    return candidate;
                }
            }
        }
        return target;
    }

    /** Collects active Rewind Arrow destination markers near {@code center} for Foresight Lens previews. */
    public static void collectActiveDestinations(ServerLevel level, @Nullable ServerPlayer viewer, Vec3 center, double maxDistSq,
                                                 List<com.chronofield.network.ForesightSyncPayload.Marker> out, int limit) {
        if (MARKS.isEmpty() || out.size() >= limit) return;
        for (Map.Entry<UUID, Track> entry : MARKS.entrySet()) {
            if (out.size() >= limit) break;
            Track track = entry.getValue();
            if (track.dimension != level.dimension() || track.frames.isEmpty()) continue;
            LivingEntity entity = resolveEntity(level.getServer(), level, entry.getKey());
            if (entity == null || !entity.isAlive() || entity.isSpectator()
                    || (entity != viewer && entity.isInvisible())
                    || entity.level().dimension() != level.dimension()) continue;
            if (entity.position().distanceToSqr(center) > maxDistSq) continue;
            Frame start = track.frames.getFirst();
            byte kind = entity instanceof ServerPlayer
                    ? com.chronofield.network.ForesightSyncPayload.KIND_REWIND_PLAYER
                    : com.chronofield.network.ForesightSyncPayload.KIND_REWIND_MOB;
            out.add(new com.chronofield.network.ForesightSyncPayload.Marker(
                    kind, entity.getId(),
                    start.pos().x, start.pos().y, start.pos().z,
                    start.yRot(), entity.getBbWidth(), entity.getBbHeight()
            ));
        }
    }

    public static void clearAll() {
        MARKS.clear();
    }
}
