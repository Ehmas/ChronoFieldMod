package com.chronofield.causality;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.CausalityMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.npc.InventoryCarrier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Anti-Dupe Causality Ledger:
 * Tracks items taken out of a ChronoField (from containers or item pickups) so that rewinding
 * the field cannot duplicate diamonds or other items.
 * - STRICT mode: removes the causally linked item from the player's inventory when restoring.
 * - SOFT mode: strips the already-extracted item count from the restored container/entity.
 */
public final class CausalityLedger {
    public static final class LedgerEntry {
        private final UUID holderPlayerId;
        private final ItemStack template;
        private final int count;
        private final BlockPos sourcePos;
        private final long recordedGameTime;
        private boolean reclaimedFromPlayer;
        private int reclaimedCount;
        /** What each restored container gave back of this entry, by position. */
        private final Map<BlockPos, Integer> paid = new HashMap<>(2);

        LedgerEntry(UUID holderPlayerId, ItemStack template, int count, BlockPos sourcePos, long recordedGameTime) {
            this.holderPlayerId = holderPlayerId;
            this.template = template;
            this.count = count;
            this.sourcePos = sourcePos;
            this.recordedGameTime = recordedGameTime;
        }

        public UUID holderPlayerId() {
            return holderPlayerId;
        }

        public ItemStack template() {
            return template;
        }

        public Identifier itemId() {
            return BuiltInRegistries.ITEM.getKey(template.getItem());
        }

        public int count() {
            return count;
        }

        public BlockPos sourcePos() {
            return sourcePos;
        }

        public long recordedGameTime() {
            return recordedGameTime;
        }
    }

    /** Who took an item off the ground: a player, or else the container at {@code sourcePos}. */
    private static final class Pickup {
        @Nullable final UUID holderPlayerId;
        final BlockPos sourcePos;
        final long recordedGameTime;
        ItemStack stack;

        Pickup(@Nullable UUID holderPlayerId, BlockPos sourcePos, long recordedGameTime, ItemStack stack) {
            this.holderPlayerId = holderPlayerId;
            this.sourcePos = sourcePos;
            this.recordedGameTime = recordedGameTime;
            this.stack = stack;
        }
    }

    private static final int MAX_ENTRIES = 512;

    private final List<LedgerEntry> entries = new ArrayList<>();
    private final Map<UUID, Pickup> pickups = new LinkedHashMap<>();
    // Positions whose containers were broken during this rewind pass (pos -> latest broken tick)
    private final Map<BlockPos, Long> brokenContainers = new LinkedHashMap<>();
    // Gone for good: whoever took them cannot be made to give them back
    private final Set<UUID> consumed = new LinkedHashSet<>();

    public void recordExtraction(UUID playerId, ItemStack stack, BlockPos sourcePos, long gameTime) {
        if (stack.isEmpty()) return;
        entries.add(new LedgerEntry(playerId, stack.copyWithCount(1), stack.getCount(), sourcePos.immutable(), gameTime));
        // Bound ledger size to prevent unbounded growth
        while (entries.size() > MAX_ENTRIES) {
            entries.removeFirst();
        }
    }

    public void recordPickedUpEntity(UUID itemEntityId, @Nullable UUID playerId, ItemStack stack, BlockPos pos, long gameTime) {
        if (stack.isEmpty()) return;
        Pickup existing = pickups.get(itemEntityId);
        if (existing != null && ItemStack.isSameItemSameComponents(existing.stack, stack)) {
            existing.stack.grow(stack.getCount());
            return;
        }
        pickups.put(itemEntityId, new Pickup(playerId, pos.immutable(), gameTime, stack.copy()));
        if (pickups.size() > MAX_ENTRIES) {
            pickups.remove(pickups.keySet().iterator().next());
        }
    }

    public boolean wasEntityPickedUp(UUID entityId) {
        return pickups.containsKey(entityId);
    }

    /** True if any ground item near {@code pos} was picked up at or after {@code sinceGameTime}. */
    public boolean hasPickupNear(BlockPos pos, long sinceGameTime) {
        if (pickups.isEmpty()) return false;
        for (Pickup pickup : pickups.values()) {
            if (pickup.recordedGameTime >= sinceGameTime && pickup.sourcePos.distManhattan(pos) <= 4) {
                return true;
            }
        }
        return false;
    }

    /** An entity taken by something that keeps it: it must never be respawned. */
    public void recordConsumed(UUID entityId) {
        consumed.add(entityId);
        if (consumed.size() > MAX_ENTRIES) {
            consumed.remove(consumed.iterator().next());
        }
    }

    public boolean wasConsumed(UUID entityId) {
        return consumed.contains(entityId);
    }

    public void reconcileRestoredContainer(ServerLevel level, BlockPos pos, Container container, long restoredTick, boolean wasBroken) {
        CausalityMode mode = ChronoFieldConfig.get().getCausalityMode();
        if (wasBroken) {
            BlockPos immutablePos = pos.immutable();
            brokenContainers.merge(immutablePos, restoredTick, Math::max);
            while (brokenContainers.size() > MAX_ENTRIES) {
                brokenContainers.remove(brokenContainers.keySet().iterator().next());
            }
        }
        Long brokenAt = brokenContainers.get(pos);
        boolean effectivelyBroken = wasBroken || (brokenAt != null && restoredTick <= brokenAt);

        for (LedgerEntry entry : entries) {
            if (entry.recordedGameTime() < restoredTick) continue;
            if (!entry.sourcePos().equals(pos) && entry.sourcePos().distManhattan(pos) > 6) continue;

            if (mode == CausalityMode.STRICT) {
                // Reclaim from the player only once per entry across multiple earlier BlockDeltas for the same pos
                if (!entry.reclaimedFromPlayer) {
                    ServerPlayer player = level.getServer().getPlayerList().getPlayer(entry.holderPlayerId());
                    int reclaimed = 0;
                    if (player != null) {
                        reclaimed = removeMatchingFromContainer(player.getInventory(), entry.template(), entry.count());
                    }
                    entry.reclaimedCount = reclaimed;
                    entry.reclaimedFromPlayer = true;
                }
                // Couldn't reclaim all from player (e.g., player offline or item spent): strip remainder from container
                settle(level, entry, pos, container, entry.count() - entry.reclaimedCount);
            } else {
                // SOFT causality: leave the player's item intact, remove it from the rewound container slot
                settle(level, entry, pos, container, entry.count());
            }
        }

        // If the container was broken (now or at a later rewound tick) and its spilled drops were collected
        // and spent/stashed (never reclaimed), strip those unreclaimed stacks from every restored snapshot
        // of that container so breaking + stashing + rewinding cannot dupe.
        if (effectivelyBroken && !pickups.isEmpty()) {
            stripPickedUpFromContainer(container, pos, restoredTick, false);
        }
    }

    /**
     * Strips what is still owed for {@code entry} from a container just restored. Containers nearby share the
     * debt, as the item may have been in one of them before a hopper brought it to where it was taken; but
     * whatever one of them has paid, the others keep.
     */
    private static void settle(ServerLevel level, LedgerEntry entry, BlockPos pos, Container container, int owed) {
        // Its contents were just replaced, so an earlier payment is undone
        entry.paid.put(pos.immutable(), 0);
        for (int payment : entry.paid.values()) owed -= payment;
        if (owed <= 0) return;
        int stripped = removeMatchingFromContainer(container, entry.template(), owed);
        entry.paid.put(pos.immutable(), stripped);
        owed -= stripped;
        // Restored further back this one no longer has the item: the ones let off before may have it now
        for (Map.Entry<BlockPos, Integer> other : entry.paid.entrySet()) {
            if (owed <= 0) return;
            if (other.getKey().equals(pos) || !level.isLoaded(other.getKey())
                    || !(level.getBlockEntity(other.getKey()) instanceof Container restored)) continue;
            stripped = removeMatchingFromContainer(restored, entry.template(), owed);
            other.setValue(other.getValue() + stripped);
            owed -= stripped;
        }
    }

    /** Strips any items from a respawned entity (ArmorStand, ItemFrame, ChestMinecart, Donkey, Mob...) that were already collected. */
    public void reconcileRestoredEntity(ServerLevel level, Entity spawned, long restoredTick) {
        BlockPos pos = spawned.blockPosition();
        if (spawned instanceof Container container) {
            reconcileRestoredContainer(level, pos, container, restoredTick, true);
        }
        if (pickups.isEmpty()) return;
        if (spawned instanceof InventoryCarrier carrier) {
            stripPickedUpFromContainer(carrier.getInventory(), pos, restoredTick, true);
        }
        if (spawned instanceof LivingEntity living) {
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                ItemStack equipped = living.getItemBySlot(slot);
                if (!equipped.isEmpty() && stripPickedUpFromStack(equipped, pos, restoredTick) && equipped.isEmpty()) {
                    living.setItemSlot(slot, ItemStack.EMPTY);
                }
            }
        }
        if (spawned instanceof ItemFrame frame) {
            ItemStack held = frame.getItem();
            if (!held.isEmpty()) {
                ItemStack copy = held.copy();
                if (stripPickedUpFromStack(copy, pos, restoredTick)) {
                    frame.setItem(copy.isEmpty() ? ItemStack.EMPTY : copy, false);
                }
            }
        }
        if (spawned instanceof AbstractHorse horse) {
            int size = horse.getInventorySize();
            for (int i = 0; i < size; i++) {
                SlotAccess access = horse.getSlot(AbstractHorse.INVENTORY_SLOT_OFFSET + i);
                ItemStack stack = access.get();
                if (!stack.isEmpty()) {
                    ItemStack copy = stack.copy();
                    if (stripPickedUpFromStack(copy, pos, restoredTick)) {
                        access.set(copy.isEmpty() ? ItemStack.EMPTY : copy);
                    }
                }
            }
        }
    }

    private void stripPickedUpFromContainer(Container container, BlockPos pos, long restoredTick, boolean consumePickup) {
        Iterator<Pickup> pit = pickups.values().iterator();
        while (pit.hasNext()) {
            Pickup pickup = pit.next();
            if (pickup.recordedGameTime < restoredTick || pickup.stack.isEmpty()) continue;
            if (pickup.sourcePos.distManhattan(pos) > 8) continue;
            int stripped = removeMatchingFromContainer(container, pickup.stack, pickup.stack.getCount());
            if (consumePickup && stripped > 0) {
                pickup.stack.shrink(stripped);
                if (pickup.stack.isEmpty()) {
                    pit.remove();
                }
            }
        }
    }

    private boolean stripPickedUpFromStack(ItemStack target, BlockPos pos, long restoredTick) {
        boolean changed = false;
        Iterator<Pickup> pit = pickups.values().iterator();
        while (pit.hasNext() && !target.isEmpty()) {
            Pickup pickup = pit.next();
            if (pickup.recordedGameTime < restoredTick || pickup.stack.isEmpty()) continue;
            if (pickup.sourcePos.distManhattan(pos) > 8) continue;
            if (ItemStack.isSameItemSameComponents(target, pickup.stack)) {
                int take = Math.min(target.getCount(), pickup.stack.getCount());
                target.shrink(take);
                pickup.stack.shrink(take);
                changed = true;
                if (pickup.stack.isEmpty()) {
                    pit.remove();
                }
            }
        }
        return changed;
    }

    /**
     * An item that was taken off the ground only goes back there if it can be taken back from
     * whoever got it, so that it never exists twice.
     */
    public boolean allowItemEntityRespawn(ServerLevel level, UUID entityId, ItemStack wanted) {
        Pickup pickup = pickups.get(entityId);
        if (pickup == null) return true;

        Container source = null;
        if (pickup.holderPlayerId != null) {
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(pickup.holderPlayerId);
            if (player != null) source = player.getInventory();
        } else if (level.isLoaded(pickup.sourcePos)) {
            source = HopperBlockEntity.getContainerAt(level, pickup.sourcePos);
        }
        if (source == null || wanted.isEmpty()) return false;

        int available = 0;
        for (int i = 0; i < source.getContainerSize(); i++) {
            ItemStack stack = source.getItem(i);
            if (ItemStack.isSameItemSameComponents(stack, wanted)) available += stack.getCount();
        }
        if (available < wanted.getCount()) return false;

        removeMatchingFromContainer(source, wanted, wanted.getCount());
        pickups.remove(entityId);
        return true;
    }

    private static int removeMatchingFromContainer(Container container, ItemStack template, int maxToRemove) {
        int removed = 0;
        for (int i = 0; i < container.getContainerSize() && removed < maxToRemove; i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && ItemStack.isSameItemSameComponents(stack, template)) {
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
        pickups.values().removeIf(p -> p.recordedGameTime < minGameTime);
        brokenContainers.values().removeIf(t -> t < minGameTime);
    }

    public void clear() {
        entries.clear();
        pickups.clear();
        brokenContainers.clear();
        consumed.clear();
    }
}
