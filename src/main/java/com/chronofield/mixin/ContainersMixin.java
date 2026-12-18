package com.chronofield.mixin;

import com.chronofield.core.ChronoFieldManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Containers;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Suppresses container spills from blocks that a Loop is going to restore.
 */
@Mixin(Containers.class)
public abstract class ContainersMixin {
    @Inject(method = "dropItemStack", at = @At("HEAD"), cancellable = true)
    private static void chronofield$onDropItemStack(Level level, double x, double y, double z, ItemStack stack, CallbackInfo ci) {
        if (level instanceof ServerLevel serverLevel) {
            ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(serverLevel);
            if (mgr != null && mgr.isLoopVirtualAt(BlockPos.containing(x, y, z))) {
                ci.cancel();
            }
        }
    }
}
