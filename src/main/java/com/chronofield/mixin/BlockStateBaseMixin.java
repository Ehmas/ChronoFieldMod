package com.chronofield.mixin;

import com.chronofield.core.FrozenFluids;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Frozen water and lava can be stood on: see {@link FrozenFluids}. */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class BlockStateBaseMixin {
    // Runs for every block an entity collides with: ModifyReturnValue allocates nothing, unlike a cancellable inject
    @ModifyReturnValue(method = "getCollisionShape(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;",
            at = @At("RETURN"))
    private VoxelShape chronofield$frozenFluidSurface(VoxelShape shape, BlockGetter level, BlockPos pos, CollisionContext context) {
        return FrozenFluids.withFrozenSurface((BlockState) (Object) this, level, pos, context, shape);
    }
}
