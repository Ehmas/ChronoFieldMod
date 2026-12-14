package com.chronofield.loop;

import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.arrow.SpectralArrow;
import net.minecraft.world.item.BoneMealItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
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

    /** Marks arrows a worker shot: they spare players, pets and named creatures (see AbstractArrowMixin). */
    public static final String ECHO_ARROW_TAG = "chronofield_echo_arrow";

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
            case SHOOT -> shootArrow(level, field, depot, action);
            case INTERACT -> interactBlock(level, depot, action);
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

    /** The echo fires a real arrow using a bow and arrow from the depot along the recorded trajectory. */
    private static Outcome shootArrow(ServerLevel level, ChronoField field, @Nullable Container depot, WorkerAction action) {
        Vec3 origin = action.origin();
        Vec3 velocity = action.velocity();
        if (origin == null || velocity == null || velocity.lengthSqr() <= 1.0E-4) {
            return Outcome.FINE;
        }
        if (!field.contains(origin.x, origin.y, origin.z)) return Outcome.FINE;
        if (depot == null) return Outcome.missing("no_depot");

        Item bowItem = action.item() != Items.AIR ? action.item() : Items.BOW;
        ItemStack bow = find(depot, bowItem);
        if (bow.isEmpty()) {
            return Outcome.missing("no_weapon", Component.translatable(bowItem.getDescriptionId()));
        }

        Item preferredAmmo = action.ammo() != Items.AIR ? action.ammo() : Items.ARROW;
        int arrowSlot = findSlot(depot, preferredAmmo);
        if (arrowSlot < 0 && preferredAmmo != Items.ARROW) {
            arrowSlot = findSlot(depot, Items.ARROW);
        }
        if (arrowSlot < 0) {
            return Outcome.missing("no_item", Component.translatable(preferredAmmo.getDescriptionId()));
        }

        ItemStack consumed = depot.removeItem(arrowSlot, 1);
        if (consumed.isEmpty()) {
            return Outcome.missing("no_item", Component.translatable(preferredAmmo.getDescriptionId()));
        }

        ItemStack bowSnapshot = bow.copy();
        if (bow.isDamageableItem()) {
            bow.hurtAndBreak(1, level, null, broken -> {});
        }
        depot.setChanged();

        ItemStack pickupStack = consumed.copyWithCount(1);
        AbstractArrow projectile = consumed.is(Items.SPECTRAL_ARROW)
                ? new SpectralArrow(level, origin.x, origin.y, origin.z, pickupStack, bowSnapshot)
                : new Arrow(level, origin.x, origin.y, origin.z, pickupStack, bowSnapshot);
        projectile.pickup = AbstractArrow.Pickup.ALLOWED;
        projectile.addTag(ECHO_ARROW_TAG);

        Vec3 clampedVel = velocity.length() > 3.2 ? velocity.normalize().scale(3.2) : velocity;
        projectile.setDeltaMovement(clampedVel);
        double horiz = Math.hypot(clampedVel.x, clampedVel.z);
        projectile.setYRot((float) (Math.atan2(clampedVel.x, clampedVel.z) * (180.0 / Math.PI)));
        projectile.setXRot((float) (Math.atan2(clampedVel.y, horiz) * (180.0 / Math.PI)));
        projectile.yRotO = projectile.getYRot();
        projectile.xRotO = projectile.getXRot();

        double baseDamage = Float.isFinite(action.damage()) ? Math.clamp(action.damage(), 1.0, 4.0) : 2.0;
        projectile.setBaseDamage(baseDamage);
        projectile.setCritArrow(baseDamage >= 2.5);

        level.addFreshEntity(projectile);
        level.playSound(null, origin.x, origin.y, origin.z, SoundEvents.ARROW_SHOOT, SoundSource.PLAYERS, 0.8f, 1.0f);
        return Outcome.FINE;
    }

    /** Replays safe block interactions: bonemeal fertilizing, sweet berry harvesting, and hoe/shovel/axe transforms. */
    private static Outcome interactBlock(ServerLevel level, @Nullable Container depot, WorkerAction action) {
        BlockPos pos = action.pos();
        BlockState current = level.getBlockState(pos);
        if (!level.getWorldBorder().isWithinBounds(pos)) return Outcome.FINE;

        // 1. Bone Meal fertilizing
        if (action.item() == Items.BONE_MEAL) {
            if (current.isAir() || current.is(ChronoFieldTags.IMMUNE_BLOCKS)) return Outcome.FINE;
            if (depot == null) return Outcome.missing("no_depot");
            int slot = findSlot(depot, Items.BONE_MEAL);
            if (slot < 0) {
                return Outcome.missing("no_item", Component.translatable(Items.BONE_MEAL.getDescriptionId()));
            }
            ItemStack single = depot.getItem(slot).copyWithCount(1);
            if (BoneMealItem.growCrop(single, level, pos)) {
                depot.removeItem(slot, 1);
                depot.setChanged();
                level.levelEvent(1505, pos, 15);
                ChronoFieldManager.get(level).forgetHistoryAt(pos);
            }
            return Outcome.FINE;
        }

        // 2. Sweet Berry Bush harvesting
        if (current.getBlock() instanceof SweetBerryBushBlock) {
            int age = current.getValue(SweetBerryBushBlock.AGE);
            if (age < 2) return Outcome.growing();
            if (depot == null) return Outcome.missing("no_depot");
            int count = 1 + level.getRandom().nextInt(2) + (age == 3 ? 1 : 0);
            List<ItemStack> drops = List.of(new ItemStack(Items.SWEET_BERRIES, count));
            if (!fits(depot, drops)) return Outcome.missing("depot_full");
            level.setBlock(pos, current.setValue(SweetBerryBushBlock.AGE, 1), Block.UPDATE_CLIENTS);
            deposit(level, depot, pos, drops.getFirst());
            depot.setChanged();
            level.playSound(null, pos, SoundEvents.SWEET_BERRY_BUSH_PICK_BERRIES, SoundSource.BLOCKS,
                    1.0f, 0.8f + level.getRandom().nextFloat() * 0.4f);
            ChronoFieldManager.get(level).forgetHistoryAt(pos);
            return Outcome.FINE;
        }

        // 3. Safe tool block transformations (Hoe tilling, Shovel pathing, Axe stripping)
        BlockState after = action.after();
        if (!isValidToolTransform(level, pos, action.item(), action.before(), current, after)) {
            return Outcome.FINE;
        }
        if (depot == null) return Outcome.missing("no_depot");

        ItemStack tool = findMatchingTool(depot, action.item());
        if (tool.isEmpty()) return Outcome.missing("no_tool");

        if (!level.setBlock(pos, after, Block.UPDATE_ALL)) return Outcome.FINE;
        if (tool.isDamageableItem()) {
            tool.hurtAndBreak(1, level, null, broken -> {});
        }
        depot.setChanged();

        SoundEvent sound = SoundEvents.HOE_TILL.value();
        if (action.item().builtInRegistryHolder().is(ItemTags.SHOVELS)) {
            sound = SoundEvents.SHOVEL_FLATTEN.value();
        } else if (action.item().builtInRegistryHolder().is(ItemTags.AXES)) {
            sound = SoundEvents.AXE_STRIP.value();
        }
        level.playSound(null, pos, sound, SoundSource.BLOCKS, 1.0f, 1.0f);
        ChronoFieldManager.get(level).forgetHistoryAt(pos);
        return Outcome.FINE;
    }

    private static int findSlot(Container depot, Item item) {
        if (item == Items.AIR) return -1;
        for (int i = 0; i < depot.getContainerSize(); i++) {
            ItemStack stack = depot.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) return i;
        }
        return -1;
    }

    private static ItemStack findMatchingTool(Container depot, Item recorded) {
        ItemStack exact = find(depot, recorded);
        if (!exact.isEmpty()) return exact;
        TagKey<Item> tag = null;
        if (recorded.builtInRegistryHolder().is(ItemTags.HOES)) tag = ItemTags.HOES;
        else if (recorded.builtInRegistryHolder().is(ItemTags.SHOVELS)) tag = ItemTags.SHOVELS;
        else if (recorded.builtInRegistryHolder().is(ItemTags.AXES)) tag = ItemTags.AXES;
        if (tag != null) {
            for (int i = 0; i < depot.getContainerSize(); i++) {
                ItemStack stack = depot.getItem(i);
                if (!stack.isEmpty() && stack.is(tag)) return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    /** Whitelists safe vanilla tool transformations so edited saves cannot conjure arbitrary blocks. */
    public static boolean isValidToolTransform(ServerLevel level, BlockPos pos, Item tool,
                                               BlockState recordedBefore, BlockState current, BlockState after) {
        if (tool == Items.AIR || !isWorkable(current) || !isWorkable(after)) return false;
        if (current.getBlock() != recordedBefore.getBlock() || current.getBlock() == after.getBlock()) return false;

        if (tool.builtInRegistryHolder().is(ItemTags.HOES)) {
            if (after.is(Blocks.FARMLAND)) {
                return level.getBlockState(pos.above()).isAir()
                        && (current.is(Blocks.DIRT) || current.is(Blocks.GRASS_BLOCK) || current.is(Blocks.DIRT_PATH));
            }
            if (after.is(Blocks.DIRT)) {
                return current.is(Blocks.COARSE_DIRT) || current.is(Blocks.ROOTED_DIRT);
            }
            return false;
        }
        if (tool.builtInRegistryHolder().is(ItemTags.SHOVELS)) {
            return after.is(Blocks.DIRT_PATH)
                    && level.getBlockState(pos.above()).isAir()
                    && (current.is(Blocks.GRASS_BLOCK) || current.is(Blocks.DIRT) || current.is(Blocks.PODZOL)
                    || current.is(Blocks.COARSE_DIRT) || current.is(Blocks.MYCELIUM) || current.is(Blocks.ROOTED_DIRT));
        }
        if (tool.builtInRegistryHolder().is(ItemTags.AXES)) {
            Identifier beforeId = BuiltInRegistries.BLOCK.getKey(current.getBlock());
            Identifier afterId = BuiltInRegistries.BLOCK.getKey(after.getBlock());
            return beforeId.getNamespace().equals(afterId.getNamespace())
                    && afterId.getPath().equals("stripped_" + beforeId.getPath());
        }
        return false;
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
