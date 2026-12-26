package com.chronofield.feature;

import com.chronofield.block.ChronoGateBlockEntity;
import com.chronofield.core.GateMath;
import com.chronofield.core.GateRecording;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.registry.ModRegistry;
import com.chronofield.watch.PocketWatchRewinder;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The running side of the Chronometer Gate: active runs and their ghosts, keyed by the start gate. Times are
 * server ticks, so no field can stretch the clock.
 */
public final class ChronoGates {
    private static final int MAX_RUNS = 8;
    private static final int MAX_RACE_GHOSTS = 4;
    private static final int ROUND_PAUSE_TICKS = 20;
    private static final int HUD_INTERVAL = 4;
    private static final double GHOST_VIEW_RANGE = 128.0;
    private static final int DIG_SOUND_TICKS = 4;
    private static final double STRIKE_REACH = 6.0;
    public static final int PAIR_RANGE = 256;

    private static final class Run {
        private final long start;
        private final GateRecording recording;
        private Item held = Items.AIR;
        private String heldId = "";

        private Run(long start, String runner) {
            this.start = start;
            this.recording = new GateRecording(runner);
        }

        private GateRecording.Pose pose(ServerPlayer player, BlockPos origin) {
            Item item = player.getMainHandItem().getItem();
            if (item != held) {
                held = item;
                heldId = item == Items.AIR ? "" : BuiltInRegistries.ITEM.getKey(item).toString();
            }
            int flags = (player.isShiftKeyDown() ? GateRecording.SNEAKING : 0)
                    | (player.isSprinting() ? GateRecording.SPRINTING : 0)
                    | (player.isSwinging() ? GateRecording.SWINGING : 0)
                    | (player.isFallFlying() ? GateRecording.GLIDING : 0);
            return new GateRecording.Pose((float) (player.getX() - origin.getX()), (float) (player.getY() - origin.getY()),
                    (float) (player.getZ() - origin.getZ()), player.getYRot(), player.getXRot(), flags, heldId);
        }
    }

    /** A recording being shown: the replay of the last run, or the best run racing {@code racer}. */
    private static final class Ghost {
        private final GateRecording recording;
        private final long start;
        private final Component label;
        @Nullable private final UUID racer;
        private final boolean repeat;
        private final boolean automatic;
        /** What a replay shows of the blocks; a ghost to race leaves the runner's track alone. */
        @Nullable private GateReplayBlocks blocks;
        @Nullable private EchoPhantomEntity entity;
        private int nextHit;
        @Nullable private BlockPos digging;

        private Ghost(GateRecording recording, long start, @Nullable UUID racer, boolean repeat, boolean automatic) {
            this.recording = recording;
            this.start = start;
            this.racer = racer;
            this.repeat = repeat;
            this.automatic = automatic;
            this.label = Component.translatable(
                    racer == null ? "entity.chronofield.gate_ghost" : "entity.chronofield.gate_ghost_best",
                    recording.runner(), GateMath.formatTime(recording.duration()));
        }

        private void hide() {
            if (entity != null) {
                stopDigging();
                entity.discard();
            }
            entity = null;
        }

        /** Hides the ghost and ends what it shows of the blocks. */
        private void end() {
            hide();
            if (blocks != null) blocks.stop();
        }

        private void stopDigging() {
            if (digging != null && entity != null && entity.level() instanceof ServerLevel level) {
                level.destroyBlockProgress(entity.getId(), digging, GateRecording.DIG_END);
            }
            digging = null;
        }

        /** The ghost, already in place, lands the blows its runner landed at {@code tick}: seen and heard, not felt. */
        private void hit(ServerLevel level, BlockPos start, int tick, boolean fresh) {
            List<GateRecording.Hit> hits = recording.hits();
            if (fresh) {
                nextHit = 0;
                while (nextHit < hits.size() && hits.get(nextHit).tick() < tick) nextHit++;
            }
            for (; nextHit < hits.size() && hits.get(nextHit).tick() <= tick; nextHit++) {
                GateRecording.Hit hit = hits.get(nextHit);
                Vec3 at = Vec3.atLowerCornerOf(start).add(hit.x(), hit.y(), hit.z());
                if (hit.stage() == GateRecording.STRIKE) {
                    level.sendParticles(ParticleTypes.CRIT, at.x, at.y, at.z, 8, 0.1, 0.1, 0.1, 0.2);
                    level.playSound(null, at.x, at.y, at.z, SoundEvents.PLAYER_ATTACK_STRONG, SoundSource.PLAYERS, 0.7f, 1.0f);
                    continue;
                }
                BlockPos pos = BlockPos.containing(at);
                if (hit.stage() == GateRecording.DIG_END || !pos.equals(digging)) stopDigging();
                if (hit.stage() != GateRecording.DIG_END) {
                    digging = pos;
                    level.destroyBlockProgress(entity.getId(), pos, hit.stage());
                }
            }
            if (digging != null) {
                Vec3 out = entity.getEyePosition().subtract(Vec3.atCenterOf(digging));
                level.levelEvent(null, tick % DIG_SOUND_TICKS == 0 ? LevelEvent.PARTICLES_AND_SOUND_DESTROY_PROGRESS
                        : LevelEvent.PARTICLES_DESTROY_PROGRESS, digging, Direction.getApproximateNearest(out).ordinal());
            }
        }
    }

    private static final class Track {
        private final BlockPos finish;
        private final Map<UUID, Run> runs = new HashMap<>();
        private final List<Ghost> races = new ArrayList<>(MAX_RACE_GHOSTS);
        @Nullable private Ghost replay;

        private Track(BlockPos finish) {
            this.finish = finish;
        }

        private void stopReplay() {
            if (replay != null) replay.end();
            replay = null;
        }

        private void stopGhosts() {
            stopReplay();
            races.forEach(Ghost::hide);
            races.clear();
        }

        private void endRun(UUID runner) {
            runs.remove(runner);
            races.removeIf(ghost -> {
                if (!runner.equals(ghost.racer)) return false;
                ghost.hide();
                return true;
            });
        }

        private boolean isIdle() {
            return runs.isEmpty() && races.isEmpty() && replay == null;
        }
    }

    private static final Map<GlobalPos, Track> TRACKS = new HashMap<>();
    /** The unpaired gate each player placed last: their next one becomes its finish. */
    private static final Map<UUID, GlobalPos> PENDING = new HashMap<>();

    private ChronoGates() {}

    public static void onPlaced(ServerLevel level, ServerPlayer player, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof ChronoGateBlockEntity gate)) return;
        gate.setOwner(player.getUUID());
        GlobalPos first = PENDING.remove(player.getUUID());
        if (first != null && first.dimension() == level.dimension() && !first.pos().equals(pos)
                && first.pos().distSqr(pos) <= PAIR_RANGE * PAIR_RANGE
                && level.isLoaded(first.pos())
                && level.getBlockEntity(first.pos()) instanceof ChronoGateBlockEntity start && start.partner() == null) {
            ChronoGateBlockEntity.pair(start, gate);
            player.sendOverlayMessage(Component.translatable("message.chronofield.gate_paired"));
        } else {
            PENDING.put(player.getUUID(), GlobalPos.of(level.dimension(), pos.immutable()));
            player.sendOverlayMessage(Component.translatable("message.chronofield.gate_first"));
        }
    }

    public static boolean isEligible(ServerPlayer player) {
        return player.isAlive() && !player.isSpectator() && !PocketWatchRewinder.isRewinding(player.getUUID());
    }

    public static boolean hasRuns(ServerLevel level, BlockPos start) {
        if (TRACKS.isEmpty()) return false;
        Track track = TRACKS.get(GlobalPos.of(level.dimension(), start));
        return track != null && !track.runs.isEmpty();
    }

    /** A player went through the plane of {@code gate}. */
    public static void passed(ServerLevel level, ChronoGateBlockEntity gate, ServerPlayer player) {
        switch (gate.role()) {
            case START -> startRun(level, gate, player);
            case FINISH -> finish(level, gate, player);
            case UNPAIRED -> {}
        }
    }

    /** Starts, or restarts, the player's run on the track of the start gate {@code gate}. */
    public static void startRun(ServerLevel level, ChronoGateBlockEntity gate, ServerPlayer player) {
        BlockPos finish = gate.partner();
        if (finish == null) return;
        BlockPos pos = gate.getBlockPos();
        Track track = TRACKS.computeIfAbsent(GlobalPos.of(level.dimension(), pos), key -> new Track(finish));
        UUID id = player.getUUID();
        if (track.runs.size() >= MAX_RUNS && !track.runs.containsKey(id)) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.gate_full"));
            return;
        }
        track.endRun(id);
        long now = level.getServer().getTickCount();
        Run run = new Run(now, player.getGameProfile().name());
        run.recording.add(0, run.pose(player, pos));
        track.runs.put(id, run);
        GateRecording best = gate.best();
        if (gate.settings().race() && best != null && track.races.size() < MAX_RACE_GHOSTS) {
            track.races.add(new Ghost(best, now, id, false, false));
        }
        level.playSound(null, player.blockPosition(), SoundEvents.NOTE_BLOCK_PLING.value(), SoundSource.PLAYERS, 0.8f, 1.2f);
    }

    private static void finish(ServerLevel level, ChronoGateBlockEntity gate, ServerPlayer player) {
        BlockPos startPos = gate.partner();
        Track track = startPos == null ? null : TRACKS.get(GlobalPos.of(level.dimension(), startPos));
        Run run = track == null ? null : track.runs.get(player.getUUID());
        if (run == null) return;
        int time = (int) (level.getServer().getTickCount() - run.start);
        // Loads the start gate's chunk if the track is that long
        if (time <= 0 || !(level.getBlockEntity(startPos) instanceof ChronoGateBlockEntity start)) return;
        run.recording.add(time, run.pose(player, startPos));
        track.endRun(player.getUUID());

        GateRecording best = start.best();
        Component message;
        if (best == null) {
            message = Component.translatable("message.chronofield.gate_finish_record", GateMath.formatTime(time));
        } else {
            int difference = time - best.duration();
            message = Component.translatable(
                    difference < 0 ? "message.chronofield.gate_finish_record_by" : "message.chronofield.gate_finish",
                    GateMath.formatTime(time), (difference < 0 ? "-" : "+") + GateMath.formatTime(Math.abs(difference)));
        }
        boolean record = best == null || time < best.duration();
        player.sendSystemMessage(message);
        level.playSound(null, player.blockPosition(),
                record ? SoundEvents.PLAYER_LEVELUP : SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.PLAYERS, 0.8f, 1.0f);
        start.store(run.recording);
        gate.showFinishSignal();
        if (!start.settings().replayOnRedstone()) {
            track.stopReplay();
            track.replay = replay(level, start, run.recording, true);
        }
    }

    public static void toggleReplay(ServerLevel level, ChronoGateBlockEntity start) {
        BlockPos finish = start.partner();
        if (finish == null) return;
        GlobalPos key = GlobalPos.of(level.dimension(), start.getBlockPos());
        Track track = TRACKS.get(key);
        if (track != null && track.replay != null) {
            track.stopReplay();
        } else if (start.last() != null) {
            if (track == null) TRACKS.put(key, track = new Track(finish));
            track.replay = replay(level, start, start.last(), false);
        }
    }

    private static Ghost replay(ServerLevel level, ChronoGateBlockEntity start, GateRecording recording, boolean automatic) {
        Ghost ghost = new Ghost(recording, level.getServer().getTickCount(), null, start.settings().repeat(), automatic);
        ghost.blocks = new GateReplayBlocks(level, start.getBlockPos(), recording);
        return ghost;
    }

    public static void stopReplay(ServerLevel level, BlockPos start) {
        Track track = TRACKS.get(GlobalPos.of(level.dimension(), start));
        if (track != null) track.stopReplay();
    }

    public static void stopGhosts(ServerLevel level, BlockPos start) {
        Track track = TRACKS.get(GlobalPos.of(level.dimension(), start));
        if (track != null) track.stopGhosts();
    }

    /** Aborts every run of the track and removes its ghosts. */
    public static void dropTrack(ServerLevel level, BlockPos start) {
        Track track = TRACKS.remove(GlobalPos.of(level.dimension(), start));
        if (track != null) track.stopGhosts();
    }

    public static void tick(MinecraftServer server) {
        if (TRACKS.isEmpty()) return;
        long now = server.getTickCount();
        Iterator<Map.Entry<GlobalPos, Track>> tracks = TRACKS.entrySet().iterator();
        while (tracks.hasNext()) {
            Map.Entry<GlobalPos, Track> entry = tracks.next();
            ServerLevel level = server.getLevel(entry.getKey().dimension());
            BlockPos start = entry.getKey().pos();
            Track track = entry.getValue();
            if (level == null) {
                tracks.remove();
                continue;
            }
            if (!track.runs.isEmpty()) record(server, level, start, track, now);
            show(level, start, track, now);
            if (track.isIdle()) tracks.remove();
        }
    }

    private static void record(MinecraftServer server, ServerLevel level, BlockPos start, Track track, long now) {
        List<UUID> aborted = null;
        for (Map.Entry<UUID, Run> entry : track.runs.entrySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            Run run = entry.getValue();
            int elapsed = (int) (now - run.start);
            boolean gone = player == null || !player.isAlive() || player.isSpectator() || player.level() != level;
            if (gone || elapsed > GateRecording.MAX_TICKS) {
                if (!gone) player.sendSystemMessage(Component.translatable("message.chronofield.gate_too_long"));
                if (aborted == null) aborted = new ArrayList<>(1);
                aborted.add(entry.getKey());
                continue;
            }
            if (elapsed > 0 && elapsed % GateRecording.FRAME_TICKS == 0) run.recording.add(elapsed, run.pose(player, start));
            if (elapsed % HUD_INTERVAL == 0) {
                player.sendOverlayMessage(Component.translatable("message.chronofield.gate_time", GateMath.formatTime(elapsed)));
            }
        }
        if (aborted != null) aborted.forEach(track::endRun);
    }

    private static void show(ServerLevel level, BlockPos start, Track track, long now) {
        for (Iterator<Ghost> races = track.races.iterator(); races.hasNext(); ) {
            Ghost ghost = races.next();
            int tick = (int) (now - ghost.start);
            if (tick > ghost.recording.duration()) {
                ghost.hide();
                races.remove();
            } else {
                draw(level, start, track.finish, ghost, tick);
            }
        }
        Ghost replay = track.replay;
        if (replay == null) return;
        long elapsed = now - replay.start;
        int duration = replay.recording.duration();
        if (!replay.repeat && elapsed > duration) {
            track.stopReplay();
            return;
        }
        int tick = (int) (elapsed % (duration + ROUND_PAUSE_TICKS));
        if (replay.automatic && !track.runs.isEmpty()) {
            // Whoever runs now needs the track as it is
            replay.end();
        } else if (tick > duration) {
            replay.hide();
        } else {
            draw(level, start, track.finish, replay, tick);
        }
    }

    private static void draw(ServerLevel level, BlockPos start, BlockPos finish, Ghost ghost, int tick) {
        GateRecording.Pose pose = ghost.recording.sample(tick);
        Vec3 at = new Vec3(start.getX() + pose.x(), start.getY() + pose.y(), start.getZ() + pose.z());
        if (ghost.blocks != null) ghost.blocks.show(finish, at, tick);
        if (!level.isPositionEntityTicking(BlockPos.containing(at)) || !isWatchedByAnyone(level, at, start, finish)) {
            ghost.hide();
            return;
        }
        boolean fresh = ghost.entity == null || ghost.entity.isRemoved();
        if (fresh) {
            ghost.entity = ModRegistry.ECHO_PHANTOM_ENTITY.create(level, EntitySpawnReason.EVENT);
            if (ghost.entity == null) return;
            ghost.entity.makeGateGhost(ghost.label);
        }
        Identifier id = pose.item().isEmpty() ? null : Identifier.tryParse(pose.item());
        Item item = id == null ? Items.AIR : BuiltInRegistries.ITEM.getValue(id);
        ghost.entity.applyGhostPose(at, pose, item);
        if (fresh) level.addFreshEntity(ghost.entity);
        ghost.hit(level, start, tick, fresh);
    }

    private static boolean isWatchedByAnyone(ServerLevel level, Vec3 ghost, BlockPos start, BlockPos finish) {
        for (ServerPlayer player : level.players()) {
            if (isInView(player, ghost, start, finish)) return true;
        }
        return false;
    }

    static boolean isInView(ServerPlayer player, Vec3 ghost, BlockPos start, BlockPos finish) {
        double range = GHOST_VIEW_RANGE * GHOST_VIEW_RANGE;
        Vec3 at = player.position();
        return at.distanceToSqr(ghost) <= range || start.distToCenterSqr(at) <= range || finish.distToCenterSqr(at) <= range;
    }

    public static boolean isRunning(UUID player) {
        for (Track track : TRACKS.values()) {
            if (track.runs.containsKey(player)) return true;
        }
        return false;
    }

    /** Hands the player's runs in their level, with the tick each is at, to {@code writer}. */
    private static void forRuns(ServerPlayer player, RunWriter writer) {
        for (Map.Entry<GlobalPos, Track> entry : TRACKS.entrySet()) {
            Run run = entry.getValue().runs.get(player.getUUID());
            if (run == null || entry.getKey().dimension() != player.level().dimension()) continue;
            writer.write(run.recording, entry.getKey().pos(), (int) (player.level().getServer().getTickCount() - run.start));
        }
    }

    @FunctionalInterface
    private interface RunWriter {
        void write(GateRecording recording, BlockPos start, int tick);
    }

    /** After the player placed or broke a block: {@code before} holds every block that touched, as it was. */
    public static void onBlocksChanged(ServerPlayer player, Map<BlockPos, BlockState> before) {
        if (TRACKS.isEmpty()) return;
        forRuns(player, (recording, start, tick) -> before.forEach((pos, old) -> {
            BlockState now = player.level().getBlockState(pos);
            // A picture cannot hold what is inside a chest or on a sign
            if (old == now || old.hasBlockEntity() || now.hasBlockEntity()) return;
            recording.addChange(new GateRecording.Change(tick, pos.getX() - start.getX(), pos.getY() - start.getY(),
                    pos.getZ() - start.getZ(), BlockStateParser.serialize(old), BlockStateParser.serialize(now)));
        }));
    }

    /** Entity {@code id} dug the block to {@code progress} tenths, or stopped if negative. */
    public static void onDig(ServerLevel level, int id, BlockPos pos, int progress) {
        if (TRACKS.isEmpty() || !(level.getEntity(id) instanceof ServerPlayer player)) return;
        int stage = progress < 0 ? GateRecording.DIG_END : Math.min(progress, GateRecording.STRIKE - 1);
        forRuns(player, (recording, start, tick) -> recording.addHit(new GateRecording.Hit(tick,
                pos.getX() - start.getX(), pos.getY() - start.getY(), pos.getZ() - start.getZ(), stage)));
    }

    public static void onStrike(ServerPlayer player, Entity target) {
        if (TRACKS.isEmpty()) return;
        Vec3 eye = player.getEyePosition();
        AABB body = target.getBoundingBox();
        Vec3 at = body.clip(eye, eye.add(player.getLookAngle().scale(STRIKE_REACH))).orElse(body.getCenter());
        forRuns(player, (recording, start, tick) -> recording.addHit(new GateRecording.Hit(tick,
                (float) (at.x - start.getX()), (float) (at.y - start.getY()), (float) (at.z - start.getZ()),
                GateRecording.STRIKE)));
    }

    /** Aborts the player's runs (death, disconnect, dimension change). */
    public static void forget(UUID playerId) {
        TRACKS.values().forEach(track -> track.endRun(playerId));
    }

    public static void forgetPending(UUID playerId) {
        PENDING.remove(playerId);
    }

    public static void clearLevel(ServerLevel level) {
        TRACKS.keySet().removeIf(key -> key.dimension() == level.dimension());
    }

    public static void clearAll() {
        TRACKS.clear();
        PENDING.clear();
    }
}
