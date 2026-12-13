package com.chronofield.loop;

import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.CocoaBlock;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Performs recorded Ghost Worker actions for real. Every item comes from, and goes to, the depot:
 * a container touching the Chrono Anchor. Without a depot the workers only fight bare-handed.
 */
public final class WorkerExecutor {
    private static final double ATTACK_REACH = 4.5;

    private WorkerExecutor() {}

    /**
     * What one action came to.
     *
     * @param problem shown above the echo, or null if there is nothing to say
     * @param waiting the problem solves itself in time (crops growing)
     */
    public record Outcome(@Nullable Component problem, boolean waiting) {
        static final Outcome FINE = new Outcome(null, false);

        static Outcome missing(String key, Object... args) {
            return new Outcome(Component.translatable("status.chronofield." + key, args), false);
        }

        static Outcome growing() {
            return new Outcome(Component.translatable("status.chronofield.growing"), true);
        }
    }

    public static Outcome perform(ServerLevel level, ChronoField field, WorkerAction action) {
        BlockPos pos = action.pos();
        if (!level.isLoaded(pos) || !field.contains(pos)) return Outcome.FINE;
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        // Never harvest inside somebody else's virtual loop: that block would be restored afterwards
        if (manager.isInEphemeralLoopAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)) return Outcome.FINE;

        Container depot = findDepot(level, field.getAnchorPos());
        return switch (action.kind()) {
            case BREAK -> breakBlock(level, depot, action);
            case PLACE -> placeBlock(level, depot, action);
            case ATTACK -> attack(level, field, depot, action);
        };
    }

    @Nullable
    private static Container findDepot(ServerLevel level, @Nullable BlockPos anchor) {
        if (anchor == null || !level.isLoaded(anchor)) return null;
        for (Direction direction : Direction.values()) {
            BlockPos side = anchor.relative(direction);
            if (!level.isLoaded(side) || level.getBlockEntity(side) == null) continue;
            Container container = HopperBlockEntity.getContainerAt(level, side);
            if (container != null) return container;
        }
        return null;
    }

    private static Outcome breakBlock(ServerLevel level, @Nullable Container depot, WorkerAction action) {
        BlockPos pos = action.pos();
        BlockState current = level.getBlockState(pos);
        Block block = current.getBlock();
        float destroySpeed = current.getDestroySpeed(level, pos);
        if (block != action.before().getBlock() || !isWorkable(current) || destroySpeed < 0) {
            return Outcome.FINE;
        }
        // Only harvest crops that have regrown
        if (block instanceof CropBlock crop && crop.isMaxAge(action.before()) && !crop.isMaxAge(current)) {
            return Outcome.growing();
        }
        if (block instanceof NetherWartBlock && current.getValue(NetherWartBlock.AGE) < action.before().getValue(NetherWartBlock.AGE)) {
            return Outcome.growing();
        }
        if (block instanceof CocoaBlock && current.getValue(CocoaBlock.AGE) < action.before().getValue(CocoaBlock.AGE)) {
            return Outcome.growing();
        }
        if (depot == null) return Outcome.missing("no_depot");

        ItemStack tool = findTool(depot, current, action.item());
        if (current.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(current)) {
            return Outcome.missing("no_tool");
        }

        List<ItemStack> drops = Block.getDrops(current, level, pos, null, null, tool);
        if (!fits(depot, drops)) return Outcome.missing("depot_full");
        if (!level.destroyBlock(pos, false)) return Outcome.FINE;
        for (ItemStack drop : drops) {
            deposit(level, depot, pos, drop);
        }
        if (tool.isDamageableItem() && destroySpeed > 0) {
            tool.hurtAndBreak(1, level, null, broken -> {});
        }
        depot.setChanged();
        ChronoFieldManager.get(level).forgetHistoryAt(pos);
        return Outcome.FINE;
    }

    private static void deposit(ServerLevel level, Container depot, BlockPos pos, ItemStack stack) {
        ItemStack leftover = HopperBlockEntity.addItem(null, depot, stack, null);
        if (!leftover.isEmpty()) Block.popResource(level, pos, leftover);
    }

    /** Whether all the stacks could be stored, simulated on copies of the slots. */
    private static boolean fits(Container depot, List<ItemStack> drops) {
        List<ItemStack> slots = new ArrayList<>(depot.getContainerSize());
        for (int i = 0; i < depot.getContainerSize(); i++) {
            slots.add(depot.getItem(i).copy());
        }
        for (ItemStack drop : drops) {
            int remaining = drop.getCount();
            for (int i = 0; i < slots.size() && remaining > 0; i++) {
                ItemStack slot = slots.get(i);
                if (!depot.canPlaceItem(i, drop)) continue;
                int limit = depot.getMaxStackSize(drop);
                if (slot.isEmpty()) {
                    int moved = Math.min(remaining, limit);
                    slots.set(i, drop.copyWithCount(moved));
                    remaining -= moved;
                } else if (ItemStack.isSameItemSameComponents(slot, drop)) {
                    int moved = Math.max(0, Math.min(remaining, limit - slot.getCount()));
                    slot.grow(moved);
                    remaining -= moved;
                }
            }
            if (remaining > 0) return false;
        }
        return true;
    }

    /** The recorded tool if the depot holds one, else any suitable tool when the block demands it, else bare hands. */
    private static ItemStack findTool(Container depot, BlockState state, Item recorded) {
        ItemStack same = find(depot, recorded);
        if (!same.isEmpty() && (!state.requiresCorrectToolForDrops() || same.isCorrectToolForDrops(state))) {
            return same;
        }
        if (state.requiresCorrectToolForDrops()) {
            for (int i = 0; i < depot.getContainerSize(); i++) {
                ItemStack stack = depot.getItem(i);
                if (stack.isDamageableItem() && stack.isCorrectToolForDrops(state)) return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack find(Container depot, Item item) {
        if (item != Items.AIR) {
            for (int i = 0; i < depot.getContainerSize(); i++) {
                ItemStack stack = depot.getItem(i);
                if (stack.is(item)) return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    private static Outcome placeBlock(ServerLevel level, @Nullable Container depot, WorkerAction action) {
        BlockPos pos = action.pos();
        BlockState current = level.getBlockState(pos);
        BlockState state = action.after();
        // An edited save could otherwise turn dirt (or empty chest slots via AIR) into any block at all
        if (action.item() == Items.AIR || !isWorkable(state) || state.getBlock().asItem() != action.item()
                || !level.getWorldBorder().isWithinBounds(pos)) {
            return Outcome.FINE;
        }

        // Stacking onto the same block (slabs, candles...) must start from exactly the recorded state
        boolean stacking = action.before().is(state.getBlock());
        if (stacking ? current != action.before() : !current.canBeReplaced()) return Outcome.FINE;

        if (state.hasProperty(BlockStateProperties.WATERLOGGED)) {
            state = state.setValue(BlockStateProperties.WATERLOGGED, current.getFluidState().is(Fluids.WATER));
        }
        state = Block.updateFromNeighbourShapes(state, level, pos);
        if (state.isAir() || !state.canSurvive(level, pos) || !level.isUnobstructed(state, pos, CollisionContext.empty())) {
            return Outcome.FINE;
        }
        if (depot == null) return Outcome.missing("no_depot");

        for (int i = 0; i < depot.getContainerSize(); i++) {
            ItemStack stack = depot.getItem(i);
            if (stack.isEmpty() || !stack.is(action.item())) continue;
            if (!level.setBlock(pos, state, Block.UPDATE_ALL)) return Outcome.FINE;
            depot.removeItem(i, 1);
            playPlaceSound(level, pos, state);
            depot.setChanged();
            ChronoFieldManager.get(level).forgetHistoryAt(pos);
            return Outcome.FINE;
        }
        return Outcome.missing("no_item", Component.translatable(action.item().getDescriptionId()));
    }

    /** The echo strikes a creature of the recorded kind (any monster for a monster) near where the player stood. */
    private static Outcome attack(ServerLevel level, ChronoField field, @Nullable Container depot, WorkerAction action) {
        Vec3 origin = action.origin();
        EntityType<?> victim = action.victim();
        if (origin == null || victim == null || !Float.isFinite(action.damage()) || action.damage() <= 0.0f) {
            return Outcome.FINE;
        }

        boolean monster = victim.getCategory() == MobCategory.MONSTER;
        Vec3 aim = Vec3.atCenterOf(action.pos());
        LivingEntity target = null;
        for (LivingEntity candidate : level.getEntitiesOfClass(LivingEntity.class,
                new AABB(origin, origin).inflate(ATTACK_REACH),
                e -> isFairGame(e) && (e.getType() == victim || (monster && e instanceof Enemy)))) {
            if (!field.contains(candidate.getX(), candidate.getY() + candidate.getBbHeight() * 0.5, candidate.getZ())) continue;
            if (!inSight(level, origin, candidate)) continue;
            if (target == null || candidate.distanceToSqr(aim) < target.distanceToSqr(aim)) target = candidate;
        }
        if (target == null) return Outcome.FINE;

        ItemStack weapon = ItemStack.EMPTY;
        if (action.item() != Items.AIR) {
            if (depot == null) return Outcome.missing("no_depot");
            weapon = find(depot, action.item());
            if (weapon.isEmpty()) {
                return Outcome.missing("no_weapon", Component.translatable(action.item().getDescriptionId()));
            }
        }

        DamageSource source = new DamageSource(
                level.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE).getOrThrow(DamageTypes.MOB_ATTACK), origin);
        if (!target.hurtServer(level, source, action.damage())) return Outcome.FINE;
        if (weapon.isDamageableItem()) {
            weapon.hurtAndBreak(1, level, null, broken -> {});
            depot.setChanged();
        }
        if (!target.isAlive()) {
            if (depot != null) collectLoot(level, depot, target);
            ChronoFieldManager.get(level).forgetHistoryAt(target.blockPosition());
        }
        return Outcome.FINE;
    }

    /** A player cannot hit through walls, so neither can their echo. */
    private static boolean inSight(ServerLevel level, Vec3 origin, LivingEntity target) {
        Vec3 eye = origin.add(0.0, 1.62, 0.0);
        return hasClearLine(level, eye, target.getEyePosition())
                || hasClearLine(level, eye, target.getBoundingBox().getCenter());
    }

    private static boolean hasClearLine(ServerLevel level, Vec3 from, Vec3 to) {
        return level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE,
                CollisionContext.empty())).getType() == HitResult.Type.MISS;
    }

    /** Players, named creatures, armour stands and pets are never attacked. */
    public static boolean isFairGame(LivingEntity entity) {
        return entity.isAlive()
                && !(entity instanceof Player)
                && !entity.hasCustomName()
                && !(entity instanceof ArmorStand)
                && !(entity instanceof TamableAnimal pet && pet.isTame())
                && !(entity instanceof AbstractHorse horse && horse.isTamed());
    }

    private static void collectLoot(ServerLevel level, Container depot, LivingEntity killed) {
        for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, killed.getBoundingBox().inflate(1.0),
                e -> e.getAge() == 0 && !e.entityTags().contains(ChronoFieldTags.PLAYER_DROP))) {
            ItemStack leftover = HopperBlockEntity.addItem(null, depot, item.getItem().copy(), null);
            if (leftover.isEmpty()) {
                item.discard();
            } else {
                item.setItem(leftover);
            }
        }
        depot.setChanged();
    }

    private static void playPlaceSound(ServerLevel level, BlockPos pos, BlockState state) {
        BlockSoundSet sounds = state.getSounds(level);
        sounds.placeSound().ifPresent(sound -> level.playSound(null, pos, sound.value(), SoundSource.BLOCKS,
                (sounds.volume() + 1.0f) / 2.0f, sounds.pitch() * 0.8f));
    }

    /** Workers leave containers, two-block structures and immune blocks alone. */
    private static boolean isWorkable(BlockState state) {
        return !state.isAir()
                && !state.hasBlockEntity()
                && !state.is(ChronoFieldTags.IMMUNE_BLOCKS)
                && !state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                && !state.hasProperty(BlockStateProperties.BED_PART);
    }
}
