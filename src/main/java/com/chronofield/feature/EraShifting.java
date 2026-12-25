package com.chronofield.feature;

import com.chronofield.block.EraShifterBlock;
import com.chronofield.block.EraShifterBlockEntity;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.EraRegion;
import com.chronofield.core.EraRules;
import com.chronofield.core.EraStorage;
import com.chronofield.core.MaterialLedger;
import com.chronofield.core.TimeMode;
import com.chronofield.mixin.CompoundContainerAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The work of Era Shifters. Positions trade places between world and storage one at a time (two-block things
 * together), so a half-done sweep is always consistent and, in Survival, always paid for.
 */
public final class EraShifting {
    private static final int MAX_CHANGES_PER_TICK = 400;
    private static final long MAX_NANOS_PER_TICK = 2_500_000L;
    private static final int PLACE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE
            | Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_SKIP_ON_PLACE | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS;
    private static final double MESSAGE_RANGE = 16.0;
    private static final int LISTED_MISSING = 3;
    private static final int EDGE_PARTICLES = 6;

    private record Swap(int index, BlockPos pos, BlockState world, BlockState target) {}

    /** Shifters with a running sweep that are loaded and ticking. */
    private static final Set<EraShifterBlockEntity> ACTIVE = Collections.newSetFromMap(new IdentityHashMap<>());
    private static long budgetTick;
    private static long spentNanos;
    private static int changes;

    private EraShifting() {}

    public static void forget(EraShifterBlockEntity shifter) {
        ACTIVE.remove(shifter);
    }

    public static void clearAll() {
        ACTIVE.clear();
        budgetTick = 0;
    }

    private static boolean isLoaded(ServerLevel level, BlockPos center, EraRegion region) {
        for (int x = (center.getX() - region.radius()) >> 4; x <= (center.getX() + region.radius()) >> 4; x++) {
            for (int z = (center.getZ() - region.radius()) >> 4; z <= (center.getZ() + region.radius()) >> 4; z++) {
                if (!level.hasChunk(x, z)) return false;
            }
        }
        return true;
    }

    /** The region as it stands, or null (with a message) if the player may not take it. */
    @Nullable
    public static EraStorage<BlockState> snapshot(ServerPlayer player, EraShifterBlockEntity shifter) {
        ServerLevel level = player.level();
        BlockPos center = shifter.getBlockPos();
        EraRegion region = shifter.region();
        if (!isLoaded(level, center, region)) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.era_unloaded"));
            return null;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        // Spawn protection and the world border apply to everything the shifter will later rewrite
        for (int i = 0; i < region.layerArea(); i++) {
            region.position(center, i, pos).setY(center.getY());
            if (!level.mayInteract(player, pos)) {
                player.sendOverlayMessage(Component.translatable("message.chronofield.era_protected"));
                return null;
            }
        }
        EraStorage<BlockState> era = new EraStorage<>(region.volume(), Blocks.AIR.defaultBlockState());
        for (int i = 0; i < region.volume(); i++) {
            era.set(i, level.getBlockState(region.position(center, i, pos)));
        }
        return era;
    }

    /** Begins a sweep unless the shifter has nothing to swap, is busy, or cannot pay for it. */
    public static void start(ServerLevel level, EraShifterBlockEntity shifter) {
        if (shifter.sweeping()) return;
        BlockPos center = shifter.getBlockPos();
        if (!ChronoFieldConfig.get().enableEraShifter) {
            tell(level, center, Component.translatable("message.chronofield.era_disabled"));
            return;
        }
        EraRegion region = shifter.region();
        if (shifter.era() == null) {
            tell(level, center, Component.translatable("message.chronofield.era_none"));
            return;
        }
        if (!isLoaded(level, center, region)) {
            tell(level, center, Component.translatable("message.chronofield.era_unloaded"));
            return;
        }
        for (EraShifterBlockEntity other : ACTIVE) {
            if (other.getLevel() == level && region.intersects(center, other.region(), other.getBlockPos())) {
                tell(level, center, Component.translatable("message.chronofield.era_overlap"));
                return;
            }
        }
        if (!shifter.creative() && !gatherMaterials(level, shifter)) return;
        ACTIVE.add(shifter);
        shifter.startSweep();
    }

    /** Takes what the coming sweep cannot pay out of its own removals from the adjacent containers. */
    private static boolean gatherMaterials(ServerLevel level, EraShifterBlockEntity shifter) {
        Map<Item, Integer> balance = new HashMap<>();
        Map<Item, Integer> needed = new LinkedHashMap<>();
        for (int i = 0; i < shifter.region().volume(); i++) {
            List<Swap> swaps = swapsAt(level, shifter, i);
            if (!swaps.isEmpty()) {
                MaterialLedger.plan(balance, needed, worth(swaps, false), worth(swaps, true));
            }
        }
        List<Container> containers = containers(level, shifter.getBlockPos());
        MutableComponent missing = null;
        int listed = 0;
        for (Map.Entry<Item, Integer> entry : needed.entrySet()) {
            int lacking = entry.getValue() - take(containers, entry.getKey(), entry.getValue(), false);
            if (lacking <= 0 || listed++ >= LISTED_MISSING) continue;
            Component part = Component.translatable("message.chronofield.era_missing_part",
                    new ItemStack(entry.getKey()).getHoverName(), lacking);
            missing = missing == null ? Component.empty().append(part) : missing.append(", ").append(part);
        }
        if (missing != null) {
            tell(level, shifter.getBlockPos(), Component.translatable("message.chronofield.era_missing", missing));
            return false;
        }
        needed.forEach((item, amount) -> shifter.credit().add(item, take(containers, item, amount, true)));
        return true;
    }

    /** Plain stacks of the item in the containers, up to {@code wanted}; removes them if {@code remove}. */
    private static int take(List<Container> containers, Item item, int wanted, boolean remove) {
        int found = 0;
        for (Container container : containers) {
            for (int slot = 0; slot < container.getContainerSize() && found < wanted; slot++) {
                ItemStack stack = container.getItem(slot);
                // Named or otherwise altered stacks would come back plain, so they are left alone
                if (!stack.is(item) || !stack.getComponentsPatch().isEmpty()) continue;
                int amount = Math.min(wanted - found, stack.getCount());
                found += amount;
                if (remove) {
                    container.removeItem(slot, amount);
                    container.setChanged();
                }
            }
        }
        return found;
    }

    /** Containers touching the shifter that it may use as its depot. */
    private static List<Container> containers(ServerLevel level, BlockPos center) {
        List<Container> found = new ArrayList<>(2);
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        for (Direction direction : Direction.values()) {
            BlockPos side = center.relative(direction);
            if (!level.isLoaded(side) || !(level.getBlockEntity(side) instanceof Container)) continue;
            Container container = HopperBlockEntity.getContainerAt(level, side);
            if (container == null || !isOpen(manager, container)) continue;
            // Its contents change outside what a Rewind recorded
            if (manager != null) manager.forgetHistoryAt(side);
            found.add(container);
        }
        return found;
    }

    private static boolean isOpen(@Nullable ChronoFieldManager manager, Container container) {
        if (container instanceof CompoundContainer) {
            CompoundContainerAccessor halves = (CompoundContainerAccessor) container;
            return isOpen(manager, halves.chronofield$getContainer1()) && isOpen(manager, halves.chronofield$getContainer2());
        }
        if (container instanceof RandomizableContainer loot && loot.getLootTable() != null) return false;
        if (container instanceof BaseContainerBlockEntity locked && locked.isLocked()) return false;
        // A Loop would give back what was taken
        return !(container instanceof BlockEntity be && inLoop(manager, be.getBlockPos()));
    }

    /** Loop fields restore what changed inside them, which would copy whatever the shifter moved. */
    private static boolean inLoop(@Nullable ChronoFieldManager manager, BlockPos pos) {
        if (manager == null) return false;
        List<ChronoField> fields = manager.getSpatialIndex().getFieldsAtChunkOf(pos);
        if (fields == null) return false;
        for (int i = 0; i < fields.size(); i++) {
            ChronoField field = fields.get(i);
            if (field.getMode() == TimeMode.LOOP && !field.isTemporary() && field.affectsBlocks()
                    && field.contains(pos)) return true;
        }
        return false;
    }

    /**
     * What swapping position {@code index} means right now: nothing, one block, or a whole two-block thing,
     * which is handled at its lowest number only.
     */
    private static List<Swap> swapsAt(ServerLevel level, EraShifterBlockEntity shifter, int index) {
        EraStorage<BlockState> era = shifter.era();
        EraRegion region = shifter.region();
        BlockPos center = shifter.getBlockPos();
        BlockPos.MutableBlockPos pos = region.position(center, index, new BlockPos.MutableBlockPos());
        BlockState world = level.getBlockState(pos);
        BlockState stored = era.get(index);
        if (EraRules.partner(world) == null && EraRules.partner(stored) == null) {
            if (world == stored || !isMovable(level, pos, world, stored)) return List.of();
            BlockState target = EraRules.placed(stored, world);
            return same(world, target) ? List.of() : List.of(new Swap(index, pos.immutable(), world, target));
        }

        List<Integer> group = new ArrayList<>(2);
        group.add(index);
        List<Swap> swaps = new ArrayList<>(2);
        boolean movable = true;
        for (int i = 0; i < group.size(); i++) {
            int member = group.get(i);
            BlockPos at = region.position(center, member, pos).immutable();
            world = level.getBlockState(at);
            stored = era.get(member);
            movable &= isMovable(level, at, world, stored);
            for (BlockState half : new BlockState[] {world, stored}) {
                Direction partner = EraRules.partner(half);
                if (partner == null) continue;
                int other = region.index(center, at.relative(partner));
                if (other < 0) {
                    movable = false;
                } else if (other < index) {
                    return List.of();
                } else if (!group.contains(other)) {
                    group.add(other);
                }
            }
            BlockState target = EraRules.placed(stored, world);
            if (!same(world, target)) swaps.add(new Swap(member, at, world, target));
        }
        return movable ? swaps : List.of();
    }

    private static boolean same(BlockState a, BlockState b) {
        return a == b || (a.isAir() && b.isAir());
    }

    private static boolean isMovable(ServerLevel level, BlockPos pos, BlockState world, BlockState stored) {
        return level.isInsideBuildHeight(pos)
                && EraRules.isEligible(world) && EraRules.isEligible(stored)
                && !world.is(ChronoFieldTags.ERA_SHIFTER_BLACKLIST) && !stored.is(ChronoFieldTags.ERA_SHIFTER_BLACKLIST)
                && !inLoop(ChronoFieldManager.getIfPresent(level), pos);
    }

    /** The items the world blocks of these swaps are made of, or those of what would replace them. */
    private static Map<Item, Integer> worth(List<Swap> swaps, boolean targets) {
        Map<Item, Integer> items = new HashMap<>(2);
        for (Swap swap : swaps) {
            BlockState state = targets ? swap.target() : swap.world();
            int count = EraRules.count(state);
            if (count > 0) items.merge(EraRules.item(state), count, Integer::sum);
        }
        return items;
    }

    /** One tick of a sweep: at most the rest of the current layer, within the server-wide budget. */
    public static void tick(ServerLevel level, EraShifterBlockEntity shifter) {
        EraRegion region = shifter.region();
        BlockPos center = shifter.getBlockPos();
        if (shifter.era() == null || shifter.cursor() >= region.volume()) {
            finish(level, shifter);
            return;
        }
        if (!isLoaded(level, center, region)) return;
        ACTIVE.add(shifter);
        long now = level.getServer().getTickCount();
        if (now != budgetTick) {
            budgetTick = now;
            spentNanos = 0;
            changes = 0;
        }
        if (changes >= MAX_CHANGES_PER_TICK || spentNanos >= MAX_NANOS_PER_TICK) return;

        long started = System.nanoTime();
        int cursor = shifter.cursor();
        int layer = cursor / region.layerArea();
        int layerEnd = (layer + 1) * region.layerArea();
        AABB changed = null;
        while (cursor < layerEnd && changes < MAX_CHANGES_PER_TICK) {
            List<Swap> swaps = swapsAt(level, shifter, cursor++);
            if (!swaps.isEmpty() && (shifter.creative()
                    || shifter.credit().trade(worth(swaps, false), worth(swaps, true)))) {
                for (Swap swap : swaps) {
                    apply(level, shifter, swap);
                    AABB cube = new AABB(swap.pos());
                    changed = changed == null ? cube : changed.minmax(cube);
                }
                changes += swaps.size();
            }
            if ((cursor & 15) == 0 && spentNanos + System.nanoTime() - started >= MAX_NANOS_PER_TICK) break;
        }
        shifter.setCursor(cursor);
        if (changed != null) liftEntities(level, changed, center.getY() + region.offset() + region.height());
        spentNanos += System.nanoTime() - started;

        if (cursor == layerEnd) showLayer(level, center, region, layer);
        if (cursor >= region.volume()) finish(level, shifter);
    }

    private static void apply(ServerLevel level, EraShifterBlockEntity shifter, Swap swap) {
        level.setBlock(swap.pos(), swap.target(), PLACE_FLAGS);
        shifter.era().set(swap.index(), swap.world());
        // A Rewind reaching back across this would bring back materials that are already accounted for
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager != null) manager.forgetHistoryAt(swap.pos());
        // Nothing inside is updated, but water and redstone just outside should notice the change
        BlockPos center = shifter.getBlockPos();
        for (Direction direction : Direction.values()) {
            BlockPos neighbor = swap.pos().relative(direction);
            if (shifter.region().index(center, neighbor) < 0 && level.isLoaded(neighbor)) {
                level.neighborChanged(neighbor, swap.target().getBlock(), null);
            }
        }
    }

    /** Puts living things that ended up inside a block on top of it. */
    private static void liftEntities(ServerLevel level, AABB changed, int top) {
        for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, changed,
                entity -> !entity.isSpectator() && !level.noCollision(entity))) {
            AABB box = entity.getBoundingBox();
            for (int y = (int) Math.floor(entity.getY()) + 1; y <= top; y++) {
                if (level.noCollision(entity, box.move(0.0, y - entity.getY(), 0.0))) {
                    entity.stopRiding();
                    entity.teleportTo(entity.getX(), y, entity.getZ());
                    entity.resetFallDistance();
                    break;
                }
            }
        }
    }

    private static void showLayer(ServerLevel level, BlockPos center, EraRegion region, int layer) {
        double y = center.getY() + region.offset() + layer + 1.0;
        double west = center.getX() - region.radius();
        double north = center.getZ() - region.radius();
        double width = region.width();
        for (int i = 0; i < EDGE_PARTICLES; i++) {
            double along = width * i / EDGE_PARTICLES;
            particle(level, west + along, y, north);
            particle(level, west + width, y, north + along);
            particle(level, west + width - along, y, north + width);
            particle(level, west, y, north + width - along);
        }
        level.playSound(null, center, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 1.5f,
                0.5f + 1.5f * layer / region.height());
    }

    private static void particle(ServerLevel level, double x, double y, double z) {
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, x, y, z, 3, 0.1, 0.1, 0.1, 0.01);
    }

    /** Ends the sweep and hands the materials back. */
    private static void finish(ServerLevel level, EraShifterBlockEntity shifter) {
        ACTIVE.remove(shifter);
        shifter.stopSweep();
        BlockPos center = shifter.getBlockPos();
        if (!shifter.credit().isEmpty()) {
            List<Container> containers = containers(level, center);
            forEachStack(shifter, stack -> {
                ItemStack left = stack;
                for (int i = 0; i < containers.size() && !left.isEmpty(); i++) {
                    left = HopperBlockEntity.addItem(null, containers.get(i), left, null);
                }
                if (!left.isEmpty()) Block.popResource(level, center.above(), left);
            });
        }
        // The sweep updated nothing inside the region, the signal source included
        level.setBlock(center, shifter.getBlockState().setValue(EraShifterBlock.POWERED,
                level.hasNeighborSignal(center)), Block.UPDATE_CLIENTS);
    }

    public static void dropCredit(ServerLevel level, EraShifterBlockEntity shifter) {
        forEachStack(shifter, stack -> Block.popResource(level, shifter.getBlockPos(), stack));
    }

    /** Empties the ledger as item stacks. */
    private static void forEachStack(EraShifterBlockEntity shifter, Consumer<ItemStack> action) {
        shifter.credit().entries().forEach((item, amount) -> {
            int size = new ItemStack(item).getMaxStackSize();
            for (int left = amount; left > 0; left -= size) {
                action.accept(new ItemStack(item, Math.min(left, size)));
            }
        });
        shifter.credit().clear();
        shifter.setChanged();
    }

    private static void tell(ServerLevel level, BlockPos center, Component message) {
        for (ServerPlayer player : level.players()) {
            if (player.blockPosition().closerThan(center, MESSAGE_RANGE)) player.sendOverlayMessage(message);
        }
    }
}
