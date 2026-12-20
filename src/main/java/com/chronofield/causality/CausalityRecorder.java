package com.chronofield.causality;

import com.chronofield.core.HeldMotion;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.TimeMode;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.mixin.AbstractArrowAccessor;
import com.chronofield.mixin.LivingEntityAccessor;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.watch.PocketWatchRewinder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded circular Delta-RingBuffer for Causal Rewind (-0.5x to -2.0x).
 * - Captures entity states at the START of each tick (beginTick) so both BlockDelta.oldState
 *   and EntityFrame represent the exact same causal instant (start of tick T).
 * - Tracks entity birth ticks (entityFirstRecordedTick) ONLY for genuinely newly created entities
 *   (tickCount <= 2) so pre-existing mobs that merely walk into the field are never deleted on Rewind,
 *   while ignited PrimedTnt, fired Arrows, dropped ItemEntities, FallingBlocks, ExperienceOrbs, and
 *   converted/split mobs cleanly un-create on the exact tick before they spawned!
 * - Properly resurrects dead/dying mobs (clearing LivingEntity.dead, deathTime, hurtTime),
 *   teleports non-exempt ServerPlayers cleanly, and un-sticks rewound arrows from blocks.
 */
public final class CausalityRecorder {
    private final Deque<TickSnapshot> ringBuffer = new ArrayDeque<>();
    private final Map<UUID, EntityFrame> lastKnownEntitySnapshots = new HashMap<>();
    private final Set<UUID> seenEntitiesWithNbt = new HashSet<>();
    // Maps entity UUID -> the gameTime when it was born inside the field AFTER history started
    // (Long.MIN_VALUE means the entity already existed before entering/recording -> never despawn it)
    private final Map<UUID, Long> entityFirstRecordedTick = new HashMap<>();
    private final Map<UUID, Long> entityLastSeenTick = new HashMap<>();
    private final Map<UUID, Vec3> pendingReleaseVelocities = new HashMap<>();
    private final Map<UUID, Boolean> savedNoGravityBeforeRewind = new HashMap<>();
    private final CausalityLedger ledger = new CausalityLedger();

    @Nullable
    private TickSnapshot currentTickSnapshot;
    private long lastGameTime = 0L;
    private int totalEstimatedBytes = 0;
    private int maxTicksOverride = 0; // 0 = use global config default
    private boolean applyingRewind = false;

    public boolean isApplyingRewind() {
        return applyingRewind;
    }

    public int getMaxTicks() {
        int defaultTicks = Math.max(20, ChronoFieldConfig.get().maxRingBufferTicks);
        return maxTicksOverride > 0 ? maxTicksOverride : defaultTicks;
    }

    public void setMaxTicks(int maxTicks) {
        this.maxTicksOverride = Math.clamp(maxTicks, 20, 3600);
        enforceBudgets();
    }

    public boolean hasHeldRewoundEntities() {
        return !pendingReleaseVelocities.isEmpty() || !savedNoGravityBeforeRewind.isEmpty();
    }

    public CausalityLedger ledger() {
        return ledger;
    }

    public int recordedTickCount() {
        return ringBuffer.size();
    }

    public int estimatedBytes() {
        return totalEstimatedBytes;
    }

    /**
     * Opens a new tick snapshot at the START of a server tick and captures all entities inside
     * the field at start-of-tick so BlockDeltas (oldState) and EntityFrames share the exact same
     * causal timestamp.
     */
    public void beginTick(ServerLevel level, ChronoField field, long gameTime) {
        this.lastGameTime = gameTime;
        if (applyingRewind) return;

        // Preserve any pre-tick block deltas recorded by player packets/commands before START_LEVEL_TICK!
        if (currentTickSnapshot == null) {
            currentTickSnapshot = new TickSnapshot(gameTime);
        } else {
            currentTickSnapshot.setGameTime(gameTime);
        }
        captureEntitiesIntoSnapshot(level, field, currentTickSnapshot);
    }

    public void beginTick(long gameTime) {
        this.lastGameTime = gameTime;
        if (currentTickSnapshot == null) {
            currentTickSnapshot = new TickSnapshot(gameTime);
        } else {
            currentTickSnapshot.setGameTime(gameTime);
        }
    }

    private void captureEntitiesIntoSnapshot(ServerLevel level, ChronoField field, TickSnapshot snapshot) {
        boolean hasPriorHistory = !ringBuffer.isEmpty();
        long snapTime = snapshot.gameTime();

        AABB box = field.getBoundingBox();
        List<Entity> entities = level.getEntities((Entity) null, box, e ->
                !(e instanceof EchoPhantomEntity)
                        && !e.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                        && !ModEnchantments.hasTemporalProtection(e)
                        && !isPlayerDrop(e)
                        && field.contains(e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ())
                        && (e instanceof Player p ? !field.isPlayerExempt(p) : field.affectsEntity(e))
        );

        for (Entity entity : entities) {
            // Entities with tickCount == 0 were just spawned by pre-tick packets/commands in this very tick
            // (e.g. PrimedTnt from flint & steel, dropped ItemEntity from breaking a block).
            // Defer recording them to the next tick (tickCount == 1) so rewinding to this tick both
            // restores the pre-mutation block AND cleanly despawns the spawned entity!
            if (hasPriorHistory && !(entity instanceof Player) && entity.tickCount == 0) {
                continue;
            }
            UUID id = entity.getUUID();
            boolean shouldUncreateBeforeFirstSeen = shouldDespawnWhenRewoundPastOrigin(entity);
            entityFirstRecordedTick.putIfAbsent(
                    id,
                    (hasPriorHistory && shouldUncreateBeforeFirstSeen) ? snapTime : Long.MIN_VALUE
            );
            entityLastSeenTick.put(id, snapTime);

            boolean isAliveTemplate = !(entity instanceof LivingEntity living)
                    || (living.isAlive() && !living.isDeadOrDying());
            boolean needNbt = !(entity instanceof Player) && isAliveTemplate && !seenEntitiesWithNbt.contains(id);

            EntityFrame frame = EntityFrame.capture(entity, needNbt);
            if (needNbt && frame.hasRespawnNbt()) {
                // Never bake a temporary Stasis NoGravity=true lock into the respawn NBT template!
                boolean origNoGrav = ChronoFieldManager.get(level).getPhaseShiftPhysics().getOriginalNoGravity(entity);
                CompoundTag rawNbt = frame.rawRespawnNbt();
                if (!origNoGrav && rawNbt != null && rawNbt.getBooleanOr("NoGravity", false)) {
                    rawNbt.remove("NoGravity");
                }
                seenEntitiesWithNbt.add(id);
                lastKnownEntitySnapshots.put(id, frame);
            } else if (!lastKnownEntitySnapshots.containsKey(id)) {
                lastKnownEntitySnapshots.put(id, frame);
            }
            snapshot.addEntityFrame(frame);
        }
    }

    /**
     * Determines whether an entity appearing in the field after history started should be causally
     * un-created (despawned) once Rewind steps back past its first recorded tick:
     * - Disposable Projectiles (Arrows, SpectralArrows, Fireballs, Snowballs, etc. — excluding player Tridents)
     *   ALWAYS un-create when rewound back to their spawn/entry point, even if fired from outside the field!
     * - Other entities (PrimedTnt, FallingBlocks, ItemEntities, XP orbs, split/converted mobs) un-create
     *   if they were newly born inside the field (low tickCount).
     */
    private static boolean shouldDespawnWhenRewoundPastOrigin(Entity entity) {
        if (entity instanceof Player) return false;
        if (entity instanceof Projectile && !(entity instanceof ThrownTrident)) {
            return true;
        }
        if (entity instanceof PrimedTnt || entity instanceof FallingBlockEntity
                || entity instanceof ItemEntity || entity instanceof ExperienceOrb) {
            return entity.tickCount <= 3;
        }
        return entity.tickCount <= 2;
    }

    public void flushPendingSnapshot() {
        TickSnapshot pending = currentTickSnapshot;
        currentTickSnapshot = null;
        if (pending != null && !pending.isEmpty()) {
            ringBuffer.addLast(pending);
            totalEstimatedBytes += pending.estimatedBytes();
            enforceBudgets();
        }
    }

    public void recordBlockDelta(
            BlockPos pos,
            BlockState oldState,
            BlockState newState,
            @Nullable CompoundTag oldBeNbt,
            @Nullable CompoundTag newBeNbt
    ) {
        if (applyingRewind) return;
        if (oldState.equals(newState) && oldBeNbt == null && newBeNbt == null) return;
        if (oldState.is(ChronoFieldTags.IMMUNE_BLOCKS) || newState.is(ChronoFieldTags.IMMUNE_BLOCKS)) return;

        if (currentTickSnapshot == null) {
            currentTickSnapshot = new TickSnapshot(lastGameTime);
        }

        currentTickSnapshot.addBlockDelta(new BlockDelta(pos, oldState, newState, oldBeNbt, newBeNbt));
        if (!oldState.isAir() && newState.isAir()) {
            currentTickSnapshot.addWorldEvent(new WorldEventDelta(
                    WorldEventDelta.EventType.BLOCK_BREAK, pos, Block.getId(oldState)
            ));
        } else if (oldState.isAir() && !newState.isAir()) {
            currentTickSnapshot.addWorldEvent(new WorldEventDelta(
                    WorldEventDelta.EventType.BLOCK_PLACE, pos, Block.getId(newState)
            ));
        }
    }

    public void recordExplosionEvent(BlockPos center) {
        if (applyingRewind) return;
        if (currentTickSnapshot == null) {
            currentTickSnapshot = new TickSnapshot(lastGameTime);
        }
        currentTickSnapshot.addWorldEvent(new WorldEventDelta(WorldEventDelta.EventType.EXPLOSION, center, 0));
    }

    public void finishTick(ServerLevel level, ChronoField field) {
        if (applyingRewind || currentTickSnapshot == null) return;

        TickSnapshot snap = currentTickSnapshot;
        currentTickSnapshot = null;

        // In Stasis, time inside the field is frozen (0.0x). Do not overwrite the Rewind history buffer
        // with hundreds of identical unchanged frozen frames unless a block/event/entity actually changed!
        if (field.getMode() == TimeMode.STASIS && isUnchangedSinceLast(snap)) {
            return;
        }

        ringBuffer.addLast(snap);
        totalEstimatedBytes += snap.estimatedBytes();

        enforceBudgets();
    }

    private boolean isUnchangedSinceLast(TickSnapshot snap) {
        if (!snap.blockDeltas().isEmpty() || !snap.worldEvents().isEmpty() || !snap.itemMerges().isEmpty()) {
            return false;
        }
        TickSnapshot prev = ringBuffer.peekLast();
        if (prev == null) {
            return false;
        }
        List<EntityFrame> prevFrames = prev.entityFrames();
        List<EntityFrame> curFrames = snap.entityFrames();
        if (prevFrames.size() != curFrames.size()) {
            return false;
        }
        if (curFrames.isEmpty()) {
            return true;
        }
        // Fast path: in Stasis, level.getEntities almost always returns entities in identical order (zero allocation!)
        boolean sameOrder = true;
        for (int i = 0; i < curFrames.size(); i++) {
            EntityFrame cf = curFrames.get(i);
            EntityFrame pf = prevFrames.get(i);
            if (!cf.entityId().equals(pf.entityId())) {
                sameOrder = false;
                break;
            }
            if (!cf.hasSamePoseAs(pf)) {
                return false;
            }
        }
        if (sameOrder) {
            return true;
        }
        Map<UUID, EntityFrame> prevById = new HashMap<>(prevFrames.size() * 2);
        for (EntityFrame pf : prevFrames) {
            prevById.put(pf.entityId(), pf);
        }
        for (EntityFrame cf : curFrames) {
            EntityFrame pf = prevById.get(cf.entityId());
            if (pf == null || !cf.hasSamePoseAs(pf)) {
                return false;
            }
        }
        return true;
    }

    private void enforceBudgets() {
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        int defaultMaxTicks = Math.max(20, cfg.maxRingBufferTicks);
        int maxTicks = getMaxTicks();
        long baseBytes = Math.max(65536L, cfg.maxRingBufferBytes);
        long scaleMultiplier = Math.max(1L, (maxTicks + defaultMaxTicks - 1L) / defaultMaxTicks);
        int maxBytes = (int) Math.min(32L * 1024L * 1024L, baseBytes * scaleMultiplier);

        boolean evictedAny = false;
        while (ringBuffer.size() > maxTicks || (totalEstimatedBytes > maxBytes && ringBuffer.size() > 20)) {
            TickSnapshot evicted = ringBuffer.pollFirst();
            if (evicted != null) {
                totalEstimatedBytes = Math.max(0, totalEstimatedBytes - evicted.estimatedBytes());
                evictedAny = true;
            }
        }

        TickSnapshot oldest = ringBuffer.peekFirst();
        if (oldest != null) {
            long minTime = oldest.gameTime();
            ledger.pruneBefore(minTime);
            // Prune cached entity metadata that no longer appears in any retained snapshot
            if (evictedAny && !entityLastSeenTick.isEmpty()) {
                var it = entityLastSeenTick.entrySet().iterator();
                while (it.hasNext()) {
                    var entry = it.next();
                    if (entry.getValue() < minTime) {
                        UUID id = entry.getKey();
                        if (!pendingReleaseVelocities.containsKey(id) && !savedNoGravityBeforeRewind.containsKey(id)) {
                            it.remove();
                            lastKnownEntitySnapshots.remove(id);
                            seenEntitiesWithNbt.remove(id);
                            entityFirstRecordedTick.remove(id);
                        }
                    }
                }
            }
        }
    }

    /**
     * Steps one tick backwards in causality:
     * 1. Restores mutated blocks & BlockEntities in reverse order.
     * 2. Despawns entities that were born AFTER this snapshot's gameTime (e.g. PrimedTnt after
     *    rewinding past ignition, fired Arrows, explosion-dropped ItemEntities, FallingBlocks, XP orbs).
     * 3. Restores entity trajectories, velocities, health, fuse, and respawns destroyed entities.
     */
    @Nullable
    public TickSnapshot stepRewind(ServerLevel level, ChronoField field, boolean broadcastSync) {
        TickSnapshot snapshot = ringBuffer.pollLast();
        if (snapshot == null) {
            return null;
        }
        totalEstimatedBytes = Math.max(0, totalEstimatedBytes - snapshot.estimatedBytes());

        applyingRewind = true;
        try {
            long targetTime = snapshot.gameTime();

            // 1. Restore blocks in reverse order of mutation within the tick
            List<BlockDelta> deltas = snapshot.blockDeltas();
            for (int i = deltas.size() - 1; i >= 0; i--) {
                BlockDelta delta = deltas.get(i);
                BlockPos pos = delta.pos();
                if (!level.isLoaded(pos)) continue;
                if (delta.oldState().is(ChronoFieldTags.IMMUNE_BLOCKS)) continue;

                level.setBlock(
                        pos,
                        delta.oldState(),
                        Block.UPDATE_CLIENTS
                                | Block.UPDATE_KNOWN_SHAPE
                                | Block.UPDATE_SUPPRESS_DROPS
                                | Block.UPDATE_SKIP_ON_PLACE
                                | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS
                );

                CompoundTag oldBeNbt = delta.oldBlockEntityNbt();
                if (oldBeNbt != null) {
                    BlockEntity be = level.getBlockEntity(pos);
                    if (be != null) {
                        try {
                            var input = TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), oldBeNbt);
                            be.loadWithComponents(input);
                            if (be instanceof Container container) {
                                boolean wasBroken = !delta.newState().hasBlockEntity();
                                ledger.reconcileRestoredContainer(level, pos, container, targetTime, wasBroken);
                            }
                            be.setChanged();
                            level.sendBlockUpdated(pos, delta.oldState(), delta.oldState(), Block.UPDATE_CLIENTS);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }

            // 2. Despawn entities that were spawned AFTER targetTime (causal un-creation!)
            Set<UUID> presentInSnapshot = new HashSet<>();
            for (EntityFrame frame : snapshot.entityFrames()) {
                presentInSnapshot.add(frame.entityId());
            }

            AABB searchBox = field.getBoundingBox().inflate(3.0);
            List<Entity> currentEntities = level.getEntities((Entity) null, searchBox, e ->
                    !(e instanceof Player)
                            && !(e instanceof EchoPhantomEntity)
                            && !e.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                            && !ModEnchantments.hasTemporalProtection(e)
                            && !isPlayerDrop(e)
                            && field.affectsEntity(e)
            );
            for (Entity existing : currentEntities) {
                UUID id = existing.getUUID();
                if (presentInSnapshot.contains(id)) continue;

                Long birthTime = entityFirstRecordedTick.get(id);
                boolean bornAfterTarget = birthTime != null && birthTime > targetTime;
                boolean transientAfterTarget = isTransientCausalEntity(existing)
                        && (birthTime == null || birthTime > targetTime)
                        && field.contains(existing.getX(), existing.getY() + existing.getBbHeight() * 0.5, existing.getZ());

                if (bornAfterTarget || transientAfterTarget) {
                    discardCausallyUncreated(id, existing);
                }
            }
            // Also check any rewound entities tracked in pendingReleaseVelocities (even if right on the field edge)
            if (!pendingReleaseVelocities.isEmpty()) {
                var it = pendingReleaseVelocities.keySet().iterator();
                while (it.hasNext()) {
                    UUID id = it.next();
                    if (presentInSnapshot.contains(id)) continue;
                    Long birthTime = entityFirstRecordedTick.get(id);
                    if (birthTime != null && birthTime > targetTime) {
                        Entity e = level.getEntity(id);
                        it.remove();
                        savedNoGravityBeforeRewind.remove(id);
                        entityFirstRecordedTick.remove(id);
                        entityLastSeenTick.remove(id);
                        seenEntitiesWithNbt.remove(id);
                        lastKnownEntitySnapshots.remove(id);
                        if (e != null && !e.isRemoved()) {
                            e.discard();
                        }
                    }
                }
            }

            // Also un-create transient entities (e.g. spilled items carried away by water) born after targetTime
            if (!entityFirstRecordedTick.isEmpty()) {
                var bit = entityFirstRecordedTick.entrySet().iterator();
                while (bit.hasNext()) {
                    var entry = bit.next();
                    long birth = entry.getValue();
                    if (birth <= targetTime) continue;
                    UUID id = entry.getKey();
                    if (presentInSnapshot.contains(id)) continue;
                    Entity e = level.getEntity(id);
                    if (e != null && !e.isRemoved() && !isPlayerDrop(e) && isTransientCausalEntity(e)) {
                        bit.remove();
                        pendingReleaseVelocities.remove(id);
                        savedNoGravityBeforeRewind.remove(id);
                        entityLastSeenTick.remove(id);
                        seenEntitiesWithNbt.remove(id);
                        lastKnownEntitySnapshots.remove(id);
                        e.discard();
                    }
                }
            }

            // 3. Restore entity trajectories, velocities, health, fuse, and destroyed entities
            Set<UUID> respawnedThisStep = snapshot.itemMerges().isEmpty() ? null : new HashSet<>();
            for (EntityFrame frame : snapshot.entityFrames()) {
                if (restoreEntityFrame(level, field, frame, targetTime, broadcastSync) && respawnedThisStep != null) {
                    respawnedThisStep.add(frame.entityId());
                }
            }
            if (!snapshot.itemMerges().isEmpty()) {
                unmergeItems(level, snapshot.itemMerges(), respawnedThisStep);
            }

            return snapshot;
        } finally {
            applyingRewind = false;
        }
    }

    private void discardCausallyUncreated(UUID id, Entity existing) {
        pendingReleaseVelocities.remove(id);
        savedNoGravityBeforeRewind.remove(id);
        entityFirstRecordedTick.remove(id);
        entityLastSeenTick.remove(id);
        seenEntitiesWithNbt.remove(id);
        lastKnownEntitySnapshots.remove(id);
        existing.discard();
    }

    private static boolean isTransientCausalEntity(Entity entity) {
        return entity instanceof PrimedTnt
                || entity instanceof ItemEntity
                || entity instanceof FallingBlockEntity
                || entity instanceof ExperienceOrb
                || (entity instanceof Projectile && !(entity instanceof ThrownTrident));
    }

    /** Items a player let go of belong to that player: rewinding neither moves nor removes them. */
    private static boolean isPlayerDrop(Entity entity) {
        return entity.entityTags().contains(ChronoFieldTags.PLAYER_DROP);
    }

    /** Splits stacks that merged during the rewound tick, without ever adding to the total. */
    private static void unmergeItems(ServerLevel level, List<ItemMerge> merges, @Nullable Set<UUID> respawnedThisStep) {
        for (int i = merges.size() - 1; i >= 0; i--) {
            ItemMerge merge = merges.get(i);
            if (!(level.getEntity(merge.from()) instanceof ItemEntity from) || from.isRemoved()) continue;
            if (level.getEntity(merge.into()) instanceof ItemEntity into && !into.isRemoved()) {
                int intoCount = into.getItem().getCount();
                if (intoCount == merge.intoAfter()
                        && (merge.fromAfter() == 0 || from.getItem().getCount() == merge.fromAfter())) {
                    setCount(into, merge.intoBefore());
                    setCount(from, merge.fromBefore());
                    continue;
                }
                // If into was also destroyed in the same tick and freshly respawned at its pre-merge count, keep both
                if (respawnedThisStep != null && respawnedThisStep.contains(merge.into())
                        && intoCount == merge.intoBefore() && merge.fromAfter() == 0) {
                    setCount(from, merge.fromBefore());
                    continue;
                }
            }
            if (merge.fromAfter() == 0) {
                // Its items are still counted elsewhere (or were taken): it must not come back as well
                from.discard();
            }
        }
    }

    private static void setCount(ItemEntity entity, int count) {
        ItemStack stack = entity.getItem().copy();
        stack.setCount(count);
        entity.setItem(stack);
    }

    /** Whether this field's history holds the entity. */
    public boolean tracks(UUID entityId) {
        return entityFirstRecordedTick.containsKey(entityId);
    }

    public void recordItemMerge(ItemMerge merge) {
        if (applyingRewind) return;
        if (currentTickSnapshot == null) {
            currentTickSnapshot = new TickSnapshot(lastGameTime);
        }
        currentTickSnapshot.addItemMerge(merge);
    }

    /** The motion an entity gets back once the rewind lets go of it, or null if it is not held. */
    @Nullable
    public HeldMotion heldMotion(UUID entityId) {
        Boolean noGravity = savedNoGravityBeforeRewind.get(entityId);
        if (noGravity == null) return null;
        return new HeldMotion(pendingReleaseVelocities.getOrDefault(entityId, Vec3.ZERO), noGravity);
    }

    /** Throws the history away, first letting go of anything a running rewind is holding. */
    public void forget(ServerLevel level) {
        releaseRewoundEntities(level);
        clear();
    }

    /** @return true if the entity was freshly respawned from NBT in this step */
    private boolean restoreEntityFrame(
            ServerLevel level, ChronoField field, EntityFrame frame, long targetTime, boolean broadcastSync
    ) {
        Entity existing = level.getEntity(frame.entityId());

        if (existing == null) {
            // Do not respawn a dead/dying mob on frames where it was already in its death animation;
            // wait until Rewind reaches a frame where it was alive!
            if (!frame.alive()) return false;

            EntityFrame nbtCarrier = frame.hasRespawnNbt() ? frame : lastKnownEntitySnapshots.get(frame.entityId());
            CompoundTag respawnTag = nbtCarrier != null ? nbtCarrier.rawRespawnNbt() : null;
            if (respawnTag == null) return false;

            EntityType<?> entityType = BuiltInRegistries.ENTITY_TYPE.getValue(frame.entityTypeId());
            if (entityType == null || entityType == EntityTypes.PLAYER
                    || BuiltInRegistries.ENTITY_TYPE.wrapAsHolder(entityType).is(ChronoFieldTags.IMMUNE_ENTITIES)) {
                return false;
            }

            // Experience and arrows somebody collected are theirs; respawning them would duplicate them
            if (entityType == EntityTypes.EXPERIENCE_ORB || ledger.wasConsumed(frame.entityId())) {
                return false;
            }
            if (entityType == EntityTypes.ITEM && ledger.wasEntityPickedUp(frame.entityId())) {
                ItemStack reconstructed = extractItemStackFromNbt(level, respawnTag);
                if (reconstructed.isEmpty()) return false;
                reconstructed.setCount(Math.max(1, frame.specialState()));
                if (!ledger.allowItemEntityRespawn(level, frame.entityId(), reconstructed)) {
                    return false;
                }
            }

            try {
                var input = TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), respawnTag);
                Optional<Entity> recreated = EntityType.create(entityType, input, level, EntitySpawnReason.LOAD);
                if (recreated.isPresent()) {
                    Entity spawned = recreated.get();
                    spawned.setUUID(frame.entityId());
                    spawned.absSnapTo(frame.x(), frame.y(), frame.z(), frame.yRot(), frame.xRot());
                    spawned.setYHeadRot(frame.yHeadRot());
                    if (spawned instanceof LivingEntity living) {
                        living.setYBodyRot(frame.yRot());
                    }
                    if (spawned instanceof FallingBlockEntity falling && falling.time <= 0) {
                        falling.time = 1;
                    }
                    if (spawned instanceof ItemEntity item && frame.specialState() > 0) {
                        setCount(item, frame.specialState());
                    }
                    ledger.reconcileRestoredEntity(level, spawned, targetTime);
                    applyFrameToEntity(level, spawned, frame, false);
                    level.addFreshEntity(spawned);
                    if (spawned instanceof LivingEntity) {
                        level.getChunkSource().sendToTrackingPlayers(
                                spawned, new ClientboundRotateHeadPacket(spawned, Mth.packDegrees(frame.yHeadRot()))
                        );
                    }
                    return true;
                }
            } catch (Exception ignored) {
            }
            return false;
        }

        if (existing instanceof Player p) {
            if (field.isPlayerExempt(p)) {
                return false;
            }
            if (p instanceof ServerPlayer serverPlayer) {
                applyFrameToPlayer(serverPlayer, frame);
            }
            return false;
        }
        if (ModEnchantments.hasTemporalProtection(existing)) {
            return false;
        }
        applyFrameToEntity(level, existing, frame, broadcastSync);
        return false;
    }

    private void applyFrameToPlayer(ServerPlayer player, EntityFrame frame) {
        if (player.isDeadOrDying() || PocketWatchRewinder.isRewinding(player.getUUID())) return;
        if (player.isPassenger()) player.stopRiding();
        if (player.isSleeping()) player.stopSleeping();
        player.stopFallFlying();
        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0.0;
        player.setRemainingFireTicks(frame.fireTicks());
        if (frame.health() > 0.0f) {
            player.setHealth(Math.min(player.getMaxHealth(), frame.health()));
        }
        if (player.connection != null) {
            player.connection.resetFlyingTicks();
            player.connection.teleport(frame.x(), frame.y(), frame.z(), frame.yRot(), frame.xRot());
        }
    }

    private void applyFrameToEntity(ServerLevel level, Entity entity, EntityFrame frame, boolean broadcastSync) {
        UUID id = entity.getUUID();
        if (!savedNoGravityBeforeRewind.containsKey(id)) {
            var physics = ChronoFieldManager.get(level).getPhaseShiftPhysics();
            savedNoGravityBeforeRewind.put(id, physics.getOriginalNoGravity(entity));
            physics.releaseControlToRewind(id);
        }
        pendingReleaseVelocities.put(id, new Vec3(frame.vx(), frame.vy(), frame.vz()));

        entity.setPos(frame.x(), frame.y(), frame.z());
        entity.setYRot(frame.yRot());
        entity.setXRot(frame.xRot());
        entity.setYHeadRot(frame.yHeadRot());
        entity.setNoGravity(true);
        entity.setDeltaMovement(Vec3.ZERO);
        entity.fallDistance = 0.0;
        entity.setRemainingFireTicks(frame.fireTicks());
        entity.setSharedFlagOnFire(frame.fireTicks() > 0);

        if (entity instanceof AbstractArrow arrow) {
            double speedSq = frame.vx() * frame.vx() + frame.vy() * frame.vy() + frame.vz() * frame.vz();
            if (speedSq > 0.001) {
                ((AbstractArrowAccessor) arrow).chronofield$setInGround(false);
            }
        }

        if (entity instanceof LivingEntity living && frame.health() > 0.0f) {
            // Clear LivingEntity.dead so resurrected mobs never re-trigger tickDeath() after Rewind!
            ((LivingEntityAccessor) living).chronofield$setDead(false);
            living.setHealth(Math.min(living.getMaxHealth(), frame.health()));
            living.hurtTime = 0;
            living.deathTime = 0;
            living.setYBodyRot(frame.yRot());
        }
        if (entity instanceof Creeper creeper) {
            creeper.setSwellDir(-1);
        }
        if (entity instanceof PrimedTnt tnt && frame.specialState() > 0) {
            tnt.setFuse(frame.specialState());
        }

        if (broadcastSync) {
            level.getChunkSource().sendToTrackingPlayers(entity, ClientboundEntityPositionSyncPacket.of(entity));
            if (entity instanceof LivingEntity) {
                level.getChunkSource().sendToTrackingPlayers(
                        entity, new ClientboundRotateHeadPacket(entity, Mth.packDegrees(frame.yHeadRot()))
                );
            }
        }
    }

    public void releaseRewoundEntities(ServerLevel level) {
        if (pendingReleaseVelocities.isEmpty() && savedNoGravityBeforeRewind.isEmpty()) return;
        for (Map.Entry<UUID, Vec3> entry : pendingReleaseVelocities.entrySet()) {
            Entity entity = level.getEntity(entry.getKey());
            if (entity == null || entity.isRemoved()) continue;
            boolean origNoGrav = savedNoGravityBeforeRewind.getOrDefault(entry.getKey(), false);
            Vec3 releaseVel = entry.getValue();
            entity.setNoGravity(origNoGrav);
            entity.setDeltaMovement(releaseVel);
            if (entity instanceof AbstractArrow arrow) {
                // Ensure mid-air arrows never remain stuck with inGround=true when released
                if (releaseVel.lengthSqr() > 0.001 || level.getBlockState(arrow.blockPosition()).isAir()) {
                    ((AbstractArrowAccessor) arrow).chronofield$setInGround(false);
                }
            }
            entity.needsSync = true;
            // Force ClientboundSetEntityMotionPacket even if releaseVel equals ServerEntity.lastSentMovement!
            entity.syncVelocity = true;
        }
        pendingReleaseVelocities.clear();
        savedNoGravityBeforeRewind.clear();
    }

    private static ItemStack extractItemStackFromNbt(ServerLevel level, CompoundTag entityTag) {
        try {
            var input = TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), entityTag);
            Optional<Entity> temp = EntityType.create(EntityTypes.ITEM, input, level, EntitySpawnReason.LOAD);
            if (temp.isPresent() && temp.get() instanceof ItemEntity itemEntity) {
                return itemEntity.getItem().copy();
            }
        } catch (Exception ignored) {
        }
        return ItemStack.EMPTY;
    }

    public void clear() {
        ringBuffer.clear();
        lastKnownEntitySnapshots.clear();
        seenEntitiesWithNbt.clear();
        entityFirstRecordedTick.clear();
        entityLastSeenTick.clear();
        pendingReleaseVelocities.clear();
        savedNoGravityBeforeRewind.clear();
        ledger.clear();
        currentTickSnapshot = null;
        totalEstimatedBytes = 0;
    }
}
