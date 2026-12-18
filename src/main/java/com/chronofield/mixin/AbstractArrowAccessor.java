package com.chronofield.mixin;

import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(AbstractArrow.class)
public interface AbstractArrowAccessor {
    @Invoker("setInGround")
    void chronofield$setInGround(boolean inGround);

    @Invoker("isInGround")
    boolean chronofield$isInGround();

    @Accessor("baseDamage")
    double chronofield$getBaseDamage();
}
