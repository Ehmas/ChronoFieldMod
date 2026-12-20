package com.chronofield.mixin;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.RewindMarks;
import com.chronofield.item.ChronoArrowItem;
import com.chronofield.loop.WorkerExecutor;
import com.chronofield.registry.ModAdvancements;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Chrono Arrow effects, and a rule for arrows Ghost Workers shoot: like their melee hits, they never
 * hurt players, pets or named creatures.
 */
@Mixin(AbstractArrow.class)
public abstract class AbstractArrowMixin {
    @Unique
    private boolean chronofield$bubbleOpened;

    @Unique
    private boolean chronofield$isChronoArrow() {
        return ((AbstractArrow) (Object) this).getPickupItemStackOrigin().is(ModRegistry.CHRONO_ARROW_ITEM);
    }

    /** How the creature a Rewind Arrow is about to hit stands, before the hit changes it. */
    @Unique
    private RewindMarks.Snapshot chronofield$beforeHit;

    @Inject(method = "onHitEntity", at = @At("HEAD"))
    private void chronofield$rememberTarget(EntityHitResult hit, CallbackInfo ci) {
        AbstractArrow self = (AbstractArrow) (Object) this;
        chronofield$beforeHit = !self.level().isClientSide() && hit.getEntity() instanceof LivingEntity living
                && self.getPickupItemStackOrigin().is(ModRegistry.REWIND_ARROW_ITEM)
                ? RewindMarks.Snapshot.of(living)
                : null;
    }

    @Inject(method = "onHitEntity", at = @At("RETURN"))
    private void chronofield$clearRememberedTarget(EntityHitResult hit, CallbackInfo ci) {
        chronofield$beforeHit = null;
    }

    /** Only after a hit that did harm: an arrow an enderman dodged or a shield stopped does nothing. */
    @Inject(method = "doPostHurtEffects", at = @At("HEAD"))
    private void chronofield$freezeTarget(LivingEntity living, CallbackInfo ci) {
        AbstractArrow self = (AbstractArrow) (Object) this;
        if (!(self.level() instanceof ServerLevel level)) return;
        if (chronofield$beforeHit != null && !(living instanceof Player) && living.isAlive()
                && !living.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                && !ModEnchantments.hasTemporalProtection(living)) {
            RewindMarks.mark(level, living, chronofield$beforeHit);
            chronofield$beforeHit = null;
            if (self.getOwner() instanceof ServerPlayer shooter) ModAdvancements.award(shooter, ModAdvancements.REWIND_ARROW);
            return;
        }
        if (!chronofield$isChronoArrow()) return;
        if (living instanceof Player || !living.isAlive() || living.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                || ModEnchantments.hasTemporalProtection(living)) {
            return;
        }
        ChronoFieldManager.get(level).applyLocalEntityStasis(living.getUUID(), ChronoFieldConfig.get().chronoArrowStasisTicks);
        level.sendParticles(ParticleTypes.SNOWFLAKE, living.getX(), living.getY() + living.getBbHeight() * 0.5,
                living.getZ(), 16, 0.3, 0.5, 0.3, 0.02);
        level.playSound(null, living.getX(), living.getY(), living.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 1.0f, 0.5f);
    }

    @Inject(method = "onHitBlock", at = @At("RETURN"))
    private void chronofield$openBubble(BlockHitResult hit, CallbackInfo ci) {
        AbstractArrow self = (AbstractArrow) (Object) this;
        if (chronofield$bubbleOpened || !(self.level() instanceof ServerLevel level) || !chronofield$isChronoArrow()) return;
        chronofield$bubbleOpened = true;
        Vec3 at = hit.getLocation();
        Entity owner = self.getOwner();
        ChronoFieldManager.get(level).createTemporarySphereField(at, ChronoArrowItem.BUBBLE_RADIUS, TimeMode.STASIS, 0.0,
                ChronoArrowItem.BUBBLE_TICKS, owner instanceof Player player ? player.getUUID() : null);
        level.sendParticles(ParticleTypes.SNOWFLAKE, at.x, at.y, at.z, 20, 1.0, 1.0, 1.0, 0.02);
        level.playSound(null, at.x, at.y, at.z, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 1.0f, 0.55f);
    }

    @Inject(method = "canHitEntity", at = @At("HEAD"), cancellable = true)
    private void chronofield$echoArrowsSpareFriends(Entity target, CallbackInfoReturnable<Boolean> cir) {
        AbstractArrow self = (AbstractArrow) (Object) this;
        if (self.entityTags().contains(WorkerExecutor.ECHO_ARROW_TAG)
                && (!(target instanceof LivingEntity living) || !WorkerExecutor.isFairGame(living))) {
            cir.setReturnValue(false);
        }
    }
}
