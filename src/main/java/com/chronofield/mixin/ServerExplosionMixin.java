package com.chronofield.mixin;

import com.chronofield.block.RestorationSealBlockEntity;
import com.chronofield.core.FrozenExplosions;
import com.chronofield.watch.BlockHistoryLog;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ServerExplosion;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Lets Restoration Seals take blocks out of an explosion, the Chrono Lens remember what blew up, and
 * Stasis fields hold the part of an explosion that reaches them.
 */
@Mixin(ServerExplosion.class)
public abstract class ServerExplosionMixin {
    @Shadow
    @Final
    private ServerLevel level;

    @Unique
    private FrozenExplosions.Context chronofield$frozen;

    @Shadow
    public abstract Explosion.BlockInteraction getBlockInteraction();

    @Inject(method = "<init>", at = @At("RETURN"))
    private void chronofield$takeFrozenContext(CallbackInfo ci) {
        chronofield$frozen = FrozenExplosions.takeContext();
    }

    @Inject(method = "calculateExplodedPositions", at = @At("RETURN"))
    private void chronofield$spareFrozenBlocks(CallbackInfoReturnable<List<BlockPos>> cir) {
        FrozenExplosions.filterBlocks(level, chronofield$frozen, cir.getReturnValue());
    }

    @ModifyExpressionValue(method = "hurtEntities", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;"))
    private List<Entity> chronofield$spareFrozenEntities(List<Entity> entities) {
        return FrozenExplosions.filterEntities(level, chronofield$frozen, entities);
    }

    @Inject(method = "explode", at = @At("RETURN"))
    private void chronofield$holdFrozenPart(CallbackInfoReturnable<Integer> cir) {
        FrozenExplosions.afterExplode(level, chronofield$frozen);
        chronofield$frozen = null;
    }

    @Inject(method = "interactWithBlocks", at = @At("HEAD"))
    private void chronofield$beforeBlocksBreak(List<BlockPos> blocks, CallbackInfo ci) {
        Explosion.BlockInteraction interaction = getBlockInteraction();
        if (interaction != Explosion.BlockInteraction.DESTROY && interaction != Explosion.BlockInteraction.DESTROY_WITH_DECAY) {
            return;
        }
        BlockHistoryLog.onExplosion(level, blocks);
        RestorationSealBlockEntity.protect(level, blocks);
    }
}
