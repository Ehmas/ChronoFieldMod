package com.chronofield.mixin;

import net.minecraft.world.entity.animal.golem.IronGolem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(IronGolem.class)
public interface IronGolemAccessor {
    @Accessor("attackAnimationTick")
    void chronofield$setAttackAnimationTick(int ticks);
}
