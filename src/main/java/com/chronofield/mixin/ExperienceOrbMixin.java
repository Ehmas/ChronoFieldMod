package com.chronofield.mixin;

import com.chronofield.watch.BlockActionCapture;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tracks exact integer XP awarded during a captured player block action so XP orb merging
 * cannot bypass Pocket Watch anti-dupe accounting.
 */
@Mixin(ExperienceOrb.class)
public abstract class ExperienceOrbMixin {
    @Inject(method = "award", at = @At("HEAD"))
    private static void chronofield$onAwardXp(ServerLevel level, Vec3 pos, int amount, CallbackInfo ci) {
        if (amount > 0) {
            BlockActionCapture.onExperienceAwarded(level, amount);
        }
    }
}
