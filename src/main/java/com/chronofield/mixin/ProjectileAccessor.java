package com.chronofield.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Projectile.class)
public interface ProjectileAccessor {
    /** A projectile skips whoever deflected it last; one thrown back must be catchable again. */
    @Accessor("lastDeflectedBy")
    void chronofield$setLastDeflectedBy(Entity entity);
}
