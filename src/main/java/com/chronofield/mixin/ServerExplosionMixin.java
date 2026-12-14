package com.chronofield.mixin;

import com.chronofield.block.RestorationSealBlockEntity;
import com.chronofield.watch.BlockHistoryLog;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ServerExplosion;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/** Lets Restoration Seals take blocks out of an explosion, and the Chrono Lens remember what blew up. */
@Mixin(ServerExplosion.class)
public abstract class ServerExplosionMixin {
    @Shadow
    @Final
    private ServerLevel level;

    @Shadow
    public abstract Explosion.BlockInteraction getBlockInteraction();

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
