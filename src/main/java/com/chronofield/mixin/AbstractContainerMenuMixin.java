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

/**
 * Tracks actual container item extractions inside ChronoFields for the CausalityLedger Anti-Dupe system,
 * and prevents extracting real items from containers during ephemeral Loop playback.
 */
@Mixin(AbstractContainerMenu.class)
public abstract class AbstractContainerMenuMixin {
    @Unique
    private record PendingExtraction(Slot slot, BlockPos containerPos, ItemStack beforeStack) {}

    @Unique
    private static final ThreadLocal<PendingExtraction> CHRONOFIELD$PENDING_EXTRACTION = new ThreadLocal<>();

    @Shadow
    @Final
    public NonNullList<Slot> slots;

    @Inject(method = "clicked", at = @At("HEAD"), cancellable = true)
    private void chronofield$onContainerClickHead(int slotIndex, int button, ContainerInput input, Player player, CallbackInfo ci) {
        CHRONOFIELD$PENDING_EXTRACTION.remove();
        if (!(player instanceof ServerPlayer serverPlayer)) return;
        if (slotIndex < 0 || slotIndex >= this.slots.size()) return;

        Slot slot = this.slots.get(slotIndex);
        // Only storage that exists in the world matters: crafting grids, results, anvil inputs etc. do not
        if (!(slot.container instanceof BlockEntity || slot.container instanceof CompoundContainer || slot.container instanceof Entity)) {
            return;
        }

        ServerLevel serverLevel = serverPlayer.level();
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(serverLevel);
        if (manager == null || !manager.hasAnyFields()) return;

        if (TemporalTickScheduler.isContainerInEphemeralLoop(serverLevel, slot.container)) {
            // Ephemeral Loop anti-dupe: block real item extraction/insertion with virtual chests during Loop playback
            serverPlayer.containerMenu.sendAllDataToRemote();
            ci.cancel();
            return;
        }

        ItemStack stack = slot.getItem();
        if (stack.isEmpty()) return;

        BlockPos containerPos = TemporalTickScheduler.resolveContainerSlotPos(slot.container, slot.getContainerSlot());
        if (containerPos == null) {
            containerPos = serverPlayer.blockPosition();
        }
        CHRONOFIELD$PENDING_EXTRACTION.set(new PendingExtraction(slot, containerPos.immutable(), stack.copy()));
    }

    @Inject(method = "clicked", at = @At("RETURN"))
    private void chronofield$onContainerClickReturn(int slotIndex, int button, ContainerInput input, Player player, CallbackInfo ci) {
        PendingExtraction pending = CHRONOFIELD$PENDING_EXTRACTION.get();
        CHRONOFIELD$PENDING_EXTRACTION.remove();
        if (pending == null || !(player instanceof ServerPlayer serverPlayer)) return;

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
