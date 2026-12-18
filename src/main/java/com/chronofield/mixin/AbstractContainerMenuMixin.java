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
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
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
    private static boolean chronofield$isWorldContainer(net.minecraft.world.Container container) {
        return container instanceof BlockEntity || container instanceof CompoundContainer || container instanceof Entity;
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
            if (TemporalTickScheduler.isContainerInEphemeralLoop(serverLevel, c)) {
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
                BlockPos pos = TemporalTickScheduler.resolveContainerSlotPos(s.container, s.getContainerSlot());
                if (pos == null) pos = serverPlayer.blockPosition();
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

        BlockPos containerPos = TemporalTickScheduler.resolveContainerSlotPos(slot.container, slot.getContainerSlot());
        if (containerPos == null) {
            containerPos = serverPlayer.blockPosition();
        }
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
