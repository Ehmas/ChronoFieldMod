package com.chronofield.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LivingEntity.SwingState.class)
public interface SwingStateAccessor {
    @Accessor("currentSwing")
    void chronofield$setCurrentSwing(@Nullable LivingEntity.SwingDescription desc);

    @Accessor("ticks")
    void chronofield$setTicks(int ticks);

    @Accessor("oldAnimation")
    void chronofield$setOldAnimation(float oldAnim);

    @Accessor("animation")
    float chronofield$getAnimation();

    @Accessor("animation")
    void chronofield$setAnimation(float anim);
}
