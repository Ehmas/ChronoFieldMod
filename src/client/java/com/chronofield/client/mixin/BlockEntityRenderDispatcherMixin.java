package com.chronofield.client.mixin;

import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.ChronoRuneBlockEntity;
import com.chronofield.block.FluxRelayBlockEntity;
import com.chronofield.block.TemporalBellBlockEntity;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.client.ClientFieldCache;
import com.chronofield.core.ChronoFieldTags;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Sub-tick interpolation for animated BlockEntities (pistons, chests, bells, beacons)
 * inside ChronoFields. Exempts ChronoAnchor and TemporalCapacitor.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @ModifyVariable(method = "tryExtractRenderState", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private float chronofield$modifyBlockEntityPartialTick(float partialTick, BlockEntity blockEntity) {
        if (!ClientFieldCache.hasAnyFields()
                || blockEntity == null
                || blockEntity instanceof ChronoAnchorBlockEntity
                || blockEntity instanceof TemporalCapacitorBlockEntity
                || blockEntity instanceof FluxRelayBlockEntity
                || blockEntity instanceof ChronoRuneBlockEntity
                || blockEntity instanceof TemporalBellBlockEntity
                || blockEntity.getBlockState().is(ChronoFieldTags.IMMUNE_BLOCKS)) {
            return partialTick;
        }
        BlockPos pos = blockEntity.getBlockPos();
        return ClientFieldCache.computeSubTickPartialTickForBlock(
                pos.getX() + 0.5,
                pos.getY() + 0.5,
                pos.getZ() + 0.5,
                partialTick
        );
    }
}
