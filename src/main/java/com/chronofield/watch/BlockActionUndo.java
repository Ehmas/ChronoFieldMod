package com.chronofield.watch;

import java.util.Set;
import com.chronofield.block.TemporalCapacitorBlock;
import com.chronofield.core.ChronoFieldManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CandleBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SeaPickleBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.TurtleEggBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Reverses one {@link BlockAction} without creating or destroying items:
 * a broken block only comes back if what it dropped can be taken back.
 */
final class BlockActionUndo {
    private BlockActionUndo() {}

    /**
     * @param droppedBefore ids of all item entities the player's recent actions dropped (drops may have merged)
     */
    static void undo(ServerPlayer player, BlockAction action, Set<UUID> droppedBefore) {
        if (!player.mayBuild() || !worldStillMatches(action)) return;
        for (BlockPos pos : action.before.keySet()) {
            if (!action.level.mayInteract(player, pos)) return;
        }

        List<ItemStack> owed = combine(action.drops.values());
        for (ItemStack stack : owed) {
            if (available(player, action, droppedBefore, stack) < stack.getCount()) return;
        }
        // If XP awarded by this block was collected (or merged into an older orb), require the player
        // to hold enough XP to pay it back so ores cannot be farmed for free XP.
        int liveOrbXp = 0;
        for (Map.Entry<UUID, Integer> orb : action.experience.entrySet()) {
            Entity entity = action.level.getEntity(orb.getKey());
            if (entity != null && !entity.isRemoved()) {
                liveOrbXp += orb.getValue();
            }
        }
        int totalXp = Math.max(action.awardedXp, action.experience.values().stream().mapToInt(Integer::intValue).sum());
        int missingXp = Math.max(0, totalXp - liveOrbXp);
        if (missingXp > 0 && TemporalCapacitorBlock.experiencePoints(player) < missingXp) {
            return;
        }
        for (ItemStack stack : owed) {
            reclaim(player, action, droppedBefore, stack);
        }
        reclaimExperience(player, action, missingXp);

        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(action.level);
        for (Map.Entry<BlockPos, BlockState> entry : action.before.entrySet()) {
            BlockPos pos = entry.getKey();
            action.level.setBlock(pos, entry.getValue(),
                    Block.UPDATE_ALL | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);
            // A field rewinding across this change would apply it twice, so its history starts afresh
            if (manager != null) {
                manager.forgetHistoryAt(pos);
                manager.retractWorkerActionsAt(pos);
            }
            action.level.sendParticles(ParticleTypes.REVERSE_PORTAL,
                    pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 6, 0.25, 0.25, 0.25, 0.01);
        }

        if (!action.refund.isEmpty()) {
            ItemStack refund = action.refund.copy();
            if (!player.getInventory().add(refund) && !refund.isEmpty()) {
                net.minecraft.world.entity.item.ItemEntity drop = player.spawnAtLocation(action.level, refund);
                if (drop != null) drop.addTag(com.chronofield.core.ChronoFieldTags.PLAYER_DROP);
            }
        }
    }

    /** Skip the action if anything else has changed those blocks since (growth and redstone states are fine). */
    private static boolean worldStillMatches(BlockAction action) {
        for (Map.Entry<BlockPos, BlockState> entry : action.after.entrySet()) {
            BlockPos pos = entry.getKey();
            if (!action.level.isLoaded(pos)) return false;
            BlockState current = action.level.getBlockState(pos);
            BlockState expected = entry.getValue();
            BlockState before = action.before.get(pos);
            // Stacked/counted states (double slabs, candles, snow layers, pickles, turtle eggs, flower amount)
            // must always match exact state so another player's stacked additions are never destroyed!
            boolean hasCountState = expected.hasProperty(SlabBlock.TYPE)
                    || expected.hasProperty(CandleBlock.CANDLES)
                    || expected.hasProperty(SeaPickleBlock.PICKLES)
                    || expected.hasProperty(TurtleEggBlock.EGGS)
                    || expected.hasProperty(SnowLayerBlock.LAYERS)
                    || expected.hasProperty(BlockStateProperties.FLOWER_AMOUNT)
                    || expected.hasProperty(BlockStateProperties.WATERLOGGED)
                    || expected.hasProperty(BlockStateProperties.BITES)
                    || expected.hasProperty(BlockStateProperties.RESPAWN_ANCHOR_CHARGES)
                    || expected.hasProperty(BlockStateProperties.LEVEL_COMPOSTER)
                    || expected.hasProperty(BlockStateProperties.LEVEL_CAULDRON)
                    || expected.hasProperty(BlockStateProperties.SEGMENT_AMOUNT);
            if ((before != null && before.is(expected.getBlock())) || hasCountState) {
                if (!current.equals(expected)) return false;
                continue;
            }
            boolean floodedHole = expected.isAir() && current.getBlock() instanceof LiquidBlock
                    && !current.getFluidState().isSource();
            if (!current.is(expected.getBlock()) && !floodedHole) return false;
        }
        return true;
    }

    private static List<ItemStack> combine(Iterable<ItemStack> stacks) {
        List<ItemStack> combined = new ArrayList<>(2);
        outer:
        for (ItemStack stack : stacks) {
            for (ItemStack existing : combined) {
                if (ItemStack.isSameItemSameComponents(existing, stack)) {
                    existing.grow(stack.getCount());
                    continue outer;
                }
            }
            combined.add(stack.copy());
        }
        return combined;
    }

    /** Dropped item entities that may still hold our items: this action's own first, then the others. */
    private static List<ItemEntity> groundSources(BlockAction action, Set<UUID> droppedBefore, ItemStack wanted) {
        List<ItemEntity> sources = new ArrayList<>(2);
        List<UUID> ids = new ArrayList<>(action.drops.keySet());
        ids.addAll(droppedBefore);
        for (UUID id : ids) {
            Entity entity = action.level.getEntity(id);
            if (entity instanceof ItemEntity item && !item.isRemoved() && !sources.contains(item)
                    && ItemStack.isSameItemSameComponents(item.getItem(), wanted)) {
                sources.add(item);
            }
        }
        return sources;
    }

    private static int available(ServerPlayer player, BlockAction action, Set<UUID> droppedBefore, ItemStack wanted) {
        int count = 0;
        for (ItemEntity item : groundSources(action, droppedBefore, wanted)) {
            count += item.getItem().getCount();
        }
        Inventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (ItemStack.isSameItemSameComponents(stack, wanted)) count += stack.getCount();
        }
        return count;
    }

    private static void reclaim(ServerPlayer player, BlockAction action, Set<UUID> droppedBefore, ItemStack wanted) {
        int remaining = wanted.getCount();
        for (ItemEntity item : groundSources(action, droppedBefore, wanted)) {
            if (remaining <= 0) return;
            ItemStack stack = item.getItem().copy();
            int taken = Math.min(remaining, stack.getCount());
            remaining -= taken;
            stack.shrink(taken);
            if (stack.isEmpty()) {
                item.discard();
            } else {
                item.setItem(stack);
            }
        }
        Inventory inventory = player.getInventory();
        boolean changedInventory = false;
        for (int i = 0; i < inventory.getContainerSize() && remaining > 0; i++) {
            ItemStack stack = inventory.getItem(i);
            if (ItemStack.isSameItemSameComponents(stack, wanted)) {
                int taken = Math.min(remaining, stack.getCount());
                remaining -= taken;
                stack.shrink(taken);
                changedInventory = true;
            }
        }
        if (changedInventory) {
            inventory.setChanged();
        }
    }

    private static void reclaimExperience(ServerPlayer player, BlockAction action, int missingXp) {
        for (Map.Entry<UUID, Integer> orb : action.experience.entrySet()) {
            Entity entity = action.level.getEntity(orb.getKey());
            if (entity != null && !entity.isRemoved()) {
                entity.discard();
            }
        }
        if (missingXp > 0) {
            player.giveExperiencePoints(-missingXp);
        }
    }
}
