package com.chronofield.mixin;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TemporalTickScheduler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractMountInventoryMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Tracks actual container item extractions inside ChronoFields for the CausalityLedger Anti-Dupe system,
 * and prevents extracting or losing real items with containers during ephemeral Loop playback.
 */
@Mixin(AbstractContainerMenu.class)
public abstract class AbstractContainerMenuMixin {
    @Unique
    private record PendingExtraction(Slot slot, BlockPos containerPos, ItemStack beforeStack) {}

    @Unique
    private static final ThreadLocal<List<PendingExtraction>> CHRONOFIELD$PENDING_EXTRACTIONS = new ThreadLocal<>();

    @Shadow
    @Final
    public NonNullList<Slot> slots;

    @Unique
    private boolean chronofield$isWorldContainer(net.minecraft.world.Container container) {
        if (container instanceof BlockEntity || container instanceof CompoundContainer || container instanceof Entity) {
            return true;
        }
        return (Object) this instanceof AbstractMountInventoryMenu && !(container instanceof net.minecraft.world.entity.player.Inventory);
    }

    @Unique
    @Nullable
    private BlockPos chronofield$resolveSlotPos(Slot s, ServerPlayer fallbackPlayer) {
        if ((Object) this instanceof AbstractMountInventoryMenu && !(s.container instanceof net.minecraft.world.entity.player.Inventory)) {
            var mount = ((MountMenuAccessor) this).chronofield$getMount();
            if (mount != null) return mount.blockPosition();
        }
        BlockPos pos = TemporalTickScheduler.resolveContainerSlotPos(s.container, s.getContainerSlot());
        return pos != null ? pos : fallbackPlayer.blockPosition();
    }

    @Unique
    private boolean chronofield$isInEphemeralLoop(ServerLevel serverLevel, net.minecraft.world.Container c) {
        if ((Object) this instanceof AbstractMountInventoryMenu && !(c instanceof net.minecraft.world.entity.player.Inventory)) {
            var mount = ((MountMenuAccessor) this).chronofield$getMount();
            if (mount != null) {
                ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(serverLevel);
                return mgr != null && mgr.isInEphemeralLoopAt(mount.getX(), mount.getY() + mount.getBbHeight() * 0.5, mount.getZ());
            }
        }
        return TemporalTickScheduler.isContainerInEphemeralLoop(serverLevel, c);
    }

    @Inject(method = "clicked", at = @At("HEAD"), cancellable = true)
    private void chronofield$onContainerClickHead(int slotIndex, int button, ContainerInput input, Player player, CallbackInfo ci) {
        CHRONOFIELD$PENDING_EXTRACTIONS.remove();
        if (!(player instanceof ServerPlayer serverPlayer)) return;

        ServerLevel serverLevel = serverPlayer.level();
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(serverLevel);
        if (manager == null || !manager.hasAnyFields()) return;

        // Ephemeral Loop anti-dupe & item-loss guard: block ALL clicks (including Shift-click from player inventory)
        // when any world-backed container in this menu lies inside an active ephemeral Loop!
        net.minecraft.world.Container lastChecked = null;
        for (int i = 0; i < this.slots.size(); i++) {
            net.minecraft.world.Container c = this.slots.get(i).container;
            if (c == lastChecked || !chronofield$isWorldContainer(c)) continue;
            lastChecked = c;
            if (chronofield$isInEphemeralLoop(serverLevel, c)) {
                serverPlayer.containerMenu.sendAllDataToRemote();
                ci.cancel();
                return;
            }
        }

        if (!manager.hasRecordingFields()) return;

        if (input == ContainerInput.PICKUP_ALL) {
            // Double-click gathering can pull matching items out of any world-backed container slot in this menu
            List<PendingExtraction> list = null;
            for (int i = 0; i < this.slots.size(); i++) {
                Slot s = this.slots.get(i);
                if (!chronofield$isWorldContainer(s.container)) continue;
                ItemStack st = s.getItem();
                if (st.isEmpty()) continue;
                BlockPos pos = chronofield$resolveSlotPos(s, serverPlayer);
                if (list == null) list = new ArrayList<>(4);
                list.add(new PendingExtraction(s, pos.immutable(), st.copy()));
            }
            if (list != null) {
                CHRONOFIELD$PENDING_EXTRACTIONS.set(list);
            }
            return;
        }

        if (slotIndex < 0 || slotIndex >= this.slots.size()) return;
        Slot slot = this.slots.get(slotIndex);
        if (!chronofield$isWorldContainer(slot.container)) return;

        ItemStack stack = slot.getItem();
        if (stack.isEmpty()) return;

        BlockPos containerPos = chronofield$resolveSlotPos(slot, serverPlayer);
        CHRONOFIELD$PENDING_EXTRACTIONS.set(List.of(new PendingExtraction(slot, containerPos.immutable(), stack.copy())));
    }

    @Inject(method = "clicked", at = @At("RETURN"))
    private void chronofield$onContainerClickReturn(int slotIndex, int button, ContainerInput input, Player player, CallbackInfo ci) {
        List<PendingExtraction> pendingList = CHRONOFIELD$PENDING_EXTRACTIONS.get();
        CHRONOFIELD$PENDING_EXTRACTIONS.remove();
        if (pendingList == null || !(player instanceof ServerPlayer serverPlayer)) return;

        for (int i = 0; i < pendingList.size(); i++) {
            PendingExtraction pending = pendingList.get(i);
            ItemStack after = pending.slot().getItem();
            ItemStack before = pending.beforeStack();
            int extractedCount;
            if (after.isEmpty()) {
                extractedCount = before.getCount();
            } else if (ItemStack.isSameItemSameComponents(before, after)) {
                extractedCount = before.getCount() - after.getCount();
            } else {
                // Swapped with a different item: the entire previous stack was taken out of the slot
                extractedCount = before.getCount();
            }

            if (extractedCount > 0) {
                TemporalTickScheduler.onContainerItemExtracted(
                        serverPlayer.level(),
                        serverPlayer,
                        pending.containerPos(),
                        before.copyWithCount(extractedCount)
                );
            }
        }
    }
}
