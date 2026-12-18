package com.chronofield.mixin;

import com.chronofield.core.ChronoFieldManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents real item drops when blocks are broken inside an active Loop playback (Ephemeral Anti-Dupe).
 */
@Mixin(Block.class)
public abstract class BlockDropMixin {
    @Inject(
            method = "popResource(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/item/ItemStack;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void chronofield$onPopResource(Level level, BlockPos pos, ItemStack stack, CallbackInfo ci) {
        if (level instanceof ServerLevel serverLevel) {
            ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(serverLevel);
            if (mgr != null && mgr.isLoopVirtualAt(pos)) {
                ci.cancel();
            }
        }
    }

    @Inject(
            method = "popResourceFromFace",
            at = @At("HEAD"),
            cancellable = true
    )
    private static void chronofield$onPopResourceFromFace(Level level, BlockPos pos, Direction direction, ItemStack stack, CallbackInfo ci) {
        if (level instanceof ServerLevel serverLevel) {
            ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(serverLevel);
            if (mgr != null && mgr.isLoopVirtualAt(pos)) {
                ci.cancel();
            }
        }
    }
}
