package com.chronofield.client.mixin;

import com.chronofield.client.ClientFieldCache;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Blocks any client-side LocalPlayer#turn call while frozen in Stasis/Rewind. */
@Mixin(Entity.class)
public abstract class ClientEntityMixin {
    @Inject(method = "turn", at = @At("HEAD"), cancellable = true)
    private void chronofield$blockTurnInStasis(double yRot, double xRot, CallbackInfo ci) {
        if ((Object) this instanceof LocalPlayer player && ClientFieldCache.isLocalPlayerLookLocked(player)) {
            ci.cancel();
        }
    }
}
