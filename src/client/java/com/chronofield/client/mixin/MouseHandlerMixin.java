package com.chronofield.client.mixin;

import com.chronofield.client.ClientFieldCache;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.util.SmoothDouble;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Locks mouse camera rotation for a non-exempt player frozen in Stasis/Rewind without blocking GUI screens
 * (Chat, Inventory, Pause menu). Zeroing accumulated deltas and SmoothDouble prevents camera snap-back on release.
 */
@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private SmoothDouble smoothTurnX;
    @Shadow @Final private SmoothDouble smoothTurnY;
    @Shadow private double accumulatedDX;
    @Shadow private double accumulatedDY;

    @Inject(method = "turnPlayer", at = @At("HEAD"), cancellable = true)
    private void chronofield$lockLookInStasis(double movementTime, CallbackInfo ci) {
        if (this.minecraft.player != null && ClientFieldCache.isLocalPlayerLookLocked(this.minecraft.player)) {
            this.accumulatedDX = 0.0;
            this.accumulatedDY = 0.0;
            this.smoothTurnX.reset();
            this.smoothTurnY.reset();
            ci.cancel();
        }
    }
}
