package com.chronofield.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Projectile.class)
public interface ProjectileAccessor {
    /** A projectile skips whoever deflected it last; one thrown back must be catchable again. */
    @Accessor("lastDeflectedBy")
    void chronofield$setLastDeflectedBy(Entity entity);

    @Invoker("onHit")
    void chronofield$invokeOnHit(HitResult hit);

    @Invoker("onHitEntity")
    void chronofield$invokeOnHitEntity(EntityHitResult hit);

    @Invoker("onHitBlock")
    void chronofield$invokeOnHitBlock(BlockHitResult hit);

    @Invoker("canHitEntity")
    boolean chronofield$invokeCanHitEntity(Entity entity);
}
