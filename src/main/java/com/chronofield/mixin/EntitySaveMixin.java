package com.chronofield.mixin;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.HeldMotion;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stasis and Rewind hold entities weightless and motionless. That is the field's doing, so the save
 * gets their real motion: otherwise they would stay floating for ever after a reload or chunk unload.
 */
@Mixin(Entity.class)
public abstract class EntitySaveMixin {
    @Inject(method = "saveWithoutId", at = @At("RETURN"))
    private void chronofield$saveRealMotion(ValueOutput output, CallbackInfo ci) {
        Entity self = (Entity) (Object) this;
        if (!(self.level() instanceof ServerLevel level)) return;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null) return;
        HeldMotion held = manager.heldMotion(self.getUUID());
        if (held == null) return;
        if (held.noGravity()) {
            output.putBoolean("NoGravity", true);
        } else {
            output.discard("NoGravity");
        }
        output.store("Motion", Vec3.CODEC, held.velocity());
    }
}
