package com.chronofield.mixin;

import com.chronofield.causality.ItemMerge;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.TemporalTickScheduler;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemEntity.class)
public abstract class ItemEntityMixin {
    @Unique
    private ItemStack chronofield$prePickupStack = ItemStack.EMPTY;

    // Stack sizes before the merge in progress (server thread only; merging never nests)
    @Unique
    private static int chronofield$intoBefore;
    @Unique
    private static int chronofield$fromBefore;

    /** A player's dropped items must not mix with others: only the others are rewound. */
    @Inject(method = "tryToMerge", at = @At("HEAD"), cancellable = true)
    private void chronofield$keepPlayerDropsApart(ItemEntity other, CallbackInfo ci) {
        ItemEntity self = (ItemEntity) (Object) this;
        if (self.entityTags().contains(ChronoFieldTags.PLAYER_DROP)
                != other.entityTags().contains(ChronoFieldTags.PLAYER_DROP)) {
            ci.cancel();
        }
    }

    @Inject(
            method = "merge(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/item/ItemStack;)V",
            at = @At("HEAD")
    )
    private static void chronofield$beforeMerge(ItemEntity into, ItemStack intoStack, ItemEntity from, ItemStack fromStack, CallbackInfo ci) {
        chronofield$intoBefore = intoStack.getCount();
        chronofield$fromBefore = fromStack.getCount();
    }

    @Inject(
            method = "merge(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/item/ItemStack;)V",
            at = @At("RETURN")
    )
    private static void chronofield$afterMerge(ItemEntity into, ItemStack intoStack, ItemEntity from, ItemStack fromStack, CallbackInfo ci) {
        if (!(into.level() instanceof ServerLevel level)) return;
        int intoAfter = into.getItem().getCount();
        int fromAfter = from.isRemoved() || from.getItem().isEmpty() ? 0 : from.getItem().getCount();
        if (intoAfter == chronofield$intoBefore) return;
        TemporalTickScheduler.onItemEntitiesMerged(level, into, from, new ItemMerge(
                into.getUUID(), from.getUUID(), chronofield$intoBefore, chronofield$fromBefore, intoAfter, fromAfter));
    }

    @Inject(method = "playerTouch", at = @At("HEAD"))
    private void chronofield$onPlayerTouchHead(Player player, CallbackInfo ci) {
        ItemEntity self = (ItemEntity) (Object) this;
        if (!(self.level() instanceof ServerLevel serverLevel)) return;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(serverLevel);
        if (manager == null || !manager.hasRecordingFields()) return;

        chronofield$prePickupStack = self.getItem().copy();
    }

    @Inject(
            method = "playerTouch",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/player/Player;take(Lnet/minecraft/world/entity/Entity;I)V"
            )
    )
    private void chronofield$onActualPickup(Player player, CallbackInfo ci) {
        ItemEntity self = (ItemEntity) (Object) this;
        if (!(self.level() instanceof ServerLevel serverLevel)) return;
        if (chronofield$prePickupStack.isEmpty()) return;

        int remaining = self.getItem().isEmpty() ? 0 : self.getItem().getCount();
        int pickedUp = chronofield$prePickupStack.getCount() - remaining;
        if (pickedUp > 0) {
            ItemStack actual = chronofield$prePickupStack.copyWithCount(pickedUp);
            TemporalTickScheduler.onItemEntityPickedUp(serverLevel, self, player.getUUID(), self.blockPosition(), actual);
        }
        chronofield$prePickupStack = ItemStack.EMPTY;
    }

    @Inject(method = "playerTouch", at = @At("RETURN"))
    private void chronofield$onPlayerTouchReturn(Player player, CallbackInfo ci) {
        chronofield$prePickupStack = ItemStack.EMPTY;
    }
}
