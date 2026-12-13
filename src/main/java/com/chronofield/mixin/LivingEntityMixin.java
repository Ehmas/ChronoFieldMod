package com.chronofield.mixin;

import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.TemporalTickScheduler;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LivingEntity.class)
public abstract class LivingEntityMixin {
    /** Marks everything a player drops (thrown, or spilled on death). */
    @Inject(method = "createItemStackToDrop", at = @At("RETURN"))
    private void chronofield$tagPlayerDrop(ItemStack stack, boolean randomly, boolean thrownFromHand, CallbackInfoReturnable<ItemEntity> cir) {
        if ((Object) this instanceof Player && cir.getReturnValue() != null) {
            cir.getReturnValue().addTag(ChronoFieldTags.PLAYER_DROP);
        }
    }

    /** Arrows collected by anyone and items collected by mobs are theirs to keep. */
    @Inject(method = "take", at = @At("HEAD"))
    private void chronofield$onTake(Entity taken, int count, CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (self.level() instanceof ServerLevel level
                && (taken instanceof AbstractArrow || (taken instanceof ItemEntity && !(self instanceof Player)))) {
            TemporalTickScheduler.onEntityConsumed(level, taken);
        }
    }
}
