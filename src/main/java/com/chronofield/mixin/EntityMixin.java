package com.chronofield.mixin;

import com.chronofield.core.FrozenFluids;
import com.chronofield.feature.HeldProjectiles;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileDeflection;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A player blocking with a Chrono Guard shield catches the projectile instead of being hit by it; and
 * something standing on frozen water or lava is not in it.
 */
@Mixin(Entity.class)
public abstract class EntityMixin {
    @Inject(method = "deflection", at = @At("HEAD"), cancellable = true)
    private void chronofield$chronoGuard(Projectile projectile, CallbackInfoReturnable<ProjectileDeflection> cir) {
        if ((Object) this instanceof ServerPlayer player && HeldProjectiles.canCatch(player, projectile)) {
            cir.setReturnValue(HeldProjectiles.CATCH);
        }
    }

    /** Lava would set fire to whatever stands on its frozen surface, since touching counts as being in it. */
    @ModifyReturnValue(method = "collidedWithFluid", at = @At("RETURN"))
    private boolean chronofield$onFrozenSurface(boolean collided, FluidState fluid, BlockPos pos, Vec3 from, Vec3 to) {
        return collided && !FrozenFluids.staysOnSurface((Entity) (Object) this, fluid, pos, from, to);
    }
}
