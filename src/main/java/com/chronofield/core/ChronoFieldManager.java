package com.chronofield.core;

import java.util.function.Predicate;
import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.causality.TickSnapshot;
import com.chronofield.causality.WorldEventDelta;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.loop.LoopRecorder;
import com.chronofield.network.EntityStasisSyncPayload;
import com.chronofield.network.FieldRemovePayload;
import com.chronofield.network.FieldSyncPayload;
import com.chronofield.network.ModNetworking;
import com.chronofield.network.RewindEffectPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * Per-ServerLevel coordinator for all ChronoFields, spatial indexing, overlap resolution,
 * Chrono-Links, single-entity local stasis (Phase Caliper), and multiplayer synchronization.
 */
public final class ChronoFieldManager {
    private static final Map<ServerLevel, ChronoFieldManager> MANAGERS = new WeakHashMap<>();

    private final ServerLevel level;
    private final ChronoFieldSavedData savedData;
    private final ChunkFieldIndex spatialIndex = new ChunkFieldIndex();
    private final PhaseShiftPhysics phaseShiftPhysics = new PhaseShiftPhysics();

    // Single-entity short local stasis applied by Phase Caliper: entity UUID -> remaining ticks
    private final Map<UUID, Integer> singleEntityStasis = new HashMap<>();

    private int syncTickCounter = 0;

    private ChronoFieldManager(ServerLevel level) {
        this.level = level;
        this.savedData = ChronoFieldSavedData.get(level);
        this.spatialIndex.rebuild(savedData.getFieldsMap().values());
    }

    public static ChronoFieldManager get(ServerLevel level) {
        return MANAGERS.computeIfAbsent(level, ChronoFieldManager::new);
    }

    @Nullable
    public static ChronoFieldManager getIfPresent(ServerLevel level) {
        return MANAGERS.get(level);
    }

    /** The real motion of an entity a field is holding still, or null. */
    @Nullable
    public HeldMotion heldMotion(UUID entityId) {
        for (ChronoField field : savedData.getFieldsMap().values()) {
            HeldMotion held = field.getCausalityRecorder().heldMotion(entityId);
            if (held != null) return held;
        }
        return phaseShiftPhysics.heldMotion(entityId);
    }

    /**
     * Something changed the block in a way a rewind must not reach back across (it would duplicate
     * items), so every field covering it starts its history afresh.
     */
    public void forgetHistoryAt(BlockPos pos) {
        for (ChronoField field : savedData.getFieldsMap().values()) {
            if (field.contains(pos)) field.getCausalityRecorder().forget(level);
        }
    }

    public void retractWorkerActionsAt(BlockPos pos) {
        for (ChronoField field : savedData.getFieldsMap().values()) {
            if (field.contains(pos)) field.getLoopRecorder().retractWorkerAction(pos);
        }
    }

    public static void clearLevel(ServerLevel level) {
        ChronoFieldManager mgr = MANAGERS.remove(level);
        if (mgr != null) {
            for (ChronoField field : mgr.savedData.getFieldsMap().values()) {
                field.getCausalityRecorder().releaseRewoundEntities(level);
            }
            mgr.phaseShiftPhysics.clear();
            mgr.spatialIndex.clear();
        }
    }

    /**
     * Ends every ephemeral loop so that the world is saved as it really is, not mid-playback.
     * Worker loops act on the real world: they keep their state and resume on the next load.
     */
    public static void stopAllLoops() {
        for (ChronoFieldManager mgr : MANAGERS.values()) {
            for (ChronoField field : mgr.savedData.getFieldsMap().values()) {
                LoopRecorder loop = field.getLoopRecorder();
                if (!loop.isWorkerMode()) loop.stop(mgr.level);
                if (loop.consumeUnsaved()) mgr.savedData.setDirty();
            }
        }
    }

    public static void clearAll() {
        MANAGERS.clear();
    }

    public ServerLevel getLevel() {
        return level;
    }

    public ChunkFieldIndex getSpatialIndex() {
        return spatialIndex;
    }

    public PhaseShiftPhysics getPhaseShiftPhysics() {
        return phaseShiftPhysics;
    }

    public Collection<ChronoField> getAllFields() {
        return Collections.unmodifiableCollection(savedData.getFieldsMap().values());
    }

    @Nullable
    public ChronoField getField(String id) {
        return savedData.getFieldsMap().get(id);
    }

    public ChronoField createSphereField(String id, Vec3 center, double radius, TimeMode mode, double scale, boolean creative) {
        ChronoField existing = savedData.getFieldsMap().remove(id);
        if (existing != null) {
            existing.getCausalityRecorder().releaseRewoundEntities(level);
            existing.getLoopRecorder().stop(level);
            spatialIndex.removeField(existing);
        }
        ChronoField field = ChronoField.createSphere(id, savedData.allocateOrder(), center, radius, mode, scale);
        field.setCreativeMode(creative);
        savedData.getFieldsMap().put(id, field);
        spatialIndex.indexField(field);
        savedData.setDirty();
        broadcastFieldSync(field);
        return field;
    }

    public ChronoField createBoxField(String id, AABB box, TimeMode mode, double scale, boolean creative) {
        ChronoField existing = savedData.getFieldsMap().remove(id);
        if (existing != null) {
            existing.getCausalityRecorder().releaseRewoundEntities(level);
            existing.getLoopRecorder().stop(level);
            spatialIndex.removeField(existing);
        }
        ChronoField field = ChronoField.createBox(id, savedData.allocateOrder(), box, mode, scale);
        field.setCreativeMode(creative);
        savedData.getFieldsMap().put(id, field);
        spatialIndex.indexField(field);
        savedData.setDirty();
        broadcastFieldSync(field);
        return field;
    }

    private static final int MAX_TEMPORARY_ORB_FIELDS = 8;

    /**
     * Creates a lightweight, auto-expiring pocket ChronoField (from Chrono Orb).
     * Never records causality history and never persists to world SavedData (zero idle overhead).
     */
    public ChronoField createTemporarySphereField(
            Vec3 center,
            double radius,
            TimeMode mode,
            double scale,
            int durationTicks,
            @Nullable UUID exemptPlayerId
    ) {
        // Enforce a strict cap on simultaneous temporary orb fields per dimension
        int tempCount = 0;
        ChronoField oldestTemp = null;
        for (ChronoField f : savedData.getFieldsMap().values()) {
            if (f.isTemporary()) {
                tempCount++;
                if (oldestTemp == null || f.getCreatedOrder() < oldestTemp.getCreatedOrder()) {
                    oldestTemp = f;
                }
            }
        }
        if (tempCount >= MAX_TEMPORARY_ORB_FIELDS && oldestTemp != null) {
            removeField(oldestTemp.getId());
        }

        long order = savedData.allocateOrder();
        String id = "orb_" + order;
        ChronoField field = ChronoField.createSphere(id, order, center, radius, mode, scale);
        field.setCreativeMode(true);
        field.setTemporaryTicksRemaining(Math.max(20, durationTicks));
        field.setExemptionMode(ExemptionMode.LISTED_ONLY);
        if (exemptPlayerId != null) {
            field.addExemptPlayer(exemptPlayerId);
        }
        savedData.getFieldsMap().put(id, field);
        spatialIndex.indexField(field);
        broadcastFieldSync(field);
        return field;
    }

    public boolean removeField(String id) {
        ChronoField removed = savedData.getFieldsMap().remove(id);
        if (removed == null) return false;
        removed.getCausalityRecorder().releaseRewoundEntities(level);
        removed.getLoopRecorder().stop(level);
        removed.getCausalityRecorder().clear();
        spatialIndex.removeField(removed);
        // Release any entities inside/near the removed field that were tracked by PhaseShiftPhysics
        for (Entity e : level.getEntities((Entity) null, removed.getBoundingBox().inflate(2.5),
                ent -> phaseShiftPhysics.isTracked(ent.getUUID()))) {
            phaseShiftPhysics.updateBoundaryState(e, 1.0, false);
        }
        // Clean up any fields that were linked to the removed field so no dangling links remain
        for (ChronoField other : savedData.getFieldsMap().values()) {
            if (id.equals(other.getLinkedRedstoneFieldId())) {
                other.setLinkedRedstoneFieldId(null);
                other.setRedstoneOverridePower(-1);
                broadcastFieldSync(other);
            }
        }
        savedData.setDirty();
        broadcastFieldRemove(id);
        return true;
    }

    // ---- Synchronized Anchor Chain (Cycle-Safe BFS Propagation) ----

    /**
     * Collects all downstream ChronoFields linked to {@code masterId} directly or transitively
     * (A -> B -> C), guaranteed cycle-safe even if fields were linked in a loop.
     */
    public List<ChronoField> collectChainFollowers(String masterId) {
        List<ChronoField> result = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        visited.add(masterId);
        queue.add(masterId);

        Collection<ChronoField> all = savedData.getFieldsMap().values();
        while (!queue.isEmpty()) {
            String parentId = queue.poll();
            for (ChronoField candidate : all) {
                if (parentId.equals(candidate.getLinkedRedstoneFieldId()) && visited.add(candidate.getId())) {
                    result.add(candidate);
                    queue.add(candidate.getId());
                }
            }
        }
        return result;
    }

    public int countLinkedFollowers(String masterId) {
        int count = 0;
        for (ChronoField f : savedData.getFieldsMap().values()) {
            if (masterId.equals(f.getLinkedRedstoneFieldId())) {
                count++;
            }
        }
        return count;
    }

    /**
     * Propagates Active / Mode (DILATION / STASIS) / TimeScale changes down the synchronized Anchor chain.
     * Does not force LOOP playback onto followers since Loops are local to one Anchor's bounds.
     */
    public void propagateChainModeAndStatus(ChronoField master) {
        List<ChronoField> followers = collectChainFollowers(master.getId());
        if (followers.isEmpty()) return;

        TimeMode masterMode = master.getMode();
        boolean masterActive = master.isActive();
        double masterScale = master.getConfiguredTimeScale();

        for (ChronoField follower : followers) {
            if (!masterActive && follower.getMode() == TimeMode.REWIND) {
                follower.getCausalityRecorder().releaseRewoundEntities(level);
                follower.finishRewind();
            }
            follower.setActive(masterActive);
            if (masterMode == TimeMode.DILATION || masterMode == TimeMode.STASIS) {
                if (follower.getMode() == TimeMode.LOOP) {
                    follower.getLoopRecorder().stop(level);
                }
                if (follower.getMode() == TimeMode.REWIND) {
                    follower.getCausalityRecorder().releaseRewoundEntities(level);
                }
                follower.setMode(masterMode);
                follower.setConfiguredTimeScale(masterScale);
            }
            markDirtyAndSync(follower);
        }
    }

    /**
     * Triggers synchronized Rewind across all Anchors in the chain downstream of {@code master}.
     * Followers with no recorded history are cleanly skipped without altering their state.
     */
    public int propagateChainRewind(ChronoField master, int durationTicks, double speed) {
        List<ChronoField> followers = collectChainFollowers(master.getId());
        int triggered = 0;
        for (ChronoField follower : followers) {
            if (follower.isTemporary()) continue;
            int recorded = follower.getCausalityRecorder().recordedTickCount();
            if (recorded <= 0) continue;
            if (follower.getMode() == TimeMode.LOOP) {
                follower.getLoopRecorder().stop(level);
            }
            follower.setActive(true);
            follower.startRewind(durationTicks, speed);
            markDirtyAndSync(follower);
            triggered++;
        }
        return triggered;
    }

    /**
     * Clears recorded Rewind history across all Anchors in the chain downstream of {@code master}
     * so multi-room checkpoints stay aligned.
     */
    public void propagateChainClearHistory(ChronoField master) {
        for (ChronoField follower : collectChainFollowers(master.getId())) {
            if (follower.getMode() == TimeMode.REWIND) {
                follower.getCausalityRecorder().releaseRewoundEntities(level);
                follower.finishRewind();
            }
            follower.cancelPendingAutoRewind();
            follower.getCausalityRecorder().clear();
            broadcastFieldSync(follower);
        }
    }

    public void reindexField(ChronoField field) {
        spatialIndex.indexField(field);
        savedData.setDirty();
        broadcastFieldSync(field);
    }

    public void markDirtyAndSync(ChronoField field) {
        savedData.setDirty();
        broadcastFieldSync(field);
    }

    // ---- Single-Entity Local Stasis (Phase Caliper) ----

    public void applyLocalEntityStasis(UUID entityId, int durationTicks) {
        int ticks = Math.max(1, durationTicks);
        singleEntityStasis.put(entityId, ticks);
        Entity e = level.getEntity(entityId);
        if (e != null) {
            phaseShiftPhysics.updateBoundaryState(e, 0.0, true);
            broadcastEntityStasis(e, ticks);
        }
    }

    private void broadcastEntityStasis(Entity entity, int remainingTicks) {
        EntityStasisSyncPayload payload = new EntityStasisSyncPayload(entity.getId(), remainingTicks);
        double maxDistSq = 128.0 * 128.0;
        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(entity.position()) <= maxDistSq) {
                ModNetworking.sendToPlayer(player, payload);
            }
        }
    }

    public boolean isEntityInLocalStasis(UUID entityId) {
        return singleEntityStasis.containsKey(entityId);
    }

    public int getLocalStasisRemaining(UUID entityId) {
        return singleEntityStasis.getOrDefault(entityId, 0);
    }

    // ---- Chunk Load/Unload Safety ----

    public void onChunkStatusChanged(ChunkPos chunkPos) {
        List<ChronoField> fields = spatialIndex.getFieldsInChunk(chunkPos.x(), chunkPos.z());
        if (fields == null || fields.isEmpty()) return;
        for (ChronoField field : fields) {
            boolean allLoaded = spatialIndex.areAllFieldChunksLoaded(level, field);
            boolean shouldPause = !allLoaded;
            if (field.isPausedUnloadedChunk() != shouldPause) {
                field.setPausedUnloadedChunk(shouldPause);
                broadcastFieldSync(field);
            }
        }
    }

    // ---- Overlapping Field Resolution ----

    public record ResolvedFieldState(
            @Nullable ChronoField primaryField,
            TimeMode effectiveMode,
            double effectiveScale,
            int ticksToRun
    ) {
        public static final ResolvedFieldState NORMAL = new ResolvedFieldState(null, TimeMode.DILATION, 1.0, 1);
    }

    /**
     * Resolves the effective temporal state at (x, y, z), respecting overlapping field rules,
     * player exemptions, and TargetFilterMode (for entities and blocks).
     * Pass {@code null} for block/fluid/BlockEntity queries (checks {@link ChronoField#affectsBlocks()}).
     * Fast O(1) null check when the chunk has no fields!
     */
    public ResolvedFieldState resolveAt(double x, double y, double z, @Nullable Entity subjectEntity) {
        List<ChronoField> candidates = spatialIndex.getFieldsAtChunkOf(x, z);
        if (candidates == null || candidates.isEmpty()) {
            return ResolvedFieldState.NORMAL;
        }

        ChronoField best = null;
        int matchCount = 0;
        double productScale = 1.0;
        double minScale = Double.POSITIVE_INFINITY;
        double maxScale = Double.NEGATIVE_INFINITY;
        ChronoField newest = null;
        ChronoField stasisOrRewind = null;

        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (!f.isOperational() || !f.contains(x, y, z)) continue;
            if (subjectEntity instanceof Player p) {
                if (f.isPlayerExempt(p)) continue;
            } else if (subjectEntity != null) {
                if (!f.affectsEntity(subjectEntity)) continue;
            } else {
                if (!f.affectsBlocks()) continue;
            }

            matchCount++;
            if (best == null || f.getPriority() > best.getPriority()) {
                best = f;
            }
            if (newest == null || f.getCreatedOrder() > newest.getCreatedOrder()) {
                newest = f;
            }
            double s = f.getEffectiveTimeScale();
            if (f.getMode() == TimeMode.STASIS || f.getMode() == TimeMode.REWIND) {
                if (stasisOrRewind == null || f.getPriority() >= stasisOrRewind.getPriority()) {
                    stasisOrRewind = f;
                }
            }
            if (f.getMode() == TimeMode.DILATION) {
                productScale *= s;
            }
            if (s < minScale) minScale = s;
            if (s > maxScale) maxScale = s;
        }

        if (matchCount == 0 || best == null) {
            return ResolvedFieldState.NORMAL;
        }

        if (matchCount == 1) {
            return new ResolvedFieldState(best, best.getMode(), best.getEffectiveTimeScale(), best.getTicksToRunThisServerTick());
        }

        OverlapRule rule = ChronoFieldConfig.get().getOverlapRule();
        return switch (rule) {
            case NEWEST -> new ResolvedFieldState(newest, newest.getMode(), newest.getEffectiveTimeScale(), newest.getTicksToRunThisServerTick());
            case MIN_SPEED -> {
                ChronoField chosen = stasisOrRewind != null ? stasisOrRewind : best;
                int ticks = minScale <= 0.0 ? 0 : chosen.getTicksToRunThisServerTick();
                yield new ResolvedFieldState(chosen, minScale == 0.0 ? TimeMode.STASIS : chosen.getMode(), minScale, ticks);
            }
            case MAX_SPEED -> {
                int ticks = maxScale <= 0.0 ? 0 : Math.max(1, (int) Math.round(maxScale));
                yield new ResolvedFieldState(best, best.getMode(), maxScale, Math.min(4, ticks));
            }
            case PRIORITY_MULTIPLICATIVE -> {
                // Stasis (0x) and Rewind always override Dilation acceleration!
                if (stasisOrRewind != null) {
                    yield new ResolvedFieldState(stasisOrRewind, stasisOrRewind.getMode(), stasisOrRewind.getEffectiveTimeScale(), 0);
                }
                ChronoFieldConfig cfg = ChronoFieldConfig.get();
                double clamped = Math.max(cfg.minTimeScale, Math.min(cfg.maxTimeScale, productScale));
                int ticks = best.getTicksToRunThisServerTick();
                if (clamped < 1.0 && clamped < best.getEffectiveTimeScale()) {
                    // Use deterministic modulo scaling when multiplied slower than primary field
                    long period = Math.max(1L, Math.round(1.0 / clamped));
                    ticks = (level.getGameTime() % period == 0) ? 1 : 0;
                }
                yield new ResolvedFieldState(best, best.getMode(), clamped, ticks);
            }
        };
    }

    public ResolvedFieldState resolveAtBlock(BlockPos pos) {
        return resolveAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, null);
    }

    public boolean isLoopVirtualAt(BlockPos pos) {
        List<ChronoField> candidates = spatialIndex.getFieldsAtChunkOf(pos);
        if (candidates == null || candidates.isEmpty()) return false;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (f.isOperational()
                    && f.getMode() == TimeMode.LOOP
                    && f.getLoopRecorder().isVirtualAt(pos)
                    && f.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    /** Whether a block placed here would be lost: a playing loop is going to overwrite it. */
    public boolean isOverwrittenByLoop(BlockPos pos) {
        return anyLoopAt(pos, loop -> loop.isOverwrittenByPlayback(pos));
    }

    public boolean isOverdubbedAt(BlockPos pos) {
        return anyLoopAt(pos, LoopRecorder::isOverdubbing);
    }

    private boolean anyLoopAt(BlockPos pos, Predicate<LoopRecorder> test) {
        List<ChronoField> candidates = spatialIndex.getFieldsAtChunkOf(pos);
        if (candidates == null || candidates.isEmpty()) return false;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (f.isOperational() && f.getMode() == TimeMode.LOOP && f.contains(pos) && test.test(f.getLoopRecorder())) {
                return true;
            }
        }
        return false;
    }

    public boolean isInEphemeralLoopAt(double x, double y, double z) {
        List<ChronoField> candidates = spatialIndex.getFieldsAtChunkOf(x, z);
        if (candidates == null || candidates.isEmpty()) return false;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (f.isOperational()
                    && f.getMode() == TimeMode.LOOP
                    && f.getLoopRecorder().isEphemeralActive()
                    && f.contains(x, y, z)) {
                return true;
            }
        }
        return false;
    }

    // ---- Server Tick Lifecycle ----

    public void onStartServerTick() {
        long gameTime = level.getGameTime();

        // Decrement single-entity local stasis timers
        if (!singleEntityStasis.isEmpty()) {
            Iterator<Map.Entry<UUID, Integer>> it = singleEntityStasis.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, Integer> entry = it.next();
                int next = entry.getValue() - 1;
                if (next <= 0) {
                    Entity e = level.getEntity(entry.getKey());
                    if (e != null) {
                        phaseShiftPhysics.updateBoundaryState(e, 1.0, false);
                        broadcastEntityStasis(e, 0);
                    }
                    it.remove();
                } else {
                    entry.setValue(next);
                }
            }
        }

        // Update Chrono-Links: propagate analog redstone ONLY when the source Anchor is in ANALOG_SPEED mode
        // (so Synchronized Anchor Chains in Ignore/Toggle/Rewind Pulse mode never get pinned to 0.05x!)
        for (ChronoField field : savedData.getFieldsMap().values()) {
            String linkedId = field.getLinkedRedstoneFieldId();
            if (linkedId != null) {
                int analogPower = resolveChainAnalogPower(linkedId);
                field.setRedstoneOverridePower(analogPower);
            }
        }

        // Check chunk loaded safety, advance fractional accumulators, open causality tick buckets
        for (ChronoField field : savedData.getFieldsMap().values()) {
            boolean allLoaded = spatialIndex.areAllFieldChunksLoaded(level, field);
            field.setPausedUnloadedChunk(!allLoaded);
            field.advanceTickAccumulator();

            if (field.isOperational() && field.getMode() != TimeMode.REWIND && !field.isTemporary()) {
                field.getCausalityRecorder().beginTick(level, field, gameTime);
            } else if (!field.isOperational() && field.getCausalityRecorder().hasHeldRewoundEntities()) {
                field.getCausalityRecorder().releaseRewoundEntities(level);
            }
        }
    }

    public void onEndServerTick() {
        List<String> expiredTemporaryIds = null;
        for (ChronoField field : savedData.getFieldsMap().values()) {
            if (field.isTemporary() && field.tickTemporaryLifetime()) {
                if (expiredTemporaryIds == null) expiredTemporaryIds = new ArrayList<>(2);
                expiredTemporaryIds.add(field.getId());
                continue;
            }
            // A loop that can no longer run must give the real world back before the player can harvest the fake one
            LoopRecorder loop = field.getLoopRecorder();
            if (loop.getState() != LoopRecorder.State.IDLE && !field.isPausedUnloadedChunk()
                    && (field.getMode() != TimeMode.LOOP || (!field.isOperational() && loop.isEphemeralActive()))) {
                loop.stop(level);
                broadcastFieldSync(field);
            }
            if (field.getMode() == TimeMode.LOOP && field.isOperational()) {
                loop.resumeIfNeeded(level, field);
            }
            loop.restorePending(level);
            if (loop.consumeUnsaved()) savedData.setDirty();
            if (!field.isOperational()) {
                if (field.getCausalityRecorder().hasHeldRewoundEntities()) {
                    field.getCausalityRecorder().releaseRewoundEntities(level);
                }
                continue;
            }

            if (field.getMode() == TimeMode.REWIND) {
                int steps = field.consumeRewindSteps();
                for (int s = 0; s < steps; s++) {
                    boolean isLastStep = (s == steps - 1);
                    TickSnapshot restored = field.getCausalityRecorder().stepRewind(level, field, isLastStep);
                    if (restored == null) {
                        // Buffer exhausted: cleanly release rewound entities & restore post-rewind mode
                        field.getCausalityRecorder().releaseRewoundEntities(level);
                        field.finishRewind();
                        broadcastFieldSync(field);
                        break;
                    }
                    emitRewindFx(field, restored);
                }
                if (field.getRewindRemainingTicks() <= 0 && field.getMode() == TimeMode.REWIND) {
                    field.getCausalityRecorder().releaseRewoundEntities(level);
                    field.finishRewind();
                    broadcastFieldSync(field);
                }
            } else if (!field.isTemporary()) {
                // Commit forward causality snapshot for potential future Rewind (skipped for temporary orbs)
                field.getCausalityRecorder().finishTick(level, field);
            }

            if (field.getMode() == TimeMode.LOOP) {
                field.getLoopRecorder().tick(level, field);
            }

            // Optional Auto-Rewind on Explosion countdown
            int autoRewindHistory = field.tickAutoRewind(level.getGameTime());
            if (autoRewindHistory > 0) {
                double speed = field.getRewindSpeed();
                int durationTicks = Math.max(1, (int) Math.ceil(autoRewindHistory / Math.abs(speed)));
                field.startRewind(durationTicks, speed);
                broadcastFieldSync(field);
                propagateChainRewind(field, durationTicks, speed);
                notifyNearbyPlayers(field.getCenter(), field.getRadius() + 24.0,
                        Component.translatable("message.chronofield.auto_rewind_triggered", field.getId()));
            }
        }

        if (expiredTemporaryIds != null) {
            for (String expiredId : expiredTemporaryIds) {
                removeField(expiredId);
            }
        }

        phaseShiftPhysics.tickCleanup();

        // Resync accumulator / telemetry / loop progress tightly (every 2 ticks) to prevent slow-mo drift
        syncTickCounter++;
        if (syncTickCounter >= 2) {
            syncTickCounter = 0;
            for (ChronoField field : savedData.getFieldsMap().values()) {
                broadcastFieldSync(field);
            }
        }
    }

    private void emitRewindFx(ChronoField field, TickSnapshot restored) {
        if (restored.worldEvents().isEmpty() && restored.blockDeltas().isEmpty()) return;
        Vec3 fxPos = field.getCenter();
        if (!restored.worldEvents().isEmpty()) {
            WorldEventDelta ev = restored.worldEvents().getFirst();
            fxPos = Vec3.atCenterOf(ev.pos());
        } else if (!restored.blockDeltas().isEmpty()) {
            fxPos = Vec3.atCenterOf(restored.blockDeltas().getFirst().pos());
        }
        RewindEffectPayload payload = new RewindEffectPayload(
                field.getId(), fxPos.x, fxPos.y, fxPos.z,
                Math.min(24, Math.max(4, restored.blockDeltas().size() * 2 + restored.entityFrames().size()))
        );
        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(fxPos) <= 128.0 * 128.0) {
                ModNetworking.sendToPlayer(player, payload);
            }
        }
    }

    private int resolveChainAnalogPower(String sourceId) {
        Set<String> visited = new HashSet<>();
        String currentId = sourceId;
        while (currentId != null && visited.add(currentId)) {
            ChronoField source = savedData.getFieldsMap().get(currentId);
            if (source == null) return -1;
            if (source.getAnchorPos() != null && level.isLoaded(source.getAnchorPos())) {
                BlockEntity be = level.getBlockEntity(source.getAnchorPos());
                if (be instanceof ChronoAnchorBlockEntity anchor
                        && anchor.getRedstoneMode() == ChronoAnchorBlockEntity.REDSTONE_ANALOG_SPEED) {
                    return level.getBestNeighborSignal(source.getAnchorPos());
                }
            }
            currentId = source.getLinkedRedstoneFieldId();
        }
        return -1;
    }

    private void notifyNearbyPlayers(Vec3 pos, double range, Component message) {
        double rangeSq = range * range;
        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(pos) <= rangeSq) {
                player.sendOverlayMessage(message);
            }
        }
    }

    // ---- Multiplayer Networking Sync ----

    public void syncAllToPlayer(ServerPlayer player) {
        for (ChronoField field : savedData.getFieldsMap().values()) {
            ModNetworking.sendToPlayer(player, FieldSyncPayload.fromField(
                    level.dimension(), field, field.isPlayerExempt(player), countLinkedFollowers(field.getId())));
        }
    }

    public void broadcastFieldSync(ChronoField field) {
        ResourceKey<Level> dim = level.dimension();
        int followers = countLinkedFollowers(field.getId());
        double maxDistSq = Math.pow(field.getRadius() + 128.0, 2);
        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(field.getCenter()) <= maxDistSq) {
                ModNetworking.sendToPlayer(player, FieldSyncPayload.fromField(dim, field, field.isPlayerExempt(player), followers));
            }
        }
    }

    public void broadcastFieldRemove(String fieldId) {
        FieldRemovePayload payload = new FieldRemovePayload(level.dimension(), fieldId);
        for (ServerPlayer player : level.players()) {
            ModNetworking.sendToPlayer(player, payload);
        }
    }
}
