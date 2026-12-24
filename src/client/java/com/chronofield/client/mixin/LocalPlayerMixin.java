package com.chronofield.client.mixin;

import com.chronofield.client.ClientFieldCache;
import com.chronofield.network.EchoStepPayload;
import com.chronofield.registry.ModEnchantments;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Applies exact temporal movement scaling to a non-exempt LocalPlayer inside Stasis, Rewind, or Slow-Motion:
 * - STASIS / REWIND (scale <= 0.0): completely halts self-driven movement (walking, sprinting, jumping, falling, flying).
 * - DILATION < 1.0x: scales actual displacement proportionally to effectiveScale and compensates vertical air drag
 *   so walking speed scales linearly with timeScale (0.05x is 10x slower than 0.5x) and jumps keep their normal height.
 */
@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {
    @Unique
    private boolean chronofield$prevJumpPressed = false;
    @Unique
    private boolean chronofield$releasedJumpInAir = false;
    @Unique
    private boolean chronofield$echoSentThisJump = false;

    @Inject(method = "move", at = @At("HEAD"), cancellable = true)
    private void chronofield$freezeInStasis(MoverType type, Vec3 movement, CallbackInfo ci) {
        if (type != MoverType.SELF) return;
        LocalPlayer self = (LocalPlayer) (Object) this;
        double scale = ClientFieldCache.localPlayerTimeScale(self);
        if (scale <= 0.0) {
            self.setDeltaMovement(Vec3.ZERO);
            self.fallDistance = 0.0;
            self.setSprinting(false);
            ci.cancel();
        }
    }

    @ModifyVariable(method = "move", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Vec3 chronofield$scalePlayerMove(Vec3 movement, MoverType type) {
        if (type != MoverType.SELF) return movement;
        LocalPlayer self = (LocalPlayer) (Object) this;
        double scale = ClientFieldCache.localPlayerTimeScale(self);
        if (scale > 0.0 && Math.abs(scale - 1.0) > 0.001) {
            return movement.scale(scale);
        }
        return movement;
    }

    @Inject(method = "aiStep", at = @At("RETURN"))
    private void chronofield$compensateAirDrag(CallbackInfo ci) {
        LocalPlayer self = (LocalPlayer) (Object) this;
        double scale = ClientFieldCache.localPlayerTimeScale(self);
        boolean jumpNow = self.input != null && self.input.keyPresses != null && self.input.keyPresses.jump();
        if (self.onGround() || self.getAbilities().flying || self.isInWater() || self.isInLava()
                || self.onClimbable() || self.isPassenger()) {
            this.chronofield$releasedJumpInAir = false;
            this.chronofield$echoSentThisJump = false;
        } else {
            if (!jumpNow) {
                this.chronofield$releasedJumpInAir = true;
            } else if (!this.chronofield$prevJumpPressed && this.chronofield$releasedJumpInAir
                    && !this.chronofield$echoSentThisJump
                    && scale > 0.0
                    && !self.isSpectator() && !self.isFallFlying()
                    && ModEnchantments.has(self.getItemBySlot(EquipmentSlot.FEET), ModEnchantments.ECHO_STEP)
                    && self.level().getBlockState(com.chronofield.feature.EchoSteps.computeTargetPos(
                            self.getX(), self.getY(), self.getZ())).isAir()
                    && ClientPlayNetworking.canSend(EchoStepPayload.TYPE)) {
                this.chronofield$echoSentThisJump = true;
                ClientPlayNetworking.send(EchoStepPayload.INSTANCE);
            }
        }
        this.chronofield$prevJumpPressed = jumpNow;
        if (scale <= 0.0 || Math.abs(scale - 1.0) <= 0.001) return;
        if (self.onGround() || self.isInWater() || self.isInLava() || self.onClimbable()
                || self.getAbilities().flying || self.isPassenger()) {
            return;
        }
        // LivingEntity.travelInAir multiplies vertical velocity by 0.98 every tick regardless of dt;
        // adjust to 0.98^scale so slow-motion jumps preserve full vanilla height instead of flattening out.
        Vec3 v = self.getDeltaMovement();
        double factor = Math.pow(0.98, scale - 1.0);
        self.setDeltaMovement(v.x, v.y * factor, v.z);
    }
}
