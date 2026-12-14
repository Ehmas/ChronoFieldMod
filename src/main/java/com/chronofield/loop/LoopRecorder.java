package com.chronofield.loop;

import com.chronofield.causality.BlockDelta;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Multi-Layer Time Loop (Chrono-Echo) engine:
 * - Supports 1..4 configurable Echo layers (maxLayers) per ChronoField.
 * - Recording while IDLE (or when full) records Layer 1 fresh.
 * - Recording while PLAYING with room left (recordedLayers < maxLayers) overdubs the next layer
 *   while all previous EchoPhantoms play back live, allowing true multi-clone cooperative puzzles!
 * - Zero background overhead when State == IDLE.
 */
public final class LoopRecorder {
    public enum State {
        IDLE,
        RECORDING,
        PLAYING
    }

    private static final class EchoLayer {
        final int layerIndex; // 1-based
        final List<@Nullable List<BlockDelta>> blockTimeline;
        final Map<Integer, List<WorkerAction>> workTimeline = new HashMap<>();
        final Map<UUID, List<EchoFrame>> playerTracks = new HashMap<>();
        final Map<UUID, String> playerNames = new HashMap<>();
        final Map<UUID, UUID> activeEchoEntityIds = new HashMap<>();
        // Why the worker of this layer is idle: during this cycle and during the previous one
        @Nullable WorkerExecutor.Outcome cycleProblem;
        @Nullable WorkerExecutor.Outcome lastProblem;

        void report(WorkerExecutor.Outcome outcome) {
            if (outcome.problem() != null && (cycleProblem == null || cycleProblem.waiting())) {
                cycleProblem = outcome;
            }
        }

        Component status() {
            WorkerExecutor.Outcome shown = cycleProblem != null ? cycleProblem : lastProblem;
            return shown != null ? shown.problem() : Component.empty();
        }

        EchoLayer(int layerIndex, int durationTicks) {
            this.layerIndex = layerIndex;
            // Slots fill in only on ticks where a block changed
            this.blockTimeline = new ArrayList<>(Collections.nCopies(durationTicks, null));
        }
    }

    private State state = State.IDLE;
    private int durationTicks = 200; // default 10s
    private int maxLayers = 1;       // configurable 1..4
    private int cursorTick = 0;
    private boolean applyingReset = false;
    private boolean workerMode = false;

    // The world as it really is at positions the loop overwrites; put back when playback stops
    private final Map<BlockPos, BlockState> realBlockStates = new LinkedHashMap<>();
    private final Map<BlockPos, CompoundTag> realBlockEntityNbt = new HashMap<>();
    private boolean worldIsVirtual = false;
    private boolean unsaved = false;          // the persisted recording is out of date
    private boolean resumeAfterLoad = false;  // workers were running when the world was last saved

    // Initial block states captured lazily on first mutation across all layers
    private final Map<BlockPos, BlockState> initialBlockStates = new LinkedHashMap<>();
    private final Map<BlockPos, CompoundTag> initialBlockEntityNbt = new HashMap<>();

    // Committed Echo layers + active layer currently being recorded
    private final List<EchoLayer> recordedLayers = new ArrayList<>();
    @Nullable
    private EchoLayer recordingLayer = null;
    private final Map<UUID, BlockPos> pendingInteractions = new HashMap<>();

    public State getState() {
        return state;
    }

    public int getDurationTicks() {
        return durationTicks;
    }

    public void setDurationTicks(int ticks) {
        this.durationTicks = Math.clamp(ticks, 20, 1200);
    }

    public int getMaxLayers() {
        return maxLayers;
    }

    public void setMaxLayers(int maxLayers, @Nullable ServerLevel level) {
        this.maxLayers = Math.clamp(maxLayers, 1, 4);
        while (recordedLayers.size() > this.maxLayers) {
            EchoLayer removed = recordedLayers.removeLast();
            if (level != null) {
                cleanupLayerEchoes(level, removed);
            }
        }
    }

    public void setMaxLayers(int maxLayers) {
        setMaxLayers(maxLayers, null);
    }

    public int getRecordedLayerCount() {
        return recordedLayers.size();
    }

    public int getCursorTick() {
        return cursorTick;
    }

    public boolean isApplyingReset() {
        return applyingReset;
    }

    public boolean isEphemeralActive() {
        // Ephemeral during playback AND during overdub recording (when prior layers are replaying)
        // Ghost Workers act on the real world, so their loop is never ephemeral
        if (workerMode) return false;
        return state == State.PLAYING || (state == State.RECORDING && !recordedLayers.isEmpty());
    }

    /**
     * Whether drops at this position would be duplicates because the loop is going to restore the block.
     */
    public boolean isVirtualAt(BlockPos pos) {
        if (!isEphemeralActive()) return false;
        // While overdubbing a block becomes managed only after it changed, so treat the whole field as virtual
        return state == State.RECORDING || initialBlockStates.containsKey(pos);
    }

    public boolean isWorkerMode() {
        return workerMode;
    }

    /** Switching modes discards the recording: the two kinds of loop are not interchangeable. */
    public void setWorkerMode(boolean workerMode, @Nullable ServerLevel level) {
        if (this.workerMode == workerMode) return;
        stop(level);
        this.recordedLayers.clear();
        this.initialBlockStates.clear();
        this.initialBlockEntityNbt.clear();
        this.workerMode = workerMode;
        this.unsaved = true;
    }

    /** Whether the saved recording needs writing again; clears the flag. */
    public boolean consumeUnsaved() {
        boolean result = unsaved;
        unsaved = false;
        return result;
    }

    /** Restarts workers that were running when the world was saved. */
    public void resumeIfNeeded(ServerLevel level, ChronoField field) {
        if (resumeAfterLoad) startPlayback(level, field);
    }

    public void saveWorkers(CompoundTag tag) {
        if (!workerMode || recordedLayers.isEmpty()) return;
        boolean running = resumeAfterLoad || state == State.PLAYING || state == State.RECORDING;
        tag.putBoolean("WorkersRunning", running);
        ListTag layers = new ListTag();
        for (EchoLayer layer : recordedLayers) {
            ListTag players = new ListTag();
            layer.playerTracks.forEach((id, frames) -> {
                CompoundTag player = new CompoundTag();
                player.putString("Id", id.toString());
                player.putString("Name", layer.playerNames.getOrDefault(id, "Echo"));
                player.putLongArray("Frames", WorkerRecordingCodec.encodeFrames(frames));
                ListTag heldItems = WorkerRecordingCodec.encodeHeldItems(frames);
                if (!heldItems.isEmpty()) {
                    player.put("HeldItems", heldItems);
                }
                players.add(player);
            });
            ListTag actions = new ListTag();
            layer.workTimeline.forEach((tick, list) -> {
                for (WorkerAction action : list) {
                    actions.add(WorkerRecordingCodec.encodeAction(tick, action));
                }
            });
            CompoundTag saved = new CompoundTag();
            saved.put("Players", players);
            saved.put("Actions", actions);
            layers.add(saved);
        }
        tag.put("WorkerLayers", layers);
    }

    private static final int MAX_PLAYERS_PER_LAYER = 16;
    private static final int MAX_ACTIONS_PER_LAYER = 4096;

    public void loadWorkers(CompoundTag tag) {
        if (!workerMode) return;
        ListTag layers = tag.getListOrEmpty("WorkerLayers");
        for (int i = 0; i < layers.size() && i < maxLayers; i++) {
            CompoundTag saved = layers.getCompoundOrEmpty(i);
            EchoLayer layer = new EchoLayer(i + 1, durationTicks);
            ListTag players = saved.getListOrEmpty("Players");
            for (int p = 0; p < players.size() && p < MAX_PLAYERS_PER_LAYER; p++) {
                CompoundTag player = players.getCompoundOrEmpty(p);
                UUID id = UUID.fromString(player.getStringOr("Id", ""));
                layer.playerNames.put(id, player.getStringOr("Name", "Echo"));
                List<EchoFrame> decodedFrames = WorkerRecordingCodec.decodeFrames(player.getLongArray("Frames").orElse(new long[0]));
                WorkerRecordingCodec.applyHeldItems(decodedFrames, player.getListOrEmpty("HeldItems"));
                layer.playerTracks.put(id, decodedFrames);
            }
            ListTag actions = saved.getListOrEmpty("Actions");
            int loadedActions = 0;
            for (int a = 0; a < actions.size() && loadedActions < MAX_ACTIONS_PER_LAYER; a++) {
                CompoundTag action = actions.getCompoundOrEmpty(a);
                int tick = action.getIntOr("Tick", -1);
                if (tick < 0 || tick >= durationTicks) continue;
                layer.workTimeline.computeIfAbsent(tick, k -> new ArrayList<>(1))
                        .add(WorkerRecordingCodec.decodeAction(action));
                loadedActions++;
            }
            recordedLayers.add(layer);
        }
        resumeAfterLoad = !recordedLayers.isEmpty() && tag.getBooleanOr("WorkersRunning", false);
    }

    public void recordWorkerAction(WorkerAction action) {
        if (!workerMode || state != State.RECORDING || recordingLayer == null) return;
        recordingLayer.workTimeline.computeIfAbsent(cursorTick, k -> new ArrayList<>(1)).add(action);
    }

    /** The player took a block action back (Pocket Watch): the workers must not imitate it. */
    public void retractWorkerAction(BlockPos pos) {
        if (!workerMode || state != State.RECORDING || recordingLayer == null) return;
        for (int tick = cursorTick; tick >= 0; tick--) {
            List<WorkerAction> actions = recordingLayer.workTimeline.get(tick);
            if (actions == null) continue;
            for (int i = actions.size() - 1; i >= 0; i--) {
                WorkerAction action = actions.get(i);
                if (action.kind() != WorkerAction.Kind.ATTACK && action.kind() != WorkerAction.Kind.SHOOT && action.pos().equals(pos)) {
                    actions.remove(i);
                    return;
                }
            }
        }
    }

    public float getProgress() {
        return durationTicks > 0 ? Math.min(1.0f, (float) cursorTick / durationTicks) : 0.0f;
    }

    /**
     * Starts recording Layer 1 fresh (or overdubs the next layer if currently PLAYING with room left
     * and matching duration).
     */
    public void startRecording(ServerLevel level, @Nullable ChronoField field, int requestedDurationTicks) {
        int clamped = Math.clamp(requestedDurationTicks, 20, 1200);
        boolean canOverdub = (this.state == State.PLAYING)
                && !this.recordedLayers.isEmpty()
                && this.recordedLayers.size() < this.maxLayers
                && this.durationTicks == clamped;

        if (canOverdub) {
            // Overdub next Echo layer while all previously recorded Echo layers play back live!
            cleanupAllEchoes(level);
            this.cursorTick = 0;
            this.pendingInteractions.clear();
            this.recordingLayer = new EchoLayer(this.recordedLayers.size() + 1, this.durationTicks);
            this.state = State.RECORDING;
            restoreInitialState(level);
            if (field != null) {
                spawnEchoesForAllLayers(level, field);
            }
            return;
        }

        // Fresh recording from Layer 1
        stop(level);
        this.durationTicks = clamped;
        this.cursorTick = 0;
        this.initialBlockStates.clear();
        this.initialBlockEntityNbt.clear();
        this.recordedLayers.clear();
        this.pendingInteractions.clear();
        this.recordingLayer = new EchoLayer(1, this.durationTicks);
        this.state = State.RECORDING;
        this.unsaved = true;
    }

    public void startRecording(ServerLevel level, int durationTicks) {
        startRecording(level, null, durationTicks);
    }

    public void startPlayback(ServerLevel level, ChronoField field) {
        if (recordedLayers.isEmpty()) {
            this.state = State.IDLE;
            return;
        }
        cleanupAllEchoes(level);
        this.recordingLayer = null;
        this.cursorTick = 0;
        this.state = State.PLAYING;
        this.resumeAfterLoad = false;
        this.unsaved = true;
        for (EchoLayer layer : recordedLayers) {
            layer.cycleProblem = null;
            layer.lastProblem = null;
        }
        captureRealWorld(level);
        restoreInitialState(level);
        spawnEchoesForAllLayers(level, field);
    }

    public void stop(@Nullable ServerLevel level) {
        if (level != null) {
            cleanupAllEchoes(level);
            restoreRealWorld(level);
        }
        // Whatever could not be put back (unloaded chunks) stays in realBlockStates until it can
        this.worldIsVirtual = false;
        this.unsaved |= this.state != State.IDLE || this.resumeAfterLoad;
        this.resumeAfterLoad = false;
        this.state = State.IDLE;
        this.recordingLayer = null;
        this.cursorTick = 0;
        this.pendingInteractions.clear();
    }

    public void recordPlayerInteraction(UUID playerId, BlockPos pos) {
        if (state == State.RECORDING) {
            pendingInteractions.put(playerId, pos.immutable());
        }
    }

    public void recordBlockDelta(
            BlockPos pos,
            BlockState oldState,
            BlockState newState,
            @Nullable CompoundTag oldBeNbt,
            @Nullable CompoundTag newBeNbt
    ) {
        if (workerMode || applyingReset || state != State.RECORDING || recordingLayer == null) return;
        if (oldState.is(ChronoFieldTags.IMMUNE_BLOCKS) || newState.is(ChronoFieldTags.IMMUNE_BLOCKS)) return;

        BlockPos immutablePos = pos.immutable();
        if (!initialBlockStates.containsKey(immutablePos)) {
            initialBlockStates.put(immutablePos, oldState);
            if (oldBeNbt != null) {
                initialBlockEntityNbt.put(immutablePos, oldBeNbt.copy());
            }
            if (worldIsVirtual && !realBlockStates.containsKey(immutablePos)) {
                realBlockStates.put(immutablePos, oldState);
                unsaved = true;
                if (oldBeNbt != null) {
                    realBlockEntityNbt.put(immutablePos, oldBeNbt.copy());
                }
            }
        }
        if (cursorTick >= 0 && cursorTick < recordingLayer.blockTimeline.size()) {
            List<BlockDelta> tickDeltas = recordingLayer.blockTimeline.get(cursorTick);
            if (tickDeltas == null) {
                tickDeltas = new ArrayList<>(2);
                recordingLayer.blockTimeline.set(cursorTick, tickDeltas);
            }
            tickDeltas.add(new BlockDelta(immutablePos, oldState, newState, oldBeNbt, newBeNbt));
        }
    }

    public void tick(ServerLevel level, ChronoField field) {
        if (state == State.RECORDING) {
            tickRecording(level, field);
        } else if (state == State.PLAYING) {
            tickPlayback(level, field);
        }
    }

    private void tickRecording(ServerLevel level, ChronoField field) {
        if (recordingLayer == null) {
            state = State.IDLE;
            return;
        }

        // If overdubbing Layer 2..N, replay all previously committed layers live during recording!
        if (!recordedLayers.isEmpty()) {
            float progress = getProgress();
            for (EchoLayer layer : recordedLayers) {
                replayLayerTick(level, field, layer, cursorTick, progress);
            }
        }

        // Capture current players inside the field into recordingLayer
        AABB box = field.getBoundingBox();
        List<ServerPlayer> players = level.getEntitiesOfClass(ServerPlayer.class, box,
                p -> field.contains(p.getX(), p.getY() + p.getBbHeight() * 0.5, p.getZ()));

        for (ServerPlayer player : players) {
            UUID id = player.getUUID();
            recordingLayer.playerNames.put(id, player.getName().getString());
            List<EchoFrame> track = recordingLayer.playerTracks.computeIfAbsent(id, k -> {
                List<EchoFrame> list = new ArrayList<>(durationTicks);
                for (int i = 0; i < cursorTick; i++) {
                    list.add(null);
                }
                return list;
            });
            BlockPos interacted = pendingInteractions.remove(id);
            track.add(new EchoFrame(
                    player.getX(), player.getY(), player.getZ(),
                    player.getYRot(), player.getXRot(),
                    player.isShiftKeyDown(),
                    player.isSprinting(),
                    player.isSwinging(),
                    interacted,
                    player.getMainHandItem().getItem()
            ));
        }

        // Pad any tracked players who stepped outside this tick
        for (Map.Entry<UUID, List<EchoFrame>> entry : recordingLayer.playerTracks.entrySet()) {
            while (entry.getValue().size() <= cursorTick) {
                entry.getValue().add(null);
            }
        }
        pendingInteractions.clear();

        cursorTick++;
        if (cursorTick >= durationTicks) {
            recordedLayers.add(recordingLayer);
            recordingLayer = null;
            // Automatically transition from RECORDING -> endless PLAYING loop with all layers!
            startPlayback(level, field);
        }
    }

    private void tickPlayback(ServerLevel level, ChronoField field) {
        if (recordedLayers.isEmpty()) {
            state = State.IDLE;
            return;
        }

        if (cursorTick >= durationTicks) {
            // Loop cycle restarts cleanly across all layers!
            cursorTick = 0;
            restoreInitialState(level);
            cleanupAllEchoes(level);
            for (EchoLayer layer : recordedLayers) {
                layer.lastProblem = layer.cycleProblem;
                layer.cycleProblem = null;
            }
            spawnEchoesForAllLayers(level, field);
        }

        float progress = getProgress();
        for (EchoLayer layer : recordedLayers) {
            replayLayerTick(level, field, layer, cursorTick, progress);
        }

        cursorTick++;
    }

    private void replayLayerTick(ServerLevel level, ChronoField field, EchoLayer layer, int tick, float progress) {
        // 1. Replay recorded non-player/world block mutations for this tick
        if (tick < layer.blockTimeline.size()) {
            List<BlockDelta> deltas = layer.blockTimeline.get(tick);
            if (deltas != null) {
                applyingReset = true;
                try {
                    for (BlockDelta delta : deltas) {
                        if (!level.isLoaded(delta.pos())) continue;
                        if (delta.newState().is(ChronoFieldTags.IMMUNE_BLOCKS)) continue;
                        // Avoid double-toggling interactive redstone blocks that EchoPhantomEntity triggers physically
                        Block b = delta.newState().getBlock();
                        if (!layer.playerTracks.isEmpty() && (b instanceof ButtonBlock || b instanceof LeverBlock
                                || b instanceof DoorBlock || b instanceof TrapDoorBlock
                                || b instanceof BasePressurePlateBlock)) {
                            continue;
                        }
                        level.setBlock(delta.pos(), delta.newState(), Block.UPDATE_ALL | Block.UPDATE_SUPPRESS_DROPS);
                        CompoundTag newBeTag = delta.newBlockEntityNbt();
                        if (newBeTag != null) {
                            BlockEntity be = level.getBlockEntity(delta.pos());
                            if (be != null) {
                                try {
                                    var input = TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), newBeTag);
                                    be.loadWithComponents(input);
                                    be.setChanged();
                                    level.sendBlockUpdated(delta.pos(), delta.newState(), delta.newState(), Block.UPDATE_CLIENTS);
                                } catch (Exception ignored) {
                                }
                            }
                        }
                    }
                } finally {
                    applyingReset = false;
                }
            }
        }

        List<WorkerAction> actions = layer.workTimeline.get(tick);
        if (actions != null) {
            for (WorkerAction action : actions) {
                layer.report(WorkerExecutor.perform(level, field, action));
            }
        }

        // 2. Drive EchoPhantom entities for this layer along their recorded frames
        for (Map.Entry<UUID, List<EchoFrame>> entry : layer.playerTracks.entrySet()) {
            UUID playerId = entry.getKey();
            List<EchoFrame> frames = entry.getValue();
            if (tick >= frames.size()) continue;
            EchoFrame frame = frames.get(tick);
            if (frame == null) continue;

            UUID echoUuid = layer.activeEchoEntityIds.get(playerId);
            EchoPhantomEntity echo = null;
            if (echoUuid != null) {
                Entity found = level.getEntity(echoUuid);
                if (found instanceof EchoPhantomEntity phantom && !phantom.isRemoved()) {
                    echo = phantom;
                }
            }
            if (echo == null) {
                echo = EchoPhantomEntity.spawnForField(
                        level, ModRegistry.ECHO_PHANTOM_ENTITY, field.getId(),
                        layer.playerNames.getOrDefault(playerId, "Echo"), layer.layerIndex, frame
                );
                if (echo != null) {
                    layer.activeEchoEntityIds.put(playerId, echo.getUUID());
                }
            }
            if (echo != null) {
                echo.applyEchoFrame(level, frame, progress);
                echo.setStatus(layer.status());
            }
        }
    }

    private void captureRealWorld(ServerLevel level) {
        if (workerMode || worldIsVirtual) return;
        worldIsVirtual = true;
        for (BlockPos pos : initialBlockStates.keySet()) {
            // Still waiting to be restored: what stands there now is not the real block
            if (!level.isLoaded(pos) || realBlockStates.containsKey(pos)) continue;
            realBlockStates.put(pos, level.getBlockState(pos));
            BlockEntity be = level.getBlockEntity(pos);
            if (be != null) {
                realBlockEntityNbt.put(pos, be.saveWithFullMetadata(level.registryAccess()));
            }
        }
    }

    private void restoreInitialState(ServerLevel level) {
        applyStates(level, initialBlockStates, initialBlockEntityNbt);
    }

    private void restoreRealWorld(ServerLevel level) {
        applyStates(level, realBlockStates, realBlockEntityNbt);
        var iterator = realBlockStates.keySet().iterator();
        while (iterator.hasNext()) {
            BlockPos pos = iterator.next();
            if (!level.isLoaded(pos)) continue;
            realBlockEntityNbt.remove(pos);
            iterator.remove();
            unsaved = true;
        }
    }

    /** Puts back blocks that were in unloaded chunks when the loop stopped. */
    public void restorePending(ServerLevel level) {
        if (state == State.IDLE && !realBlockStates.isEmpty()) restoreRealWorld(level);
    }

    /** Saved so that a quit or crash during playback cannot leave the loop's past in the world. */
    public void saveRealWorld(CompoundTag tag) {
        if (realBlockStates.isEmpty()) return;
        ListTag blocks = new ListTag();
        realBlockStates.forEach((pos, blockState) -> {
            CompoundTag block = new CompoundTag();
            block.putLong("Pos", pos.asLong());
            block.put("State", WorkerRecordingCodec.encodeState(blockState));
            CompoundTag blockEntity = realBlockEntityNbt.get(pos);
            if (blockEntity != null) block.put("Nbt", blockEntity.copy());
            blocks.add(block);
        });
        tag.put("LoopRealWorld", blocks);
    }

    public void loadRealWorld(CompoundTag tag) {
        ListTag blocks = tag.getListOrEmpty("LoopRealWorld");
        for (int i = 0; i < blocks.size(); i++) {
            CompoundTag block = blocks.getCompoundOrEmpty(i);
            BlockPos pos = BlockPos.of(block.getLongOr("Pos", 0L));
            realBlockStates.put(pos, WorkerRecordingCodec.decodeState(block.get("State")));
            block.getCompound("Nbt").ifPresent(nbt -> realBlockEntityNbt.put(pos, nbt));
        }
    }

    /** During playback these blocks are overwritten and finally restored, so nothing may be built there. */
    public boolean isOverwrittenByPlayback(BlockPos pos) {
        return !workerMode && state == State.PLAYING && initialBlockStates.containsKey(pos);
    }

    /** While overdubbing, what players place is part of the recording and does not stay in the world. */
    public boolean isOverdubbing() {
        return !workerMode && state == State.RECORDING && !recordedLayers.isEmpty();
    }

    private void applyStates(ServerLevel level, Map<BlockPos, BlockState> states, Map<BlockPos, CompoundTag> blockEntityNbt) {
        applyingReset = true;
        try {
            for (Map.Entry<BlockPos, BlockState> entry : states.entrySet()) {
                BlockPos pos = entry.getKey();
                if (!level.isLoaded(pos)) continue;
                level.setBlock(
                        pos,
                        entry.getValue(),
                        Block.UPDATE_CLIENTS
                                | Block.UPDATE_KNOWN_SHAPE
                                | Block.UPDATE_SUPPRESS_DROPS
                                | Block.UPDATE_SKIP_ON_PLACE
                                | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS
                );
                CompoundTag beTag = blockEntityNbt.get(pos);
                if (beTag != null) {
                    BlockEntity be = level.getBlockEntity(pos);
                    if (be != null) {
                        try {
                            var input = TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), beTag);
                            be.loadWithComponents(input);
                            be.setChanged();
                            level.sendBlockUpdated(pos, entry.getValue(), entry.getValue(), Block.UPDATE_CLIENTS);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        } finally {
            applyingReset = false;
        }
    }

    private void spawnEchoesForAllLayers(ServerLevel level, ChronoField field) {
        for (EchoLayer layer : recordedLayers) {
            for (Map.Entry<UUID, List<EchoFrame>> entry : layer.playerTracks.entrySet()) {
                List<EchoFrame> frames = entry.getValue();
                EchoFrame first = null;
                for (EchoFrame f : frames) {
                    if (f != null) {
                        first = f;
                        break;
                    }
                }
                if (first == null) continue;
                EchoPhantomEntity echo = EchoPhantomEntity.spawnForField(
                        level, ModRegistry.ECHO_PHANTOM_ENTITY, field.getId(),
                        layer.playerNames.getOrDefault(entry.getKey(), "Echo"), layer.layerIndex, first
                );
                if (echo != null) {
                    layer.activeEchoEntityIds.put(entry.getKey(), echo.getUUID());
                }
            }
        }
    }

    /** Despawns active echo phantoms while paused without clearing the running worker state. */
    public void pauseEchoes(ServerLevel level) {
        cleanupAllEchoes(level);
    }

    private void cleanupAllEchoes(ServerLevel level) {
        for (EchoLayer layer : recordedLayers) {
            cleanupLayerEchoes(level, layer);
        }
        if (recordingLayer != null) {
            cleanupLayerEchoes(level, recordingLayer);
        }
    }

    private static void cleanupLayerEchoes(ServerLevel level, EchoLayer layer) {
        for (UUID echoId : layer.activeEchoEntityIds.values()) {
            Entity e = level.getEntity(echoId);
            if (e != null && !e.isRemoved()) {
                e.discard();
            }
        }
        layer.activeEchoEntityIds.clear();
    }
}
