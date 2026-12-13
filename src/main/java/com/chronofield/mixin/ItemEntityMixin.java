package com.chronofield.mixin;

import com.chronofield.core.ChronoFieldManager;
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

    @Inject(method = "playerTouch", at = @At("HEAD"), cancellable = true)
    private void chronofield$onPlayerTouchHead(Player player, CallbackInfo ci) {
        ItemEntity self = (ItemEntity) (Object) this;
        if (!(self.level() instanceof ServerLevel serverLevel)) return;

        if (ChronoFieldManager.get(serverLevel).isInEphemeralLoopAt(self.getX(), self.getY(), self.getZ())) {
            // Ephemeral Loop anti-dupe: discard virtual dropped item instead of giving real items
            self.discard();
            ci.cancel();
            return;
        }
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
            TemporalTickScheduler.onItemEntityPickedUp(serverLevel, self, player, actual);
        }
        chronofield$prePickupStack = ItemStack.EMPTY;
    }

    @Inject(method = "playerTouch", at = @At("RETURN"))
    private void chronofield$onPlayerTouchReturn(Player player, CallbackInfo ci) {
        chronofield$prePickupStack = ItemStack.EMPTY;
    }
}
