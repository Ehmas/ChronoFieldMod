package com.chronofield.block;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Projectile Redirector: solid to creatures, open to projectiles. A projectile that flies in freezes at
 * its front face for a moment and then leaves that way at the speed it came in with.
 * Placed facing the way the player looks.
 */
public class ProjectileRedirectorBlock extends DirectionalBlock {
    public static final int HOLD_TICKS = 6;

    public ProjectileRedirectorBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getNearestLookingDirection());
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return context instanceof EntityCollisionContext entityContext && entityContext.getEntity() instanceof Projectile
                ? Shapes.empty()
                : Shapes.block();
    }

    @Override
    protected void entityInside(BlockState state, Level level, BlockPos pos, Entity entity,
                                InsideBlockEffectApplier effectApplier, boolean isPrecise) {
        if (!(level instanceof ServerLevel serverLevel) || !(entity instanceof Projectile projectile)) return;
        Vec3 velocity = projectile.getDeltaMovement();
        if (velocity.lengthSqr() < 1.0E-4 || projectile.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return;
        Vec3 out = Vec3.atLowerCornerOf(state.getValue(FACING).getUnitVec3i());
        // On its way out already: this one was redirected here a moment ago
        if (velocity.normalize().dot(out) > 0.99) return;

        ChronoFieldManager manager = ChronoFieldManager.get(serverLevel);
        if (manager.isEntityInLocalStasis(projectile.getUUID())) return;
        // Held just outside the front face: an arrow that starts a tick inside a solid block counts as stuck in it
        Vec3 hold = Vec3.atCenterOf(pos).add(out.scale(0.6));
        projectile.setPos(hold);
        manager.applyLocalEntityStasis(projectile.getUUID(), HOLD_TICKS);
        manager.getPhaseShiftPhysics().redirectFrozenEntity(projectile, out, velocity.length());
        serverLevel.sendParticles(ParticleTypes.ELECTRIC_SPARK, hold.x, hold.y, hold.z, 6, 0.2, 0.2, 0.2, 0.02);
        serverLevel.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 0.7f, 1.6f);
    }
}
