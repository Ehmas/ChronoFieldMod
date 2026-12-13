package com.chronofield.loop;

import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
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
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Performs recorded Ghost Worker actions for real. Every item comes from, and goes to, the depot:
 * a container touching the Chrono Anchor. Without a depot the workers do nothing.
 */
public final class WorkerExecutor {
    private WorkerExecutor() {}

    public static void perform(ServerLevel level, ChronoField field, WorkerAction action) {
        BlockPos pos = action.pos();
        if (!level.isLoaded(pos) || !field.contains(pos)) return;
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        // Never harvest inside somebody else's virtual loop: that block would be restored afterwards
        if (manager.isInEphemeralLoopAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)) return;

        Container depot = findDepot(level, field.getAnchorPos());
        if (depot == null) return;

        boolean changed = action.kind() == WorkerAction.Kind.BREAK
                ? breakBlock(level, depot, action)
                : placeBlock(level, depot, action);

        if (changed) {
            depot.setChanged();
            // Rewinding across real worker output would duplicate it, so start history afresh here
            for (ChronoField f : manager.getSpatialIndex().queryPoint(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)) {
                f.getCausalityRecorder().clear();
            }
        }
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

    private static boolean breakBlock(ServerLevel level, Container depot, WorkerAction action) {
        BlockPos pos = action.pos();
        BlockState current = level.getBlockState(pos);
        Block block = current.getBlock();
        if (block != action.before().getBlock() || !isWorkable(current) || current.getDestroySpeed(level, pos) < 0) {
            return false;
        }
        // Only harvest crops that have regrown
        if (block instanceof CropBlock crop && crop.isMaxAge(action.before()) && !crop.isMaxAge(current)) return false;
        if (block instanceof NetherWartBlock && current.getValue(NetherWartBlock.AGE) < action.before().getValue(NetherWartBlock.AGE)) {
            return false;
        }

        ItemStack tool = findTool(depot, current, action.item());
        if (current.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(current)) return false;

        List<ItemStack> drops = Block.getDrops(current, level, pos, null, null, tool);
        if (!level.destroyBlock(pos, false)) return false;
        for (ItemStack drop : drops) {
            ItemStack leftover = HopperBlockEntity.addItem(null, depot, drop, null);
            if (!leftover.isEmpty()) Block.popResource(level, pos, leftover);
        }
        if (tool.isDamageableItem() && action.before().getDestroySpeed(level, pos) > 0) {
            tool.hurtAndBreak(1, level, null, broken -> {});
        }
        return true;
    }

    /** The recorded tool if the depot holds one, else any suitable tool when the block demands it, else bare hands. */
    private static ItemStack findTool(Container depot, BlockState state, Item recorded) {
        if (recorded != Items.AIR) {
            for (int i = 0; i < depot.getContainerSize(); i++) {
                ItemStack stack = depot.getItem(i);
                if (stack.is(recorded)) return stack;
            }
        }
        if (state.requiresCorrectToolForDrops()) {
            for (int i = 0; i < depot.getContainerSize(); i++) {
                ItemStack stack = depot.getItem(i);
                if (stack.isDamageableItem() && stack.isCorrectToolForDrops(state)) return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    private static boolean placeBlock(ServerLevel level, Container depot, WorkerAction action) {
        BlockPos pos = action.pos();
        BlockState current = level.getBlockState(pos);
        BlockState state = action.after();
        if (!isWorkable(state)) return false;

        // Stacking onto the same block (slabs, candles...) must start from exactly the recorded state
        boolean stacking = action.before().is(state.getBlock());
        if (stacking ? current != action.before() : !current.canBeReplaced()) return false;

        if (state.hasProperty(BlockStateProperties.WATERLOGGED)) {
            state = state.setValue(BlockStateProperties.WATERLOGGED, current.getFluidState().is(Fluids.WATER));
        }
        state = Block.updateFromNeighbourShapes(state, level, pos);
        if (state.isAir() || !state.canSurvive(level, pos) || !level.isUnobstructed(state, pos, CollisionContext.empty())) {
            return false;
        }

        for (int i = 0; i < depot.getContainerSize(); i++) {
            ItemStack stack = depot.getItem(i);
            if (!stack.is(action.item())) continue;
            if (!level.setBlock(pos, state, Block.UPDATE_ALL)) return false;
            depot.removeItem(i, 1);
            playPlaceSound(level, pos, state);
            return true;
        }
        return false;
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
