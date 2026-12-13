package com.chronofield.causality;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.CausalityMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/**
 * Anti-Dupe Causality Ledger:
 * Tracks items taken out of a ChronoField (from containers or item pickups) so that rewinding
 * the field cannot duplicate diamonds or other items.
 * - STRICT mode: removes the causally linked item from the player's inventory when restoring.
 * - SOFT mode: strips the already-extracted item count from the restored container/entity.
 */
public final class CausalityLedger {
    public record LedgerEntry(
            UUID holderPlayerId,
            Identifier itemId,
            int count,
            BlockPos sourcePos,
            long recordedGameTime
    ) {}

    private final List<LedgerEntry> entries = new ArrayList<>();
    private final List<UUID> extractedItemEntityIds = new ArrayList<>();

    public void recordExtraction(UUID playerId, ItemStack stack, BlockPos sourcePos, long gameTime) {
        if (stack.isEmpty()) return;
        Identifier itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        entries.add(new LedgerEntry(playerId, itemId, stack.getCount(), sourcePos.immutable(), gameTime));
        // Bound ledger size to prevent unbounded growth
        while (entries.size() > 512) {
            entries.removeFirst();
        }
    }

    public void recordPickedUpEntity(UUID itemEntityId, UUID playerId, ItemStack stack, BlockPos pos, long gameTime) {
        extractedItemEntityIds.add(itemEntityId);
        while (extractedItemEntityIds.size() > 512) {
            extractedItemEntityIds.removeFirst();
        }
        recordExtraction(playerId, stack, pos, gameTime);
    }

    public boolean wasEntityPickedUp(UUID entityId) {
        return extractedItemEntityIds.contains(entityId);
    }

    /**
     * Reconciles a restored container against the causality ledger during Rewind.
     */
    public void reconcileRestoredContainer(ServerLevel level, BlockPos pos, Container container, long restoredTick) {
        CausalityMode mode = ChronoFieldConfig.get().getCausalityMode();
        Iterator<LedgerEntry> it = entries.iterator();
        while (it.hasNext()) {
            LedgerEntry entry = it.next();
            if (entry.recordedGameTime() < restoredTick) continue;
            if (!entry.sourcePos().equals(pos) && entry.sourcePos().distManhattan(pos) > 6) continue;

            Item item = BuiltInRegistries.ITEM.getValue(entry.itemId());
            if (item == null) {
                it.remove();
                continue;
            }

            if (mode == CausalityMode.STRICT) {
                // Attempt to pull the item back from the player's inventory so total count stays conserved
                ServerPlayer player = level.getServer().getPlayerList().getPlayer(entry.holderPlayerId());
                int reclaimed = 0;
                if (player != null) {
                    reclaimed = removeFromPlayerInventory(player.getInventory(), item, entry.count());
                }
                int missing = entry.count() - reclaimed;
                if (missing > 0) {
                    // Couldn't reclaim all from player (e.g., player offline or item spent): strip remainder from container
                    removeFromContainer(container, item, missing);
                }
            } else {
                // SOFT causality: leave the player's item intact, remove it from the rewound container slot
                removeFromContainer(container, item, entry.count());
            }
            it.remove();
        }
    }

    /**
     * Reconciles a dropped ItemEntity about to be respawned by Rewind.
     * Returns true if the item is permitted to respawn (and in STRICT mode reclaims it from player).
     */
    public boolean allowItemEntityRespawn(ServerLevel level, UUID entityId, Item item, int count, long restoredTick) {
        if (!extractedItemEntityIds.contains(entityId)) {
            return true;
        }
        CausalityMode mode = ChronoFieldConfig.get().getCausalityMode();
        Iterator<LedgerEntry> it = entries.iterator();
        while (it.hasNext()) {
            LedgerEntry entry = it.next();
            if (entry.recordedGameTime() < restoredTick) continue;
            Identifier expectedId = BuiltInRegistries.ITEM.getKey(item);
            if (!entry.itemId().equals(expectedId)) continue;

            if (mode == CausalityMode.STRICT) {
                ServerPlayer player = level.getServer().getPlayerList().getPlayer(entry.holderPlayerId());
                if (player != null) {
                    int reclaimed = removeFromPlayerInventory(player.getInventory(), item, count);
                    if (reclaimed >= count) {
                        it.remove();
                        extractedItemEntityIds.remove(entityId);
                        return true;
                    }
                }
                // Could not reclaim -> deny respawn to prevent duplication
                return false;
            } else {
                // SOFT causality: player keeps item, do not respawn duplicate dropped item
                return false;
            }
        }
        return false;
    }

    private static int removeFromPlayerInventory(Inventory inv, Item item, int maxToRemove) {
        int removed = 0;
        for (int i = 0; i < inv.getContainerSize() && removed < maxToRemove; i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                int take = Math.min(stack.getCount(), maxToRemove - removed);
                stack.shrink(take);
                removed += take;
            }
        }
        if (removed > 0) {
            inv.setChanged();
        }
        return removed;
    }

    private static int removeFromContainer(Container container, Item item, int maxToRemove) {
        int removed = 0;
        for (int i = 0; i < container.getContainerSize() && removed < maxToRemove; i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) {
                int take = Math.min(stack.getCount(), maxToRemove - removed);
                stack.shrink(take);
                removed += take;
            }
        }
        if (removed > 0) {
            container.setChanged();
        }
        return removed;
    }

    public void pruneBefore(long minGameTime) {
        entries.removeIf(e -> e.recordedGameTime() < minGameTime);
    }

    public void clear() {
        entries.clear();
        extractedItemEntityIds.clear();
    }

    public int entryCount() {
        return entries.size();
    }
}
