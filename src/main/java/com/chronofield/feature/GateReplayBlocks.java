package com.chronofield.feature;

import com.chronofield.core.GateRecording;
import com.chronofield.network.GateReplayPayload;
import com.chronofield.network.ModNetworking;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The blocks of a replayed run: gone at its start, back as the ghost places them. Only the viewers' clients are
 * told. The world itself never changes, so there is nothing to duplicate, to lose in a crash or to fall through.
 */
final class GateReplayBlocks {
    private static final int VIEWER_INTERVAL = 10;

    private record Step(int tick, BlockPos pos, BlockState before, BlockState after) {}

    private final ServerLevel level;
    private final BlockPos gate;
    private final List<Step> steps;
    private final Set<UUID> viewers = new HashSet<>();
    /** The blocks shown in this round, as they look now. */
    private final Map<BlockPos, BlockState> shown = new LinkedHashMap<>();
    private int next;
    /** The tick last shown, or -1 while nothing is. */
    private int tick = -1;

    GateReplayBlocks(ServerLevel level, BlockPos gate, GateRecording recording) {
        this.level = level;
        this.gate = gate;
        this.steps = new ArrayList<>(recording.changes().size());
        Map<String, BlockState> parsed = new HashMap<>();
        for (GateRecording.Change change : recording.changes()) {
            BlockState before = parsed.computeIfAbsent(change.before(), this::parse);
            BlockState after = parsed.computeIfAbsent(change.after(), this::parse);
            if (before != null && after != null) {
                steps.add(new Step(change.tick(), gate.offset(change.x(), change.y(), change.z()), before, after));
            }
        }
    }

    /** Null for a block that no longer exists, such as one of a removed mod. */
    @Nullable
    private BlockState parse(String state) {
        try {
            return BlockStateParser.parseForBlock(level.holderLookup(Registries.BLOCK), state, false).blockState();
        } catch (CommandSyntaxException e) {
            return null;
        }
    }

    /** Shows the blocks as they were {@code now} ticks into the run. */
    void show(BlockPos finish, Vec3 ghost, int now) {
        if (steps.isEmpty()) return;
        boolean restart = tick < 0 || now < tick;
        if (restart) {
            List<ServerPlayer> watching = watching(finish, ghost);
            if (watching.isEmpty()) {
                stop();
                return;
            }
            begin();
            advance(now, null);
            sendAll(watching, true);
        } else {
            List<GateReplayPayload.Cell> changed = new ArrayList<>(0);
            advance(now, changed);
            if (!changed.isEmpty()) send(new GateReplayPayload(gate, false, changed));
            if (now != tick && now % VIEWER_INTERVAL == 0) sendAll(watching(finish, ghost), false);
        }
        tick = viewers.isEmpty() ? -1 : now;
    }

    /** Gives every viewer the real blocks back. */
    void stop() {
        if (!viewers.isEmpty()) send(new GateReplayPayload(gate, true, List.of()));
        viewers.clear();
        shown.clear();
        tick = -1;
    }

    private void begin() {
        next = 0;
        shown.clear();
        Map<BlockPos, BlockState> last = new HashMap<>();
        for (Step step : steps) {
            shown.putIfAbsent(step.pos, step.before);
            last.put(step.pos, step.after);
        }
        // What someone has changed since the run is no longer the run's to show
        shown.keySet().removeIf(pos -> !level.isLoaded(pos)
                || !level.getBlockState(pos).is(last.get(pos).getBlock()));
    }

    /** Takes the steps up to {@code now}; with {@code changed}, they are also heard and collected there. */
    private void advance(int now, @Nullable List<GateReplayPayload.Cell> changed) {
        for (; next < steps.size() && steps.get(next).tick <= now; next++) {
            Step step = steps.get(next);
            if (shown.replace(step.pos, step.after) == null || changed == null) continue;
            changed.add(new GateReplayPayload.Cell(step.pos, step.after));
            playEffect(step);
        }
    }

    private void playEffect(Step step) {
        if (step.before.is(step.after.getBlock())) return;
        if (step.after.isAir() || step.after.getBlock() instanceof LiquidBlock) {
            level.levelEvent(null, LevelEvent.PARTICLES_AND_SOUND_DESTROY_BLOCK, step.pos, Block.getId(step.before));
            return;
        }
        BlockSoundSet sounds = step.after.getSounds(level);
        sounds.placeSound().ifPresent(sound -> level.playSound(null, step.pos.getX() + 0.5, step.pos.getY() + 0.5,
                step.pos.getZ() + 0.5, sound, SoundSource.BLOCKS, (sounds.volume() + 1.0f) / 2.0f, sounds.pitch() * 0.8f));
    }

    private List<ServerPlayer> watching(BlockPos finish, Vec3 ghost) {
        List<ServerPlayer> watching = new ArrayList<>(level.players().size());
        for (ServerPlayer player : level.players()) {
            if (ChronoGates.isInView(player, ghost, gate, finish)) watching.add(player);
        }
        return watching;
    }

    /** The whole picture for those new to it (all, in a new round), the real blocks for those who left. */
    private void sendAll(List<ServerPlayer> watching, boolean newRound) {
        Set<UUID> present = new HashSet<>();
        GateReplayPayload picture = null;
        for (ServerPlayer player : watching) {
            present.add(player.getUUID());
            if (!viewers.add(player.getUUID()) && !newRound) continue;
            if (picture == null) {
                List<GateReplayPayload.Cell> cells = new ArrayList<>(shown.size());
                shown.forEach((pos, state) -> cells.add(new GateReplayPayload.Cell(pos, state)));
                picture = new GateReplayPayload(gate, true, cells);
            }
            ModNetworking.sendToPlayer(player, picture);
        }
        for (Iterator<UUID> all = viewers.iterator(); all.hasNext(); ) {
            UUID id = all.next();
            if (present.contains(id)) continue;
            all.remove();
            sendTo(id, new GateReplayPayload(gate, true, List.of()));
        }
    }

    private void send(GateReplayPayload payload) {
        for (UUID id : viewers) sendTo(id, payload);
    }

    private void sendTo(UUID id, GateReplayPayload payload) {
        // A client drops the pictures of a level it leaves by itself
        if (level.getPlayerByUUID(id) instanceof ServerPlayer player) ModNetworking.sendToPlayer(player, payload);
    }
}
