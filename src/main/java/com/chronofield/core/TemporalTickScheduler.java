package com.chronofield.core;

import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.ChronoRuneBlockEntity;
import com.chronofield.block.FluxRelayBlockEntity;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.causality.ItemMerge;
import com.chronofield.feature.EchoVials;
import com.chronofield.feature.ProjectileHistory;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.loop.LoopRecorder;
import com.chronofield.loop.WorkerAction;
import com.chronofield.loop.WorkerExecutor;
import com.chronofield.mixin.CompoundContainerAccessor;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import com.chronofield.watch.PocketWatchRewinder;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.SteppedInterpolationTracker;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Central Temporal Tick Engine called by Mixin injection points:
 * - ServerLevel#tickChunk (Random ticks)
 * - ServerLevel#tickBlock & ServerLevel#tickFluid (Scheduled ticks)
 * - ServerLevel#tickNonPassenger (Entity ticks)
 * - Level#tickBlockEntities (BlockEntity ticks)
 * - Level#setBlock (Causality Delta recording)
 * Includes re-entrancy guards and per-field nanosecond TPS budget accounting.
 */
public final class TemporalTickScheduler {
    private static final ThreadLocal<Boolean> IN_EXTRA_ENTITY_TICK = ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<Boolean> IN_TICK_DEFERRAL = ThreadLocal.withInitial(() -> false);
    private record PendingPlacement(UUID playerId, BlockPos targetPos, ItemStack refund, boolean consumed) {}
    private static final ThreadLocal<PendingPlacement> PENDING_PLACEMENT = new ThreadLocal<>();
    private static final Identifier TEMPORAL_ACCEL_ATTACK_ID = ModRegistry.id("temporal_accel_attack");
    private static final Identifier TEMPORAL_ACCEL_BREAK_ID = ModRegistry.id("temporal_accel_break");

    /**
     * Optional client-side hook registered by ChronoFieldClient to evaluate BlockEntity ticks on ClientLevel
     * without introducing a hard dependency on client-only classes in main sourceSet.
     */
    @FunctionalInterface
    public interface ClientBlockEntityTickEvaluator {
        int evaluate(Level level, BlockPos pos);
    }

    private static volatile ClientBlockEntityTickEvaluator clientBlockEntityEvaluator;

    public static void setClientBlockEntityEvaluator(ClientBlockEntityTickEvaluator evaluator) {
        clientBlockEntityEvaluator = evaluator;
    }

    private TemporalTickScheduler() {}

    /**
     * Evaluates whether an entity tick should be cancelled (0x / slow tick skip),
     * run normally (1x), or run multiple times (accelerated > 1.0x).
     * Returns the number of ticks to run (0 = cancel, 1 = normal, 2..4 = accelerated).
     */
    public static int evaluateEntityTick(ServerLevel level, Entity entity) {
        if (IN_EXTRA_ENTITY_TICK.get()) return 1;
        if (ProjectileHistory.anyRecalling() && ProjectileHistory.isRecalling(entity.getUUID())) return 0;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyActiveEffect()) return 1;
        if (entity instanceof EchoPhantomEntity) return 1;
        if (entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return 1;

        // Single-entity local stasis from Phase Caliper
        if (manager.isEntityInLocalStasis(entity.getUUID())) {
            if (ModEnchantments.hasTemporalProtection(entity)) {
                manager.releaseLocalEntityStasis(entity.getUUID());
                return 1;
            }
            manager.getPhaseShiftPhysics().updateBoundaryState(entity, 0.0, true);
            return 0;
        }

        ChronoFieldManager.EntityDilation linked = manager.getLinkedTime(entity.getUUID());
        if (linked != null && !(entity instanceof Player)) return linked.ticksToRun;

        double cy = entity.getY() + entity.getBbHeight() * 0.5;
        ChronoFieldManager.ResolvedFieldState resolved = manager.resolveAt(entity.getX(), cy, entity.getZ(), entity);
        ChronoFieldManager.EntityDilation dilation = manager.getEntityDilation(entity.getUUID());

        // Sync mob Temporal Immunity potion state to clients when inside a chunk with fields
        if (!(entity instanceof Player) && entity instanceof LivingEntity living
                && ModRegistry.TEMPORAL_IMMUNITY_EFFECT != null
                && living.hasEffect(ModRegistry.TEMPORAL_IMMUNITY_EFFECT)
                && manager.getSpatialIndex().hasFieldsInChunk(entity.getBlockX() >> 4, entity.getBlockZ() >> 4)) {
            manager.syncMobPotionImmunity(living);
        }

        // Players are never hard-cancelled on server tick (which would break packets/kick them);
        // instead non-exempt players are locked in Stasis, protected from fly-kicks in Slow-Mo/Accel,
        // and granted transient attack/mining speed modifiers while accelerated!
        if (entity instanceof Player player) {
            if (player instanceof ServerPlayer sp) {
                boolean subject = !sp.isSpectator() && sp.isAlive()
                        && !PocketWatchRewinder.isRewinding(sp.getUUID());
                boolean fieldActive = subject
                        && resolved.primaryField() != null && !resolved.primaryField().isPlayerExempt(sp);
                boolean inStasis = fieldActive && resolved.effectiveMode() == TimeMode.STASIS;
                double effectiveScale = 1.0;
                if (fieldActive) {
                    effectiveScale = resolved.effectiveScale();
                }
                if (subject && dilation != null && !inStasis) {
                    if (dilation.scale < 1.0 && ModEnchantments.hasTemporalProtection(sp)) {
                        // Protected against external slows
                    } else {
                        effectiveScale = Math.clamp(effectiveScale * dilation.scale, 0.01, 3.0);
                    }
                }
                if (linked != null && subject) {
                    inStasis = linked.scale == 0.0;
                    effectiveScale = linked.scale;
                }
                if (inStasis) {
                    clearPlayerAccelerationAttributes(sp);
                    holdNonExemptPlayerInStasis(manager, sp);
                } else {
                    manager.releaseStasisPlayer(sp.getUUID());
                    updatePlayerAccelerationAttributes(sp, effectiveScale);
                    if (!sp.isPassenger() && Math.abs(effectiveScale - 1.0) > 0.01 && sp.connection != null) {
                        sp.connection.resetFlyingTicks();
                    }
                }
            }
            return 1;
        }

        // During Rewind, CausalityRecorder owns entity positioning & gravity; do not let PhaseShiftPhysics fight it
        if (resolved.effectiveMode() == TimeMode.REWIND) {
            return 0;
        }

        boolean inField = resolved.primaryField() != null;
        if (inField && resolved.effectiveMode() == TimeMode.STASIS) {
            manager.getPhaseShiftPhysics().updateBoundaryState(entity, 0.0, true);
            return 0;
        }

        double finalScale = inField ? resolved.effectiveScale() : 1.0;
        int finalTicks = inField ? resolved.ticksToRun() : 1;
        boolean hasOverride = false;
        if (dilation != null) {
            boolean protectedFromSlow = dilation.scale < 1.0 && ModEnchantments.hasTemporalProtection(entity)
                    && !(inField && resolved.primaryField().getMode() == TimeMode.ANOMALY);
            if (!protectedFromSlow) {
                hasOverride = true;
                finalScale = Math.clamp(finalScale * dilation.scale, 0.05, 3.5);
                finalTicks = inField ? Math.clamp((int) Math.round(finalTicks * dilation.scale), 0, 4) : dilation.ticksToRun;
                if (inField && resolved.effectiveScale() > 0.0) {
                    long phase = level.getGameTime() & 0xFFFFL;
                    finalTicks = Math.clamp((int) (Math.floor((phase + 1) * finalScale) - Math.floor(phase * finalScale)), 0, 4);
                }
            }
        }

        manager.getPhaseShiftPhysics().updateBoundaryState(entity, finalScale, inField || hasOverride);

        if (!inField && !hasOverride) {
            return 1;
        }

        if (inField && resolved.primaryField().isOverBudgetRightNow() && finalTicks > 1) {
            return 1;
        }
        return finalTicks;
    }

    public static boolean hasOperationalStasis(ServerLevel level) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        return manager != null && manager.hasOperationalStasis();
    }

    /**
     * After a tick: if the entity flew past the edge of a Stasis field, freezes it on that edge.
     *
     * @return true if it is now frozen
     */
    public static boolean freezeAtStasisEdge(ServerLevel level, Entity entity, StasisEdge.Flight flight) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasOperationalStasis()) return false;
        if (entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return false;
        if (ModEnchantments.hasTemporalProtection(entity)) return false;

        Vec3 stopPos = StasisEdge.stopPosition(entity, flight, (e, from, move) -> {
            double toX = from.x + move.x;
            double toY = from.y + move.y;
            double toZ = from.z + move.z;
            double minX = Math.min(from.x, toX), maxX = Math.max(from.x, toX);
            double minY = Math.min(from.y, toY), maxY = Math.max(from.y, toY);
            double minZ = Math.min(from.z, toZ), maxZ = Math.max(from.z, toZ);
            int minCx = ((int) Math.floor(minX)) >> 4;
            int maxCx = ((int) Math.floor(maxX)) >> 4;
            int minCz = ((int) Math.floor(minZ)) >> 4;
            int maxCz = ((int) Math.floor(maxZ)) >> 4;
            double first = 1.0;
            ChunkFieldIndex index = manager.getSpatialIndex();
            java.util.HashSet<ChronoField> seen = (minCx != maxCx || minCz != maxCz) ? new java.util.HashSet<>(4) : null;
            for (int cx = minCx; cx <= maxCx; cx++) {
                for (int cz = minCz; cz <= maxCz; cz++) {
                    List<ChronoField> candidates = index.getFieldsInChunk(cx, cz);
                    if (candidates == null) continue;
                    for (int i = 0; i < candidates.size(); i++) {
                        ChronoField field = candidates.get(i);
                        if (seen != null && !seen.add(field)) continue;
                        if (!field.isOperational() || !field.isEffectivelyStasis()) continue;
                        AABB box = field.getBoundingBox();
                        if (maxX < box.minX || minX > box.maxX || maxY < box.minY || minY > box.maxY || maxZ < box.minZ || minZ > box.maxZ) {
                            continue;
                        }
                        if (!field.affectsEntity(e)) continue;
                        first = Math.min(first, StasisEdge.stopFraction(
                                field.getShape(), field.getCenter(), field.getRadius(), box, from, move));
                    }
                }
            }
            return first;
        });
        if (stopPos == null) return false;

        ChronoFieldManager.ResolvedFieldState there = manager.resolveAt(
                stopPos.x, stopPos.y + entity.getBbHeight() * 0.5, stopPos.z, entity);
        if (there.effectiveScale() != 0.0 || there.effectiveMode() == TimeMode.REWIND) return false;

        entity.setPos(stopPos);
        entity.setDeltaMovement(flight.velocity());
        manager.getPhaseShiftPhysics().updateBoundaryState(entity, 0.0, true);
        return true;
    }

    public static void updatePlayerAccelerationAttributes(ServerPlayer player, double effectiveScale) {
        if (effectiveScale > 1.01) {
            double bonus = Math.min(1.5, effectiveScale - 1.0);
            AttributeInstance atk = player.getAttribute(Attributes.ATTACK_SPEED);
            if (atk != null) {
                atk.addOrUpdateTransientModifier(new AttributeModifier(
                        TEMPORAL_ACCEL_ATTACK_ID, bonus, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
            }
            AttributeInstance brk = player.getAttribute(Attributes.BLOCK_BREAK_SPEED);
            if (brk != null) {
                brk.addOrUpdateTransientModifier(new AttributeModifier(
                        TEMPORAL_ACCEL_BREAK_ID, bonus, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
            }
            ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(player.level());
            if (mgr != null) mgr.markPlayerAccelerated(player.getUUID());
        } else {
            clearPlayerAccelerationAttributes(player);
        }
    }

    public static void clearPlayerAccelerationAttributes(ServerPlayer player) {
        AttributeInstance atk = player.getAttribute(Attributes.ATTACK_SPEED);
        if (atk != null && atk.hasModifier(TEMPORAL_ACCEL_ATTACK_ID)) {
            atk.removeModifier(TEMPORAL_ACCEL_ATTACK_ID);
        }
        AttributeInstance brk = player.getAttribute(Attributes.BLOCK_BREAK_SPEED);
        if (brk != null && brk.hasModifier(TEMPORAL_ACCEL_BREAK_ID)) {
            brk.removeModifier(TEMPORAL_ACCEL_BREAK_ID);
        }
        ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(player.level());
        if (mgr != null) mgr.unmarkPlayerAccelerated(player.getUUID());
    }

    private static void holdNonExemptPlayerInStasis(ChronoFieldManager manager, ServerPlayer player) {
        ChronoFieldManager.LockedPose locked = manager.getOrLockStasisPlayerPose(player);
        boolean turned = Math.abs(Mth.degreesDifference(player.getYRot(), locked.yRot())) > 1.5f
                || Math.abs(player.getXRot() - locked.xRot()) > 1.5f;
        if (player.isPassenger()) {
            if (turned) {
                player.setYRot(locked.yRot());
                player.setXRot(locked.xRot());
                player.setYHeadRot(locked.yRot());
                player.setYBodyRot(locked.yRot());
            }
            return;
        }
        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0.0;
        if (player.connection != null) {
            player.connection.resetFlyingTicks();
            boolean moved = player.position().distanceToSqr(locked.pos()) > 0.01;
            if (moved || turned) {
                player.connection.teleport(locked.pos().x, locked.pos().y, locked.pos().z, locked.yRot(), locked.xRot());
                player.setYHeadRot(locked.yRot());
                player.setYBodyRot(locked.yRot());
            } else if (Math.abs(Mth.degreesDifference(player.getYHeadRot(), locked.yRot())) > 1.5f) {
                player.setYHeadRot(locked.yRot());
                player.setYBodyRot(locked.yRot());
            }
        }
    }

    public static void runExtraEntityTicks(ServerLevel level, Entity entity, int extraTicks, @Nullable ChronoField primaryField) {
        if (extraTicks <= 0) return;
        IN_EXTRA_ENTITY_TICK.set(true);
        long start = System.nanoTime();
        try {
            for (int i = 0; i < extraTicks; i++) {
                if (entity.isRemoved() || !entity.isAlive()) break;
                if (primaryField != null && primaryField.isOverBudgetRightNow()) break;
                ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
                if (mgr != null && mgr.getPhaseShiftPhysics().isLockedInStasis(entity.getUUID())) break;
                level.tickNonPassenger(entity);
            }
            // Record a per-real-tick waypoint in SteppedInterpolationTracker for accelerated mobs so
            // multi-tick server packets reproduce curves/jumps smoothly on the client at 2x..4x speed!
            if (!entity.isRemoved() && entity.getInterpolation().interpolationTracker() instanceof SteppedInterpolationTracker) {
                entity.syncPosition = true;
            }
        } finally {
            if (primaryField != null) primaryField.addNanosSpent(System.nanoTime() - start);
            IN_EXTRA_ENTITY_TICK.set(false);
        }
    }

    /**
     * Evaluates scheduled block ticks (redstone repeaters, comparators, pistons, falling sand, observers).
     * When slowed/frozen (ticks == 0), reschedules the block tick 1 tick later so signals naturally delay
     * without disappearing!
     */
    public static int evaluateScheduledBlockTick(ServerLevel level, BlockPos pos, Block block) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.getSpatialIndex().hasFieldsInChunk(pos.getX() >> 4, pos.getZ() >> 4)) return 1;
        if (block.defaultBlockState().is(ChronoFieldTags.IMMUNE_BLOCKS)) return 1;

        ChronoFieldManager.ResolvedFieldState resolved = manager.resolveAtBlock(pos);
        if (resolved.primaryField() == null) return 1;

        int ticks = resolved.ticksToRun();
        if (ticks == 0) {
            // In Stasis / Dilation < 1x, defer by 1 tick so signals & fluids pause cleanly.
            // In Rewind, cancel without rescheduling so future events don't leak into the restored past!
            if (resolved.effectiveMode() != TimeMode.REWIND) {
                IN_TICK_DEFERRAL.set(true);
                try {
                    level.scheduleTick(pos, block, 1);
                } finally {
                    IN_TICK_DEFERRAL.set(false);
                }
            }
            return 0;
        }
        // Faster time already shortened the delay this tick was scheduled with (scaleScheduledTickDelay):
        // running it again now would count the speed-up twice, e.g. an observer would unpower in the same tick
        return Math.min(ticks, 1);
    }

    /**
     * Evaluates scheduled fluid ticks (water & lava flow).
     */
    public static int evaluateScheduledFluidTick(ServerLevel level, BlockPos pos, Fluid fluid) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.getSpatialIndex().hasFieldsInChunk(pos.getX() >> 4, pos.getZ() >> 4)) return 1;

        ChronoFieldManager.ResolvedFieldState resolved = manager.resolveAtBlock(pos);
        if (resolved.primaryField() == null) return 1;

        int ticks = resolved.ticksToRun();
        if (ticks == 0) {
            if (resolved.effectiveMode() != TimeMode.REWIND) {
                IN_TICK_DEFERRAL.set(true);
                try {
                    level.scheduleTick(pos, fluid, 1);
                } finally {
                    IN_TICK_DEFERRAL.set(false);
                }
            }
            return 0;
        }
        // Faster time already shortened the delay this tick was scheduled with (scaleScheduledTickDelay):
        // running it again now would count the speed-up twice, e.g. an observer would unpower in the same tick
        return Math.min(ticks, 1);
    }

    /**
     * Scales newly scheduled block/fluid tick delays (repeaters, comparators, torches, observers,
     * pistons, buttons, pressure plate release, redstone lamps, fluids) by 1 / effectiveScale so
     * redstone circuits genuinely slow down in Dilation < 1.0x and speed up in Dilation > 1.0x!
     */
    public static int scaleScheduledTickDelay(ServerLevel level, BlockPos pos, @Nullable Object type, int delay) {
        if (delay <= 0 || IN_TICK_DEFERRAL.get()) return delay;
        if (type instanceof Block b && b.defaultBlockState().is(ChronoFieldTags.IMMUNE_BLOCKS)) return delay;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.getSpatialIndex().hasFieldsInChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return delay;
        }
        ChronoFieldManager.ResolvedFieldState resolved = manager.resolveAtBlock(pos);
        if (resolved.primaryField() == null) return delay;
        double scale = resolved.effectiveScale();
        if (scale <= 0.0 || resolved.effectiveMode() == TimeMode.REWIND) {
            return delay; // Stasis & Rewind are handled by evaluateScheduledBlockTick deferral
        }
        if (Math.abs(scale - 1.0) < 0.02) return delay;
        if (scale > 1.0 && resolved.primaryField().isOverBudgetRightNow()) return delay;
        return (int) Math.clamp(Math.round(delay / scale), 1L, 1200L);
    }

    /**
     * Returns true when an instant redstone trigger (such as a pressure plate entityInside check)
     * should be skipped on this tick because the block is inside Stasis, Rewind, or a skipped Slow Dilation tick.
     */
    public static boolean shouldDelayInstantRedstone(ServerLevel level, BlockPos pos) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.getSpatialIndex().hasFieldsInChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        ChronoFieldManager.ResolvedFieldState resolved = manager.resolveAtBlock(pos);
        if (resolved.primaryField() == null) return false;
        return resolved.ticksToRun() <= 0;
    }

    /**
     * Evaluates random block ticks inside ServerLevel#tickChunk (crop growth, leaf decay, ice melting, fire).
     * Returns true if random ticks at this BlockPos should execute, and how many times.
     */
    public static int evaluateRandomTick(ServerLevel level, BlockPos pos, BlockState state) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.getSpatialIndex().hasFieldsInChunk(pos.getX() >> 4, pos.getZ() >> 4)) return 1;
        if (state.is(ChronoFieldTags.IMMUNE_BLOCKS)) return 1;
        ChronoFieldManager.ResolvedFieldState resolved = manager.resolveAtBlock(pos);
        if (resolved.primaryField() == null) return 1;
        if (resolved.primaryField().isOverBudgetRightNow() && resolved.ticksToRun() > 1) {
            return 1;
        }
        return resolved.ticksToRun();
    }

    /**
     * Fast O(1) check if a chunk has any fields before inspecting random ticks inside tickChunk.
     */
    public static boolean chunkHasFields(ServerLevel level, LevelChunk chunk) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        return manager != null && manager.getSpatialIndex().hasFieldsInChunk(chunk.getPos().x(), chunk.getPos().z());
    }

    /**
     * Evaluates a TickingBlockEntity inside Level#tickBlockEntities.
     * Note: ChronoAnchor and TemporalCapacitor are exempt so anchors/capacitors never freeze themselves!
     */
    public static void tickBlockEntityWithTemporalControl(Level level, TickingBlockEntity ticker) {
        if (!(level instanceof ServerLevel serverLevel)) {
            ClientBlockEntityTickEvaluator evaluator = clientBlockEntityEvaluator;
            if (evaluator == null) {
                ticker.tick();
                return;
            }
            int clientTicks = evaluator.evaluate(level, ticker.getPos());
            for (int i = 0; i < clientTicks; i++) {
                if (ticker.isRemoved()) break;
                ticker.tick();
            }
            return;
        }
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(serverLevel);
        if (manager == null || !manager.hasAnyFields()) {
            ticker.tick();
            return;
        }
        BlockPos pos = ticker.getPos();
        ChronoFieldManager.ResolvedFieldState resolved = manager.resolveAtBlock(pos);
        if (resolved.primaryField() == null) {
            ticker.tick();
            return;
        }
        if (serverLevel.getBlockState(pos).is(ChronoFieldTags.IMMUNE_BLOCKS)) {
            ticker.tick();
            return;
        }

        int ticks = resolved.ticksToRun();
        if (ticks <= 0) {
            return; // Frozen or skipped fractional tick!
        }

        ChronoField field = resolved.primaryField();
        long start = System.nanoTime();
        try {
            ticker.tick();
            for (int i = 1; i < ticks; i++) {
                if (ticker.isRemoved() || field.isOverBudgetRightNow()) break;
                ticker.tick();
            }
        } finally {
            field.addNanosSpent(System.nanoTime() - start);
        }
    }

    /**
     * Captures block mutations for CausalityRecorder (Rewind) and LoopRecorder (Loop).
     */
    public static void beginPlayerBlockPlacement(UUID playerId, BlockPos targetPos, ItemStack refund) {
        PENDING_PLACEMENT.set(new PendingPlacement(playerId, targetPos.immutable(), refund, false));
    }

    public static void endPlayerBlockPlacement() {
        PENDING_PLACEMENT.remove();
    }

    public static void onBlockMutated(
            ServerLevel level,
            BlockPos pos,
            BlockState oldState,
            BlockState newState,
            CompoundTag oldBeNbt
    ) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null) return;
        List<ChronoField> candidates = manager.getSpatialIndex().getFieldsAtChunkOf(pos);
        if (candidates == null || candidates.isEmpty()) return;

        CompoundTag newBeNbt = null;
        boolean serializedNewBe = false;
        UUID placerId = null;
        ItemStack refund = null;
        PendingPlacement pending = PENDING_PLACEMENT.get();
        if (pending != null && !pending.consumed() && !newState.isAir() && pos.equals(pending.targetPos())) {
            placerId = pending.playerId();
            refund = pending.refund();
            PENDING_PLACEMENT.set(new PendingPlacement(pending.playerId(), pending.targetPos(), ItemStack.EMPTY, true));
        }

        for (int i = 0; i < candidates.size(); i++) {
            ChronoField field = candidates.get(i);
            if (!field.isOperational() || field.isTemporary() || !field.affectsBlocks() || !field.contains(pos)) continue;

            if (!serializedNewBe) {
                serializedNewBe = true;
                BlockEntity newBe = level.getBlockEntity(pos);
                if (newBe != null) {
                    try {
                        TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
                        newBe.saveWithFullMetadata(out);
                        newBeNbt = out.buildResult();
                    } catch (Exception ignored) {
                    }
                }
            }

            if (field.getMode() != TimeMode.REWIND && !field.getLoopRecorder().isApplyingReset()) {
                field.getCausalityRecorder().recordBlockDelta(pos, oldState, newState, oldBeNbt, newBeNbt, placerId, refund);
            }
            if (field.getMode() == TimeMode.LOOP) {
                field.getLoopRecorder().recordBlockDelta(pos, oldState, newState, oldBeNbt, newBeNbt);
            }
        }
    }

    public static void onExplosion(ServerLevel level, double x, double y, double z) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasRecordingFields()) return;
        List<ChronoField> hits = manager.getSpatialIndex().queryPoint(x, y, z);
        if (hits.isEmpty()) return;
        BlockPos center = BlockPos.containing(x, y, z);
        long gameTime = level.getGameTime();
        for (ChronoField f : hits) {
            if (f.isTemporary() || !f.affectsBlocks()) continue;
            f.getCausalityRecorder().recordExplosionEvent(center);
            if (f.isAutoRewindOnExplosion()) {
                f.notifyExplosionForAutoRewind(gameTime);
            }
        }
    }

    /**
     * Records that items left an item entity, for CausalityLedger anti-dupe.
     *
     * @param playerId who got them, or null for the container at {@code holderPos}
     */
    public static void onItemEntityPickedUp(
            ServerLevel level, ItemEntity itemEntity, @Nullable UUID playerId, BlockPos holderPos, ItemStack pickedUpStack
    ) {
        if (pickedUpStack.isEmpty()) return;
        long time = level.getGameTime();
        forFieldsWithHistoryOf(level, itemEntity, field -> field.getCausalityRecorder().ledger()
                .recordPickedUpEntity(itemEntity.getUUID(), playerId, pickedUpStack, holderPos, time));
    }

    /** Something took the entity for good (a mob picked it up, an arrow was collected). */
    public static void onEntityConsumed(ServerLevel level, Entity entity) {
        forFieldsWithHistoryOf(level, entity,
                field -> field.getCausalityRecorder().ledger().recordConsumed(entity.getUUID()));
    }

    public static void onItemEntitiesMerged(ServerLevel level, ItemEntity into, ItemEntity from, ItemMerge merge) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasRecordingFields()) return;
        UUID intoId = into.getUUID();
        UUID fromId = from.getUUID();
        for (ChronoField field : manager.getAllFields()) {
            if (field.isTemporary()) continue;
            var recorder = field.getCausalityRecorder();
            if (recorder.tracks(intoId) || recorder.tracks(fromId)
                    || field.contains(into.getX(), into.getY(), into.getZ())
                    || field.contains(from.getX(), from.getY(), from.getZ())) {
                recorder.recordItemMerge(merge);
            }
        }
    }

    /** Fields whose history holds the entity, plus those it is in right now. */
    private static void forFieldsWithHistoryOf(ServerLevel level, Entity entity, Consumer<ChronoField> action) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasRecordingFields()) return;
        UUID entityId = entity.getUUID();
        for (ChronoField field : manager.getAllFields()) {
            if (!field.isTemporary() && (field.getCausalityRecorder().tracks(entityId)
                    || field.contains(entity.getX(), entity.getY(), entity.getZ()))) {
                action.accept(field);
            }
        }
    }

    /** Resolves the world BlockPos for a container slot (including each half of a double chest). */
    @Nullable
    public static BlockPos resolveContainerSlotPos(Container container, int containerSlot) {
        if (container instanceof BlockEntity be) {
            return be.getBlockPos();
        }
        if (container instanceof CompoundContainer compound) {
            CompoundContainerAccessor acc = (CompoundContainerAccessor) compound;
            Container first = acc.chronofield$getContainer1();
            Container target = containerSlot < first.getContainerSize() ? first : acc.chronofield$getContainer2();
            return resolveContainerSlotPos(target, containerSlot < first.getContainerSize() ? containerSlot : containerSlot - first.getContainerSize());
        }
        if (container instanceof Entity entity) {
            return entity.blockPosition();
        }
        return null;
    }

    /** Visits every world BlockPos backing a container (both halves for a double chest). */
    public static void forEachContainerPos(Container container, Consumer<BlockPos> action) {
        if (container instanceof BlockEntity be) {
            action.accept(be.getBlockPos());
        } else if (container instanceof CompoundContainer compound) {
            CompoundContainerAccessor acc = (CompoundContainerAccessor) compound;
            forEachContainerPos(acc.chronofield$getContainer1(), action);
            forEachContainerPos(acc.chronofield$getContainer2(), action);
        } else if (container instanceof Entity entity) {
            action.accept(entity.blockPosition());
        }
    }

    /** Resolves the ServerLevel owning a container, if any. */
    @Nullable
    public static ServerLevel resolveContainerLevel(Container container) {
        if (container instanceof BlockEntity be && be.getLevel() instanceof ServerLevel sl) {
            return sl;
        }
        if (container instanceof CompoundContainer compound) {
            CompoundContainerAccessor acc = (CompoundContainerAccessor) compound;
            ServerLevel sl = resolveContainerLevel(acc.chronofield$getContainer1());
            return sl != null ? sl : resolveContainerLevel(acc.chronofield$getContainer2());
        }
        if (container instanceof Entity entity && entity.level() instanceof ServerLevel sl) {
            return sl;
        }
        return null;
    }

    /** Whether any block backing this container lies inside an active ephemeral Loop. */
    public static boolean isContainerInEphemeralLoop(ServerLevel level, Container container) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return false;
        if (container instanceof BlockEntity be) {
            BlockPos p = be.getBlockPos();
            return manager.isInEphemeralLoopAt(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5);
        }
        if (container instanceof CompoundContainer compound) {
            CompoundContainerAccessor acc = (CompoundContainerAccessor) compound;
            return isContainerInEphemeralLoop(level, acc.chronofield$getContainer1())
                    || isContainerInEphemeralLoop(level, acc.chronofield$getContainer2());
        }
        if (container instanceof Entity entity) {
            return manager.isInEphemeralLoopAt(entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ());
        }
        return false;
    }

    public static void onContainerItemExtracted(ServerLevel level, ServerPlayer player, BlockPos containerPos, ItemStack extracted) {
        if (extracted.isEmpty()) return;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasRecordingFields()) return;
        List<ChronoField> hits = manager.getSpatialIndex().queryPoint(
                containerPos.getX() + 0.5, containerPos.getY() + 0.5, containerPos.getZ() + 0.5
        );
        for (ChronoField f : hits) {
            f.getCausalityRecorder().ledger().recordExtraction(
                    player.getUUID(), extracted, containerPos, level.getGameTime()
            );
        }
    }

    public static void onPlayerBreakBlock(ServerLevel level, @Nullable ServerPlayer player, BlockPos pos, BlockState before, ItemStack mainHand) {
        Item tool = mainHand.isDamageableItem() ? mainHand.getItem() : Items.AIR;
        WorkerAction action = WorkerAction.breaking(pos.immutable(), before, tool);
        recordWorkerAction(level, action);
        EchoVials.recordAction(player, action);
    }

    public static void onPlayerPlaceBlock(ServerLevel level, @Nullable ServerPlayer player, BlockPos pos, BlockState before, BlockState after, Item item) {
        WorkerAction action = WorkerAction.placing(pos.immutable(), before, after, item);
        recordWorkerAction(level, action);
        EchoVials.recordAction(player, action);
    }

    public static void onPlayerAttack(ServerLevel level, ServerPlayer player, LivingEntity victim, float damage) {
        ItemStack held = player.getMainHandItem();
        Item weapon = held.isDamageableItem() ? held.getItem() : Items.AIR;
        BlockPos pos = victim.blockPosition();
        WorkerAction action = WorkerAction.attacking(
                pos, Blocks.AIR.defaultBlockState(), weapon, player.position(), damage, victim.getType());
        recordWorkerAction(level, action);
        EchoVials.recordAction(player, action);
    }

    public static boolean hasRecordingWorkerLoopAt(ServerLevel level, BlockPos pos) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return false;
        List<ChronoField> candidates = manager.getSpatialIndex().getFieldsAtChunkOf(pos);
        if (candidates == null || candidates.isEmpty()) return false;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (f.getMode() == TimeMode.LOOP && f.isOperational()
                    && f.getLoopRecorder().isWorkerMode()
                    && f.getLoopRecorder().getState() == LoopRecorder.State.RECORDING
                    && f.contains(pos)) {
                return true;
            }
        }
        return false;
    }

    /** Called for arrows just shot: the caller filters out arrows loaded with a chunk. */
    public static void onPlayerShootArrow(ServerLevel level, ServerPlayer player, AbstractArrow arrow) {
        Vec3 origin = arrow.position();
        BlockPos pos = BlockPos.containing(origin);
        boolean vialRecording = EchoVials.isRecording(player.getUUID());
        boolean workerRecording = hasRecordingWorkerLoopAt(level, pos);
        if (!workerRecording && !vialRecording) return;
        Vec3 vel = arrow.getDeltaMovement();
        if (vel.lengthSqr() <= 1.0E-4) return;
        ItemStack weaponStack = arrow.getWeaponItem();
        Item bow = (weaponStack != null && !weaponStack.isEmpty()) ? weaponStack.getItem() : Items.BOW;
        ItemStack pickupStack = arrow.getPickupItemStackOrigin();
        Item ammo = (pickupStack != null && pickupStack.is(Items.SPECTRAL_ARROW)) ? Items.SPECTRAL_ARROW : Items.ARROW;
        float baseDamage = arrow.isCritArrow() ? 3.0f : 2.0f;
        WorkerAction action = WorkerAction.shooting(pos.immutable(), bow, ammo, origin, vel, baseDamage);
        if (workerRecording) recordWorkerAction(level, action);
        if (vialRecording) EchoVials.recordAction(player, action);
    }

    public static void onPlayerWorkerInteract(ServerLevel level, @Nullable ServerPlayer player, BlockPos pos,
                                              BlockState before, BlockState after, Item usedItem) {
        WorkerAction action = null;
        // Check sweet berry harvest BEFORE bonemeal (right-clicking a ripe bush with bonemeal harvests berries)
        if (before.getBlock() instanceof SweetBerryBushBlock
                && after.getBlock() instanceof SweetBerryBushBlock
                && after.getValue(SweetBerryBushBlock.AGE) < before.getValue(SweetBerryBushBlock.AGE)) {
            action = WorkerAction.interacting(pos.immutable(), before, after, Items.AIR);
        } else if (usedItem == Items.BONE_MEAL) {
            action = WorkerAction.interacting(pos.immutable(), before, after, Items.BONE_MEAL);
        } else if (before != after && WorkerExecutor.isValidToolTransform(level, pos, usedItem, before, before, after)) {
            action = WorkerAction.interacting(pos.immutable(), before, after, usedItem);
        }
        if (action != null) {
            recordWorkerAction(level, action);
            EchoVials.recordAction(player, action);
        }
    }

    private static void recordWorkerAction(ServerLevel level, WorkerAction action) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return;
        BlockPos pos = action.pos();
        List<ChronoField> hits = manager.getSpatialIndex()
                .queryPoint(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        for (ChronoField f : hits) {
            if (f.getMode() == TimeMode.LOOP && f.isOperational()) {
                f.getLoopRecorder().recordWorkerAction(action);
            }
        }
    }

    public static void onPlayerInteractBlock(ServerLevel level, ServerPlayer player, BlockPos pos) {
        EchoVials.recordInteraction(player, pos);
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return;
        List<ChronoField> hits = manager.getSpatialIndex().queryPoint(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        for (ChronoField f : hits) {
            if (f.getMode() == TimeMode.LOOP) {
                f.getLoopRecorder().recordPlayerInteraction(player.getUUID(), pos);
            }
        }
    }
}
