package com.chronofield.client.mixin;

import com.chronofield.client.ClientFieldCache;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleGroup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Freezes particles in mid-air inside Stasis and dilates particle speed inside Dilation fields.
 * Preserves pre-burst (xo, yo, zo) during acceleration (> 1.0x) so accelerated particles glide
 * smoothly at 60/144+ FPS without skipping intermediate frames.
 */
@Mixin(ParticleGroup.class)
public abstract class ParticleGroupMixin {
    @Unique
    private record StartPos(double x, double y, double z) {}

    @Unique
    private static final ThreadLocal<Boolean> CHRONOFIELD$IN_EXTRA_PARTICLE_TICK = ThreadLocal.withInitial(() -> false);
    @Unique
    private static final ThreadLocal<Integer> CHRONOFIELD$PENDING_EXTRA_PARTICLE_TICKS = ThreadLocal.withInitial(() -> 0);
    @Unique
    private static final ThreadLocal<StartPos> CHRONOFIELD$PARTICLE_START_POS = new ThreadLocal<>();

    @Inject(method = "tickParticle", at = @At("HEAD"), cancellable = true)
    private void chronofield$onTickParticleHead(Particle particle, CallbackInfo ci) {
        if (CHRONOFIELD$IN_EXTRA_PARTICLE_TICK.get() || !ClientFieldCache.hasAnyFields()) {
            CHRONOFIELD$PENDING_EXTRA_PARTICLE_TICKS.set(0);
            return;
        }
        CHRONOFIELD$PARTICLE_START_POS.remove();
        ParticleAccessor acc = (ParticleAccessor) particle;
        double x = acc.chronofield$getX();
        double y = acc.chronofield$getY();
        double z = acc.chronofield$getZ();
        int ticks = ClientFieldCache.evaluateClientParticleTicks(x, y, z);
        if (ticks <= 0) {
            acc.chronofield$setXo(x);
            acc.chronofield$setYo(y);
            acc.chronofield$setZo(z);
            CHRONOFIELD$PENDING_EXTRA_PARTICLE_TICKS.set(0);
            ci.cancel();
            return;
        }
        if (ticks > 1) {
            CHRONOFIELD$PARTICLE_START_POS.set(new StartPos(x, y, z));
        }
        CHRONOFIELD$PENDING_EXTRA_PARTICLE_TICKS.set(ticks - 1);
    }

    @Inject(method = "tickParticle", at = @At("RETURN"))
    private void chronofield$onTickParticleReturn(Particle particle, CallbackInfo ci) {
        int extra = CHRONOFIELD$PENDING_EXTRA_PARTICLE_TICKS.get();
        if (extra <= 0 || CHRONOFIELD$IN_EXTRA_PARTICLE_TICK.get()) return;

        StartPos start = CHRONOFIELD$PARTICLE_START_POS.get();
        CHRONOFIELD$PARTICLE_START_POS.remove();
        CHRONOFIELD$PENDING_EXTRA_PARTICLE_TICKS.set(0);
        CHRONOFIELD$IN_EXTRA_PARTICLE_TICK.set(true);
        try {
            for (int i = 0; i < extra; i++) {
                if (!particle.isAlive()) break;
                particle.tick();
            }
        } finally {
            CHRONOFIELD$IN_EXTRA_PARTICLE_TICK.set(false);
        }

        if (start != null && particle.isAlive()) {
            ParticleAccessor acc = (ParticleAccessor) particle;
            acc.chronofield$setXo(start.x());
            acc.chronofield$setYo(start.y());
            acc.chronofield$setZo(start.z());
        }
    }
}
