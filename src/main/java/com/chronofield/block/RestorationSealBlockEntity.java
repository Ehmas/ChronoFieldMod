package com.chronofield.block;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.registry.ModRegistry;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.List;

/**
 * Keeps the blocks an explosion took near the seal and puts them back, lowest first, once the dust settles.
 * Blocks holding items (chests, furnaces...) are simply spared, so nothing can be duplicated.
 */
public class RestorationSealBlockEntity extends BlockEntity {
    /** Blocks put back per tick. */
    private static final int PER_TICK = 4;
    /** A block that stays blocked (someone stands there) this long is dropped as an item instead. */
    private static final int MAX_WAIT_TICKS = 1200;
    /** Upper bound on what one seal remembers. */
    private static final int MAX_PENDING = 8192;

    public record Pending(BlockPos pos, BlockState state) {
        static final Codec<Pending> CODEC = RecordCodecBuilder.create(i -> i.group(
                BlockPos.CODEC.fieldOf("Pos").forGetter(Pending::pos),
                BlockState.CODEC.fieldOf("State").forGetter(Pending::state)
        ).apply(i, Pending::new));
    }

    /**
     * Every position a loaded seal holds, per dimension. When something else puts a block there (a Rewind
     * or Loop putting the old world back, a player filling the crater), the seal lets that position go:
     * otherwise it would later hand the same block out a second time.
     */
    private static final Map<ResourceKey<Level>, Long2ObjectOpenHashMap<RestorationSealBlockEntity>> HELD = new HashMap<>();
    /** Loaded Restoration Seals per dimension, letting explosions skip chunk scanning when none exist. */
    private static final Map<ResourceKey<Level>, Set<RestorationSealBlockEntity>> ACTIVE_SEALS = new HashMap<>();
    /** True while a seal changes blocks itself. */
    private static boolean editing;

    private final List<Pending> pending = new ArrayList<>();
    private final List<BlockPos> restored = new ArrayList<>();
    /** Held blocks whose spot was filled with something else: dropped as items on the next tick. */
    private final List<Pending> toDrop = new ArrayList<>();
    private long restoreAt;
    private int waited;
    private boolean registered;

    public RestorationSealBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.RESTORATION_SEAL_BE, pos, state);
    }

    public static int radius() {
        return ChronoFieldConfig.get().restorationSealRadius;
    }

    public int pendingCount() {
        return pending.size();
    }

    /** Where the held blocks belong, lowest first. */
    public List<BlockPos> pendingPositions() {
        return pending.stream().map(Pending::pos).toList();
    }

    public boolean covers(BlockPos pos) {
        double r = radius() + 0.5;
        return worldPosition.distSqr(pos) <= r * r;
    }

    // ---- Explosion side ----

    /**
     * Called before an explosion breaks {@code blocks}. Takes the blocks near a seal out of the list: blocks
     * holding items stay untouched, the others vanish quietly and are kept for rebuilding.
     */
    public static void protect(ServerLevel level, List<BlockPos> blocks) {
        if (blocks.isEmpty()) return;
        List<RestorationSealBlockEntity> seals = findSeals(level, blocks);
        if (seals.isEmpty()) return;
        long now = level.getGameTime();
        Set<BlockPos> taken = new HashSet<>();
        for (BlockPos pos : blocks) {
            RestorationSealBlockEntity seal = null;
            for (RestorationSealBlockEntity candidate : seals) {
                if (candidate.covers(pos)) {
                    seal = candidate;
                    break;
                }
            }
            if (seal == null) continue;
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || state.hasBlockEntity() || state.is(ChronoFieldTags.IMMUNE_BLOCKS)) {
                taken.add(pos); // spared
                continue;
            }
            if (state.getBlock() instanceof LiquidBlock || seal.pending.size() >= MAX_PENDING) continue;
            taken.add(pos);
            seal.pending.add(new Pending(pos.immutable(), state));
            seal.hold(level, pos);
            seal.restoreAt = now + ChronoFieldConfig.get().restorationSealDelayTicks;
            seal.waited = 0;
            // No neighbour updates: torches and doors stay put until their support is back
            setBlockQuietly(level, pos, state.getFluidState().createLegacyBlock(),
                    Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);
        }
        for (RestorationSealBlockEntity seal : seals) {
            if (!seal.pending.isEmpty()) {
                seal.pending.sort(Comparator.<Pending>comparingInt(p -> p.pos().getY())
                        .thenComparingDouble(p -> p.pos().distSqr(seal.worldPosition)));
                seal.setChanged();
            }
        }
        if (taken.isEmpty()) return;
        try {
            blocks.removeIf(taken::contains);
        } catch (UnsupportedOperationException e) {
            // Cannot happen with vanilla lists; the protected blocks are already air, so this is harmless anyway
        }
    }

    private static List<RestorationSealBlockEntity> findSeals(ServerLevel level, List<BlockPos> blocks) {
        Set<RestorationSealBlockEntity> dimSeals = ACTIVE_SEALS.get(level.dimension());
        if (dimSeals == null || dimSeals.isEmpty()) return List.of();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockPos pos : blocks) {
            minX = Math.min(minX, pos.getX());
            maxX = Math.max(maxX, pos.getX());
            minY = Math.min(minY, pos.getY());
            maxY = Math.max(maxY, pos.getY());
            minZ = Math.min(minZ, pos.getZ());
            maxZ = Math.max(maxZ, pos.getZ());
        }
        int r = radius() + 1;
        List<RestorationSealBlockEntity> seals = new ArrayList<>(1);
        for (RestorationSealBlockEntity seal : dimSeals) {
            if (seal.isRemoved() || seal.getLevel() != level) continue;
            BlockPos sp = seal.worldPosition;
            if (sp.getX() >= minX - r && sp.getX() <= maxX + r
                    && sp.getY() >= minY - r && sp.getY() <= maxY + r
                    && sp.getZ() >= minZ - r && sp.getZ() <= maxZ + r) {
                seals.add(seal);
            }
        }
        return seals;
    }

    // ---- Held positions ----

    private static void setBlockQuietly(ServerLevel level, BlockPos pos, BlockState state, int flags) {
        boolean was = editing;
        editing = true;
        try {
            level.setBlock(pos, state, flags);
        } finally {
            editing = was;
        }
    }

    private void hold(ServerLevel level, BlockPos pos) {
        HELD.computeIfAbsent(level.dimension(), k -> new Long2ObjectOpenHashMap<>()).put(pos.asLong(), this);
    }

    private void letGo(BlockPos pos) {
        if (level == null) return;
        Long2ObjectOpenHashMap<RestorationSealBlockEntity> held = HELD.get(level.dimension());
        if (held != null && held.get(pos.asLong()) == this) {
            held.remove(pos.asLong());
            if (held.isEmpty()) HELD.remove(level.dimension());
        }
    }

    private void letGoOfAll() {
        for (Pending p : pending) letGo(p.pos());
        registered = false;
    }

    /** Called before every block change on the server. */
    public static void onSetBlock(ServerLevel level, BlockPos pos, BlockState newState) {
        if (editing || HELD.isEmpty()) return;
        Long2ObjectOpenHashMap<RestorationSealBlockEntity> held = HELD.get(level.dimension());
        if (held == null) return;
        RestorationSealBlockEntity seal = held.get(pos.asLong());
        if (seal == null) return;
        // Water flowing in or fire catching does not count: the seal puts the block back over those
        if (newState.isAir() || newState.is(BlockTags.FIRE) || newState.getBlock() instanceof LiquidBlock) return;
        seal.release(pos, newState);
    }

    private void release(BlockPos pos, BlockState newState) {
        letGo(pos);
        for (Iterator<Pending> it = pending.iterator(); it.hasNext(); ) {
            Pending p = it.next();
            if (!p.pos().equals(pos)) continue;
            it.remove();
            // The same block came back by other means: nothing is owed. Something else went there: hand ours back
            if (!newState.is(p.state().getBlock())) toDrop.add(p);
            setChanged();
            return;
        }
    }

    public static void clearHeld() {
        HELD.clear();
        ACTIVE_SEALS.clear();
    }

    private void trackSeal(Level lvl) {
        if (lvl instanceof ServerLevel serverLevel) {
            ACTIVE_SEALS.computeIfAbsent(serverLevel.dimension(), k -> new HashSet<>(2)).add(this);
        }
    }

    private void untrackSeal() {
        if (level instanceof ServerLevel serverLevel) {
            Set<RestorationSealBlockEntity> set = ACTIVE_SEALS.get(serverLevel.dimension());
            if (set != null) {
                set.remove(this);
                if (set.isEmpty()) ACTIVE_SEALS.remove(serverLevel.dimension());
            }
        }
    }

    @Override
    public void setLevel(Level level) {
        super.setLevel(level);
        if (!isRemoved()) trackSeal(level);
    }

    @Override
    public void clearRemoved() {
        super.clearRemoved();
        trackSeal(level);
    }

    @Override
    public void setRemoved() {
        untrackSeal();
        letGoOfAll();
        super.setRemoved();
    }

    // ---- Rebuilding ----

    public static void serverTick(Level level, BlockPos pos, BlockState state, RestorationSealBlockEntity seal) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        if (!seal.registered) {
            seal.registered = true;
            seal.trackSeal(serverLevel);
            for (Pending p : seal.pending) seal.hold(serverLevel, p.pos());
        }
        if (!seal.toDrop.isEmpty()) {
            for (Pending p : seal.toDrop) {
                BlockPos dropAt = serverLevel.isLoaded(p.pos()) ? p.pos() : pos;
                Block.dropResources(p.state(), serverLevel, dropAt);
            }
            seal.toDrop.clear();
            seal.setChanged();
        }
        if (seal.pending.isEmpty()) {
            if (!seal.restored.isEmpty()) seal.finish(serverLevel);
            return;
        }
        if (serverLevel.getGameTime() < seal.restoreAt) return;
        int done = 0;
        for (int i = 0; i < seal.pending.size() && done < PER_TICK; ) {
            Pending next = seal.pending.get(i);
            Outcome outcome = seal.tryRestore(serverLevel, next);
            if (outcome == Outcome.WAIT) {
                i++;
                continue;
            }
            seal.letGo(next.pos());
            seal.pending.remove(i);
            done++;
        }
        if (done == 0 && ++seal.waited > MAX_WAIT_TICKS) {
            // Someone has been standing in the way for a minute: hand the blocks back as items
            for (Pending stuck : seal.pending) {
                BlockPos dropAt = serverLevel.isLoaded(stuck.pos()) ? stuck.pos() : pos;
                Block.dropResources(stuck.state(), serverLevel, dropAt);
            }
            seal.letGoOfAll();
            seal.pending.clear();
            seal.setChanged();
        } else if (done > 0) {
            seal.waited = 0;
            seal.setChanged();
        }
    }

    private enum Outcome { DONE, WAIT }

    private Outcome tryRestore(ServerLevel level, Pending pending) {
        BlockPos pos = pending.pos();
        if (!level.isLoaded(pos)) return Outcome.WAIT;
        BlockState current = level.getBlockState(pos);
        boolean free = current.isAir() || current.is(Blocks.FIRE) || current.is(Blocks.SOUL_FIRE)
                || (current.getBlock() instanceof LiquidBlock && current.canBeReplaced());
        if (!free) {
            // Something else was built here in the meantime: give the block back as its drops
            Block.dropResources(pending.state(), level, pos);
            return Outcome.DONE;
        }
        if (!pending.state().getCollisionShape(level, pos).isEmpty() && !level.getEntities((Entity) null, new AABB(pos),
                EntitySelector.NO_SPECTATORS.and(e -> e.isAlive() && !e.isSpectator() && e.isPickable())).isEmpty()) {
            return Outcome.WAIT;
        }
        setBlockQuietly(level, pos, pending.state(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        restored.add(pos);
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                3, 0.3, 0.3, 0.3, 0.01);
        if (level.getRandom().nextInt(4) == 0) {
            pending.state().getSounds(level).placeSound().ifPresent(sound ->
                    level.playSound(null, pos, sound.value(), SoundSource.BLOCKS, 0.5f, 1.2f));
        }
        return Outcome.DONE;
    }

    /** Everything is back: now let the blocks notice each other (redstone, water, gravity). */
    private void finish(ServerLevel level) {
        for (BlockPos pos : restored) {
            if (level.isLoaded(pos)) {
                BlockState state = level.getBlockState(pos);
                level.updateNeighborsAt(pos, state.getBlock(), null);
            }
        }
        restored.clear();
        level.playSound(null, worldPosition, SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.BLOCKS, 1.0f, 1.3f);
        setChanged();
    }

    /** The seal was broken with work left: put everything back at once (or drop it if the spot is taken). */
    @Override
    public void preRemoveSideEffects(BlockPos pos, BlockState state) {
        super.preRemoveSideEffects(pos, state);
        if (!(level instanceof ServerLevel serverLevel)) return;
        letGoOfAll();
        for (Pending p : toDrop) {
            BlockPos dropAt = serverLevel.isLoaded(p.pos()) ? p.pos() : worldPosition;
            Block.dropResources(p.state(), serverLevel, dropAt);
        }
        for (Pending p : List.copyOf(pending)) {
            if (!serverLevel.isLoaded(p.pos())) {
                Block.dropResources(p.state(), serverLevel, worldPosition);
                continue;
            }
            BlockState current = serverLevel.getBlockState(p.pos());
            if (current.isAir() || current.canBeReplaced()) {
                setBlockQuietly(serverLevel, p.pos(), p.state(), Block.UPDATE_ALL);
            } else {
                Block.dropResources(p.state(), serverLevel, p.pos());
            }
        }
        for (BlockPos restoredPos : restored) {
            if (serverLevel.isLoaded(restoredPos)) {
                BlockState restoredState = serverLevel.getBlockState(restoredPos);
                serverLevel.updateNeighborsAt(restoredPos, restoredState.getBlock(), null);
            }
        }
        pending.clear();
        toDrop.clear();
        restored.clear();
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        var list = output.list("Pending", Pending.CODEC);
        for (Pending p : pending) list.add(p);
        if (!toDrop.isEmpty()) {
            var owed = output.list("Owed", Pending.CODEC);
            for (Pending p : toDrop) owed.add(p);
        }
        output.putLong("RestoreAt", restoreAt);
        // Blocks already back that still have to tell their neighbours, once the rest is done
        var done = output.list("Restored", BlockPos.CODEC);
        for (BlockPos p : restored) done.add(p);
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        pending.clear();
        for (Pending p : input.listOrEmpty("Pending", Pending.CODEC)) {
            if (pending.size() < MAX_PENDING) pending.add(p);
        }
        toDrop.clear();
        for (Pending p : input.listOrEmpty("Owed", Pending.CODEC)) {
            if (toDrop.size() < MAX_PENDING) toDrop.add(p);
        }
        restoreAt = input.getLongOr("RestoreAt", 0L);
        restored.clear();
        for (BlockPos p : input.listOrEmpty("Restored", BlockPos.CODEC)) {
            if (restored.size() < MAX_PENDING) restored.add(p);
        }
    }
}
