package com.chronofield.client.mixin;

import com.chronofield.client.ClientFieldCache;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Blocks jumping and gravity for a non-exempt LocalPlayer in Stasis/Rewind, and scales gravity by
 * effectiveScale in Slow-Motion so jumps and falls match the slowed horizontal movement rate.
 */
@Mixin(LivingEntity.class)
public abstract class ClientLivingEntityMixin {
    @Inject(method = "jumpFromGround", at = @At("HEAD"), cancellable = true)
    private void chronofield$blockJumpInStasis(CallbackInfo ci) {
        if ((Object) this instanceof LocalPlayer player && ClientFieldCache.localPlayerTimeScale(player) <= 0.0) {
            ci.cancel();
        }
    }

    @ModifyReturnValue(method = "getEffectiveGravity", at = @At("RETURN"))
    private double chronofield$scalePlayerGravity(double gravity) {
        if (!((Object) this instanceof LocalPlayer player)) return gravity;
        double scale = ClientFieldCache.localPlayerTimeScale(player);
        if (scale <= 0.0) return 0.0;
        if (Math.abs(scale - 1.0) > 0.001) return gravity * scale;
        return gravity;
    }
}
