package com.chronofield.mixin;

import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.StasisEdge;
import com.chronofield.core.TemporalTickScheduler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    @Unique
    private static final ThreadLocal<Integer> CHRONOFIELD$PENDING_ENTITY_EXTRA_TICKS = ThreadLocal.withInitial(() -> 0);
    @Unique
    private static final ThreadLocal<Integer> CHRONOFIELD$PENDING_BLOCK_EXTRA_TICKS = ThreadLocal.withInitial(() -> 0);
    @Unique
    private static final ThreadLocal<Integer> CHRONOFIELD$PENDING_FLUID_EXTRA_TICKS = ThreadLocal.withInitial(() -> 0);

    @Unique
    private static final ThreadLocal<StasisEdge.Flight> CHRONOFIELD$FLIGHT = new ThreadLocal<>();
    @Unique
    private boolean chronofield$currentChunkHasFields = false;

    @Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
    private void chronofield$onTickNonPassengerHead(Entity entity, CallbackInfo ci) {
        ServerLevel self = (ServerLevel) (Object) this;
        int ticks = TemporalTickScheduler.evaluateEntityTick(self, entity);
        if (ticks <= 0) {
            CHRONOFIELD$PENDING_ENTITY_EXTRA_TICKS.set(0);
            CHRONOFIELD$FLIGHT.remove();
            ci.cancel();
            return;
        }
        CHRONOFIELD$PENDING_ENTITY_EXTRA_TICKS.set(ticks - 1);
        CHRONOFIELD$FLIGHT.set(TemporalTickScheduler.hasOperationalStasis(self) ? StasisEdge.watch(entity) : null);
    }

    @Inject(method = "tickNonPassenger", at = @At("RETURN"))
    private void chronofield$onTickNonPassengerReturn(Entity entity, CallbackInfo ci) {
        int extra = CHRONOFIELD$PENDING_ENTITY_EXTRA_TICKS.get();
        StasisEdge.Flight flight = CHRONOFIELD$FLIGHT.get();
        CHRONOFIELD$FLIGHT.remove();
        if (flight != null && TemporalTickScheduler.freezeAtStasisEdge((ServerLevel) (Object) this, entity, flight)) {
            CHRONOFIELD$PENDING_ENTITY_EXTRA_TICKS.set(0);
            return;
        }
        if (extra > 0) {
            CHRONOFIELD$PENDING_ENTITY_EXTRA_TICKS.set(0);
            ServerLevel self = (ServerLevel) (Object) this;
            ChronoFieldManager.ResolvedFieldState resolved = ChronoFieldManager.get(self)
                    .resolveAt(entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ(), entity);
            ChronoField field = resolved.primaryField();
            if (field != null) {
                TemporalTickScheduler.runExtraEntityTicks(self, entity, extra, field);
            }
        }
    }

    @Inject(method = "tickBlock", at = @At("HEAD"), cancellable = true)
    private void chronofield$onTickBlockHead(BlockPos pos, Block block, CallbackInfo ci) {
        ServerLevel self = (ServerLevel) (Object) this;
        int ticks = TemporalTickScheduler.evaluateScheduledBlockTick(self, pos, block);
        if (ticks <= 0) {
            CHRONOFIELD$PENDING_BLOCK_EXTRA_TICKS.set(0);
            ci.cancel();
            return;
        }
        CHRONOFIELD$PENDING_BLOCK_EXTRA_TICKS.set(ticks - 1);
    }

    @Inject(method = "tickBlock", at = @At("RETURN"))
    private void chronofield$onTickBlockReturn(BlockPos pos, Block block, CallbackInfo ci) {
        int extra = CHRONOFIELD$PENDING_BLOCK_EXTRA_TICKS.get();
        if (extra > 0) {
            CHRONOFIELD$PENDING_BLOCK_EXTRA_TICKS.set(0);
            ServerLevel self = (ServerLevel) (Object) this;
            ChronoField field = ChronoFieldManager.get(self).resolveAtBlock(pos).primaryField();
            if (field != null) {
                TemporalTickScheduler.runExtraBlockTicks(self, pos, block, extra, field);
            }
        }
    }

    @Inject(method = "tickFluid", at = @At("HEAD"), cancellable = true)
    private void chronofield$onTickFluidHead(BlockPos pos, Fluid fluid, CallbackInfo ci) {
        ServerLevel self = (ServerLevel) (Object) this;
        int ticks = TemporalTickScheduler.evaluateScheduledFluidTick(self, pos, fluid);
        if (ticks <= 0) {
            CHRONOFIELD$PENDING_FLUID_EXTRA_TICKS.set(0);
            ci.cancel();
            return;
        }
        CHRONOFIELD$PENDING_FLUID_EXTRA_TICKS.set(ticks - 1);
    }

    @Inject(method = "tickFluid", at = @At("RETURN"))
    private void chronofield$onTickFluidReturn(BlockPos pos, Fluid fluid, CallbackInfo ci) {
        int extra = CHRONOFIELD$PENDING_FLUID_EXTRA_TICKS.get();
        if (extra > 0) {
            CHRONOFIELD$PENDING_FLUID_EXTRA_TICKS.set(0);
            ServerLevel self = (ServerLevel) (Object) this;
            ChronoField field = ChronoFieldManager.get(self).resolveAtBlock(pos).primaryField();
            if (field != null) {
                TemporalTickScheduler.runExtraFluidTicks(self, pos, fluid, extra, field);
            }
        }
    }

    @Inject(method = "tickChunk", at = @At("HEAD"))
    private void chronofield$onTickChunkHead(LevelChunk chunk, int randomTickSpeed, CallbackInfo ci) {
        this.chronofield$currentChunkHasFields = TemporalTickScheduler.chunkHasFields((ServerLevel) (Object) this, chunk);
    }

    @Redirect(
            method = "tickChunk",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/state/BlockState;randomTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"
            )
    )
    private void chronofield$redirectBlockRandomTick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (!this.chronofield$currentChunkHasFields) {
            state.randomTick(level, pos, random);
            return;
        }
        int ticks = TemporalTickScheduler.evaluateRandomTick(level, pos, state);
        if (ticks <= 0) return;
        for (int i = 0; i < ticks; i++) {
            BlockState current = i == 0 ? state : level.getBlockState(pos);
            if (!current.isRandomlyTicking()) break;
            current.randomTick(level, pos, random);
        }
    }

    @Redirect(
            method = "tickChunk",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/material/FluidState;randomTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"
            )
    )
    private void chronofield$redirectFluidRandomTick(FluidState fluidState, ServerLevel level, BlockPos pos, RandomSource random) {
        if (!this.chronofield$currentChunkHasFields) {
            fluidState.randomTick(level, pos, random);
            return;
        }
        int ticks = TemporalTickScheduler.evaluateRandomTick(level, pos, level.getBlockState(pos));
        if (ticks <= 0) return;
        for (int i = 0; i < ticks; i++) {
            FluidState current = i == 0 ? fluidState : level.getFluidState(pos);
            if (!current.isRandomlyTicking()) break;
            current.randomTick(level, pos, random);
        }
    }

    @Inject(method = "explode", at = @At("HEAD"))
    private void chronofield$onExplode(
            Entity source,
            DamageSource damageSource,
            ExplosionDamageCalculator damageCalculator,
            double x, double y, double z,
            float radius,
            boolean fire,
            Level.ExplosionInteraction explosionInteraction,
            ParticleOptions smallParticle,
            ParticleOptions largeParticle,
            WeightedList<?> blockParticles,
            Holder<SoundEvent> sound,
            CallbackInfo ci
    ) {
        TemporalTickScheduler.onExplosion((ServerLevel) (Object) this, x, y, z);
    }
}
