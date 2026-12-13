package com.chronofield.client.mixin;

import com.chronofield.client.ClientFieldCache;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Dynamic OpenAL Audio Pitch & Volume Modulation:
 * Sounds originating inside a ChronoField dynamically shift pitch with local timeScale
 * (deep slow-motion pitch in Dilation <1x, higher pitch in >1x, muffled/frozen in Stasis,
 * eerie low-pitched echo in Rewind). Skips global/non-positional sounds (MUSIC, UI, Attenuation.NONE).
 */
@Mixin(SoundEngine.class)
public abstract class SoundEngineMixin {
    @Inject(method = "calculatePitch", at = @At("RETURN"), cancellable = true)
    private void chronofield$scaleSoundPitch(SoundInstance sound, CallbackInfoReturnable<Float> cir) {
        if (!ClientFieldCache.hasAnyFields() || chronofield$isNonPositional(sound)) return;
        float mult = ClientFieldCache.computeAudioPitchMultiplier(sound.getX(), sound.getY(), sound.getZ());
        if (Math.abs(mult - 1.0f) > 0.01f) {
            float adjusted = Math.clamp(cir.getReturnValue() * mult, 0.25f, 2.0f);
            cir.setReturnValue(adjusted);
        }
    }

    @Inject(
            method = "calculateVolume(Lnet/minecraft/client/resources/sounds/SoundInstance;)F",
            at = @At("RETURN"),
            cancellable = true
    )
    private void chronofield$scaleSoundVolume(SoundInstance sound, CallbackInfoReturnable<Float> cir) {
        if (!ClientFieldCache.hasAnyFields() || chronofield$isNonPositional(sound)) return;
        float mult = ClientFieldCache.computeAudioVolumeMultiplier(sound.getX(), sound.getY(), sound.getZ());
        if (Math.abs(mult - 1.0f) > 0.01f) {
            cir.setReturnValue(Math.clamp(cir.getReturnValue() * mult, 0.0f, 1.0f));
        }
    }

    private static boolean chronofield$isNonPositional(SoundInstance sound) {
        return sound == null
                || sound.isRelative()
                || sound.getAttenuation() == SoundInstance.Attenuation.NONE
                || sound.getSource() == SoundSource.MUSIC
                || sound.getSource() == SoundSource.UI;
    }
}
