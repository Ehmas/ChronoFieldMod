package com.chronofield.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LivingEntity.class)
public interface LivingEntityAccessor {
    @Accessor("dead")
    boolean chronofield$isDead();

    @Accessor("dead")
    void chronofield$setDead(boolean dead);

    @Accessor("lerpHeadSteps")
    int chronofield$getLerpHeadSteps();

    @Accessor("lerpHeadSteps")
    void chronofield$setLerpHeadSteps(int steps);

    @Accessor("lerpYHeadRot")
    double chronofield$getLerpYHeadRot();

    @Accessor("lastHurt")
    float chronofield$getLastHurt();

    @Accessor("lastHurt")
    void chronofield$setLastHurt(float lastHurt);

    @Invoker("lerpHeadRotationStep")
    void chronofield$lerpHeadRotationStep(int steps, double targetYHeadRot);

    @Accessor("swingState")
    LivingEntity.SwingState chronofield$getSwingState();

    @Accessor("useItemRemaining")
    void chronofield$setUseItemRemaining(int remaining);
}
