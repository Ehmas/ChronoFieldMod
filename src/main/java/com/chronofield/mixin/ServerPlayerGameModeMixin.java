package com.chronofield.mixin;

import com.chronofield.watch.BlockActionCapture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Lets the Pocket Watch see what a block break changes and drops.
 */
@Mixin(ServerPlayerGameMode.class)
public abstract class ServerPlayerGameModeMixin {
    @Shadow
    @Final
    protected ServerPlayer player;

    @Inject(method = "destroyBlock", at = @At("HEAD"))
    private void chronofield$beforeDestroy(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        BlockActionCapture.begin(this.player, ItemStack.EMPTY);
    }

    @Inject(method = "destroyBlock", at = @At("RETURN"))
    private void chronofield$afterDestroy(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        BlockActionCapture.end();
    }
}
