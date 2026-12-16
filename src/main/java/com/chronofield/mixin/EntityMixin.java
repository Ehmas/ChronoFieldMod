package com.chronofield.mixin;

import com.chronofield.feature.HeldProjectiles;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileDeflection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A player blocking with a Chrono Guard shield catches the projectile instead of being hit by it. */
@Mixin(Entity.class)
public abstract class EntityMixin {
    @Inject(method = "deflection", at = @At("HEAD"), cancellable = true)
    private void chronofield$chronoGuard(Projectile projectile, CallbackInfoReturnable<ProjectileDeflection> cir) {
        if ((Object) this instanceof ServerPlayer player && HeldProjectiles.canCatch(player, projectile)) {
            cir.setReturnValue(HeldProjectiles.CATCH);
        }
    }
}
