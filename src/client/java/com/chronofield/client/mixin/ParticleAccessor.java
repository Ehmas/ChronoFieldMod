package com.chronofield.client.mixin;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Particle.class)
public interface ParticleAccessor {
    @Accessor("x")
    double chronofield$getX();

    @Accessor("y")
    double chronofield$getY();

    @Accessor("z")
    double chronofield$getZ();

    @Accessor("xo")
    void chronofield$setXo(double xo);

    @Accessor("yo")
    void chronofield$setYo(double yo);

    @Accessor("zo")
    void chronofield$setZo(double zo);
}
