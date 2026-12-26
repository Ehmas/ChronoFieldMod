package com.chronofield.feature;

import com.chronofield.block.ChronoGateBlockEntity;
import com.chronofield.core.GateMath;
import com.chronofield.core.GateRecording;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.registry.ModRegistry;
import com.chronofield.watch.PocketWatchRewinder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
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
        @Nullable private EchoPhantomEntity entity;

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
            if (entity != null) entity.discard();
            entity = null;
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
            if (replay != null) replay.hide();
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
            track.replay = new Ghost(run.recording, level.getServer().getTickCount(), null, start.settings().repeat(), true);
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
            track.replay = new Ghost(start.last(), level.getServer().getTickCount(), null, start.settings().repeat(), false);
        }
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
        if (tick > duration || (replay.automatic && !track.runs.isEmpty())) {
            replay.hide();
        } else {
            draw(level, start, track.finish, replay, tick);
        }
    }

    private static void draw(ServerLevel level, BlockPos start, BlockPos finish, Ghost ghost, int tick) {
        GateRecording.Pose pose = ghost.recording.sample(tick);
        Vec3 at = new Vec3(start.getX() + pose.x(), start.getY() + pose.y(), start.getZ() + pose.z());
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
    }

    private static boolean isWatchedByAnyone(ServerLevel level, Vec3 ghost, BlockPos start, BlockPos finish) {
        double range = GHOST_VIEW_RANGE * GHOST_VIEW_RANGE;
        for (ServerPlayer player : level.players()) {
            Vec3 at = player.position();
            if (at.distanceToSqr(ghost) <= range || start.distToCenterSqr(at) <= range || finish.distToCenterSqr(at) <= range) {
                return true;
            }
        }
        return false;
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
