package com.chronofield.watch;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.feature.ChronoGates;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Map;

/**
 * Watches the world while a player breaks or places a block (server thread only), for the Pocket Watch and
 * for Chronometer Gate runs.
 * Outside of that window the hooks cost a single null check.
 */
public final class BlockActionCapture {
    private static BlockAction current;
    private static ServerPlayer actor;
    private static int depth;

    private BlockActionCapture() {}

    public static void clear() {
        current = null;
        actor = null;
        depth = 0;
    }

    /** Resets capture state if a prior hook threw an exception mid-action so future captures still work. */
    static void resetIfLeaked() {
        if (depth != 0 || current != null || actor != null) {
            clear();
        }
    }

    public static void begin(ServerPlayer player, ItemStack refund) {
        if (depth++ > 0) return; // nested call: part of the outer action
        long sequence = PocketWatchRewinder.nextSequence(player);
        if (sequence < 0 && !ChronoGates.isRunning(player.getUUID())) return;
        actor = player;
        current = new BlockAction(player.level(), sequence, refund);
    }

    public static void end() {
        if (depth == 0 || --depth > 0) return;
        BlockAction action = current;
        ServerPlayer player = actor;
        current = null;
        actor = null;
        if (action == null) return;
        ChronoGates.onBlocksChanged(player, action.before);
        if (action.sequence < 0 || !finish(action)) return;
        PocketWatchRewinder.remember(player, action);
    }

    /** Before a block changes. */
    public static void onSetBlock(ServerLevel level, BlockPos pos) {
        BlockAction action = current;
        if (action == null || action.level != level || action.before.containsKey(pos)) return;
        action.before.put(pos.immutable(), level.getBlockState(pos));
    }

    public static void onExperienceAwarded(ServerLevel level, int amount) {
        BlockAction action = current;
        if (action == null || action.level != level || amount <= 0) return;
        action.awardedXp += amount;
    }

    public static void onEntityAdded(Entity entity, ServerLevel level) {
        BlockAction action = current;
        if (action == null || action.level != level) return;
        if (entity instanceof ItemEntity item) {
            action.drops.put(item.getUUID(), item.getItem().copy());
        } else if (entity instanceof ExperienceOrb orb) {
            action.experience.put(orb.getUUID(), orb.getValue());
        } else {
            // Ignited TNT, falling blocks, silverfish, etc. cannot be cleanly un-spawned by Pocket Watch
            action.unsafe = true;
        }
    }

    /** Returns false for actions that changed nothing or that cannot be reversed safely. */
    private static boolean finish(BlockAction action) {
        if (action.unsafe) return false;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(action.level);
        var iterator = action.before.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<BlockPos, BlockState> entry = iterator.next();
            BlockPos pos = entry.getKey();
            BlockState before = entry.getValue();
            BlockState after = action.level.getBlockState(pos);
            if (before == after) {
                iterator.remove();
                continue;
            }
            // A neighbouring hopper, comparator... that merely changed state follows by itself
            if (before.hasBlockEntity() && before.getBlock() == after.getBlock()) {
                iterator.remove();
                continue;
            }
            // Containers would spill or swallow their contents; loop playback restores blocks on its own
            if (before.hasBlockEntity() || after.hasBlockEntity()
                    || (manager != null && manager.isLoopVirtualAt(pos))) return false;
            action.after.put(pos, after);
        }
        return !action.before.isEmpty();
    }
}
