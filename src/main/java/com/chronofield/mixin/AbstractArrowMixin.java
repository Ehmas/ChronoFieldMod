package com.chronofield.mixin;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.FastForwardEffects;
import com.chronofield.feature.RewindMarks;
import com.chronofield.feature.SyncLinks;
import com.chronofield.item.ChronoArrowItem;
import com.chronofield.item.FastForwardArrowItem;
import com.chronofield.loop.WorkerExecutor;
import com.chronofield.registry.ModAdvancements;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Chrono Arrow and Rewind Arrow effects, keeps Projectile Redirectors open during AbstractArrow.tick,
 * and stops Ghost Worker arrows from hurting players, pets or named creatures.
 */
@Mixin(AbstractArrow.class)
public abstract class AbstractArrowMixin {
    @Unique
    private boolean chronofield$bubbleOpened;

    @Unique
    private boolean chronofield$isChronoArrow() {
        return ((AbstractArrow) (Object) this).getPickupItemStackOrigin().is(ModRegistry.CHRONO_ARROW_ITEM);
    }

    @Unique
    private boolean chronofield$isFastForwardArrow() {
        return ((AbstractArrow) (Object) this).getPickupItemStackOrigin().is(ModRegistry.FAST_FORWARD_ARROW_ITEM);
    }

    /** How the target a Rewind Arrow is about to hit stands, before the hit changes it. */
    @Unique
    private RewindMarks.Frame chronofield$beforeHit;

    /**
     * AbstractArrow.tick calls BlockState.getCollisionShape(level, pos) without an EntityCollisionContext,
     * which would otherwise treat a Projectile Redirector as solid and mark the arrow inGround.
     */
    @WrapOperation(
            method = "tick",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/state/BlockState;getCollisionShape(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/shapes/VoxelShape;"
            )
    )
    private VoxelShape chronofield$redirectorOpenToArrows(BlockState state, BlockGetter level, BlockPos pos,
                                                          Operation<VoxelShape> original) {
        if (state.is(ModRegistry.PROJECTILE_REDIRECTOR_BLOCK)) {
            return Shapes.empty();
        }
        return original.call(state, level, pos);
    }

    @Inject(method = "onHitEntity", at = @At("HEAD"))
    private void chronofield$rememberTarget(EntityHitResult hit, CallbackInfo ci) {
        AbstractArrow self = (AbstractArrow) (Object) this;
        chronofield$beforeHit = !self.level().isClientSide() && hit.getEntity() instanceof LivingEntity living
                && self.getPickupItemStackOrigin().is(ModRegistry.REWIND_ARROW_ITEM)
                ? RewindMarks.Frame.of(living)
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
        if (chronofield$beforeHit != null && living.isAlive()
                && !(living instanceof Player p && p.isSpectator())
                && !living.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                && !ModEnchantments.hasTemporalProtection(living)) {
            RewindMarks.mark(level, living, chronofield$beforeHit);
            chronofield$beforeHit = null;
            if (self.getOwner() instanceof ServerPlayer shooter) ModAdvancements.award(shooter, ModAdvancements.REWIND_ARROW);
            return;
        }
        if (self.getPickupItemStackOrigin().is(ModRegistry.SYNC_ARROW_ITEM)) {
            SyncLinks.hit(level, self.getOwner(), living);
            return;
        }
        if (chronofield$isFastForwardArrow()) {
            if (living.isAlive() && !(living instanceof Player p && p.isSpectator())
                    && !living.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                    && !ModEnchantments.hasTemporalProtection(living)) {
                FastForwardEffects.apply(level, living, FastForwardArrowItem.ENTITY_EFFECT_TICKS);
            }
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

    @Inject(method = "onHitBlock", at = @At("HEAD"), cancellable = true)
    private void chronofield$sweptRedirectorCheck(BlockHitResult hit, CallbackInfo ci) {
        AbstractArrow self = (AbstractArrow) (Object) this;
        if (!(self.level() instanceof ServerLevel level)) return;
        Vec3 prevPos = self.position();
        Vec3 endPos = hit.getLocation();
        if (prevPos.distanceToSqr(endPos) < 1.0E-6) {
            prevPos = new Vec3(self.xo, self.yo, self.zo);
        }
        if (prevPos.distanceToSqr(endPos) < 1.0E-6) return;
        BlockHitResult redirHit = level.clip(new net.minecraft.world.level.ClipContext(
                prevPos, endPos,
                net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE,
                net.minecraft.world.phys.shapes.CollisionContext.empty()));
        if (redirHit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            BlockPos rPos = redirHit.getBlockPos();
            BlockState rState = level.getBlockState(rPos);
            if (rState.is(ModRegistry.PROJECTILE_REDIRECTOR_BLOCK)
                    && com.chronofield.block.ProjectileRedirectorBlock.tryRedirect(level, rPos, rState, self)) {
                ci.cancel();
            }
        }
    }

    @Inject(method = "onHitBlock", at = @At("RETURN"))
    private void chronofield$openBubble(BlockHitResult hit, CallbackInfo ci) {
        AbstractArrow self = (AbstractArrow) (Object) this;
        if (chronofield$bubbleOpened || !(self.level() instanceof ServerLevel level)) return;
        if (level.getBlockState(hit.getBlockPos()).is(ModRegistry.TEMPORAL_BELL_BLOCK)) return;
        boolean chrono = chronofield$isChronoArrow();
        boolean fastForward = !chrono && chronofield$isFastForwardArrow();
        if (!chrono && !fastForward) return;
        chronofield$bubbleOpened = true;
        Vec3 at = hit.getLocation();
        Entity owner = self.getOwner();
        Player ownerPlayer = owner instanceof Player player ? player : null;
        if (chrono) {
            ChronoFieldManager.get(level).createTemporarySphereField(at, ChronoArrowItem.BUBBLE_RADIUS, TimeMode.STASIS, 0.0,
                    ChronoArrowItem.BUBBLE_TICKS, ownerPlayer != null ? ownerPlayer.getUUID() : null);
            level.sendParticles(ParticleTypes.SNOWFLAKE, at.x, at.y, at.z, 20, 1.0, 1.0, 1.0, 0.02);
            level.playSound(null, at.x, at.y, at.z, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 1.0f, 0.55f);
        } else {
            // Fast-Forward Arrow's 3.0x bubble intentionally affects everyone including the shooter
            var field = ChronoFieldManager.get(level).createTemporarySphereField(at, FastForwardArrowItem.BUBBLE_RADIUS,
                    TimeMode.DILATION, FastForwardArrowItem.BUBBLE_SCALE,
                    FastForwardArrowItem.BUBBLE_TICKS, null);
            field.setEntityOnly(true);
            ChronoFieldManager.get(level).markDirtyAndSync(field);
            level.sendParticles(new net.minecraft.core.particles.DustParticleOptions(0xFFAA22, 1.0f),
                    at.x, at.y, at.z, 20, 0.8, 0.8, 0.8, 0.04);
            level.playSound(null, at.x, at.y, at.z, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 1.0f, 1.75f);
        }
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
