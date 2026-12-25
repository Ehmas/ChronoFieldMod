package com.chronofield.core;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.SolidBucketItem;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BaseCoralWallFanBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.MultifaceBlock;
import net.minecraft.world.level.block.RedstoneWallTorchBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.Fluids;
import org.jetbrains.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Which block states an Era Shifter may move, and how many items of their block each one is worth. */
public final class EraRules {
    /** Properties holding progress that came for free with time or use, and would come back with a swap. */
    private static final Set<String> PROGRESS = Set.of("age", "level", "charges", "bites", "stage", "hatch",
            "moisture", "dusted", "eye", "honey_level", "berries", "hydration");
    private static final List<Property<Integer>> COUNTS = List.of(BlockStateProperties.CANDLES,
            BlockStateProperties.PICKLES, BlockStateProperties.EGGS, BlockStateProperties.LAYERS,
            BlockStateProperties.FLOWER_AMOUNT, BlockStateProperties.SEGMENT_AMOUNT);
    private static final Map<BlockState, Boolean> ELIGIBLE = new IdentityHashMap<>();

    private EraRules() {}

    /** Server thread only. Tags and the surroundings are for the caller to check. */
    public static boolean isEligible(BlockState state) {
        Boolean known = ELIGIBLE.get(state);
        if (known == null) {
            known = compute(state);
            ELIGIBLE.put(state, known);
        }
        return known;
    }

    private static boolean compute(BlockState state) {
        if (state.isAir()) return true;
        if (state.hasBlockEntity() || state.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) < 0) return false;
        Block block = state.getBlock();
        // Only the block the item itself places: a lava cauldron is not worth a cauldron
        if (!(block.asItem() instanceof BlockItem item) || item instanceof SolidBucketItem
                || (item.getBlock() != block && !(block instanceof WallTorchBlock)
                && !(block instanceof RedstoneWallTorchBlock) && !(block instanceof BaseCoralWallFanBlock))) {
            return false;
        }
        // Water that comes with the block itself, as in seagrass, would be free
        if (!state.getFluidState().isEmpty() && !state.hasProperty(BlockStateProperties.WATERLOGGED)) return false;
        for (Property<?> property : state.getProperties()) {
            if (PROGRESS.contains(property.getName())) return false;
        }
        return !state.getValueOrElse(BlockStateProperties.EXTENDED, false);
    }

    /** How many of the block's item the state is made of; the second half of a two-block thing is free. */
    public static int count(BlockState state) {
        if (state.isAir()
                || state.getValueOrElse(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER) == DoubleBlockHalf.UPPER
                || state.getValueOrElse(BlockStateProperties.BED_PART, BedPart.FOOT) == BedPart.HEAD) {
            return 0;
        }
        if (state.getValueOrElse(BlockStateProperties.SLAB_TYPE, SlabType.BOTTOM) == SlabType.DOUBLE) return 2;
        if (state.getBlock() instanceof MultifaceBlock) return MultifaceBlock.availableFaces(state).size();
        for (Property<Integer> property : COUNTS) {
            if (state.hasProperty(property)) return state.getValue(property);
        }
        return 1;
    }

    public static Item item(BlockState state) {
        return state.getBlock().asItem();
    }

    /** Where the other half of a door, bed or tall plant is, or null for a single block. */
    @Nullable
    public static Direction partner(BlockState state) {
        if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
            return state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER
                    ? Direction.UP : Direction.DOWN;
        }
        if (state.hasProperty(BlockStateProperties.BED_PART)
                && state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            Direction facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
            return state.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT ? facing : facing.getOpposite();
        }
        return null;
    }

    /**
     * What actually goes into the world for a stored state: water only where water already is, and nothing
     * held down that no scheduled tick would ever let go again.
     */
    public static BlockState placed(BlockState stored, BlockState current) {
        BlockState result = stored;
        if (result.hasProperty(BlockStateProperties.WATERLOGGED)) {
            result = result.setValue(BlockStateProperties.WATERLOGGED, current.getFluidState().is(Fluids.WATER));
        }
        if (result.getBlock() instanceof ButtonBlock) result = result.setValue(ButtonBlock.POWERED, false);
        if (result.getBlock() instanceof BasePressurePlateBlock) result = result.getBlock().defaultBlockState();
        return result;
    }
}
