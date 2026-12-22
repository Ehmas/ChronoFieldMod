package com.chronofield.mixin;

import net.minecraft.world.entity.WalkAnimationState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(WalkAnimationState.class)
public interface WalkAnimationStateAccessor {
    @Accessor("speedOld")
    void chronofield$setSpeedOld(float speedOld);

    @Accessor("speed")
    float chronofield$getSpeed();

    @Accessor("speed")
    void chronofield$setSpeed(float speed);

    @Accessor("position")
    void chronofield$setPosition(float position);
}
