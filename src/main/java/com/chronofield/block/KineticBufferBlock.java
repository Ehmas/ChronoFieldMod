package com.chronofield.block;

import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Kinetic Buffer Pad (6-way directional):
 * Records non-walking momentum (falls/jumps, thrown items, falling blocks, projectiles) permanently
 * with no timeout, then launches the next living entity touching its active face (even through
 * thin covers like carpets or pressure plates). Sneak + Right-Click clears stored momentum.
 */
public class KineticBufferBlock extends BaseEntityBlock {
    public static final EnumProperty<Direction> FACING = BlockStateProperties.FACING;
    public static final BooleanProperty CHARGED = BooleanProperty.create("charged");

    public KineticBufferBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any()
                .setValue(FACING, Direction.UP)
                .setValue(CHARGED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, CHARGED);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getNearestLookingDirection().getOpposite());
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(FACING)));
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new KineticBufferBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide()) return null;
        return createTickerHelper(type, ModRegistry.KINETIC_BUFFER_BE, KineticBufferBlockEntity::serverTick);
    }

    @Override
    public void fallOn(Level level, BlockState state, BlockPos pos, Entity entity, double fallDistance) {
        if (level instanceof ServerLevel serverLevel
                && state.getValue(FACING) == Direction.UP
                && entity instanceof LivingEntity living
                && fallDistance > KineticBufferBlockEntity.MIN_FALL_DISTANCE
                && serverLevel.getBlockEntity(pos) instanceof KineticBufferBlockEntity be
                && !be.isCharged()) {
            double speed = KineticBufferBlockEntity.speedFromFall(fallDistance);
            be.chargeFrom(serverLevel, state, speed, living.getUUID(), KineticBufferBlockEntity.ENTITY_ARM_GRACE_TICKS);
            living.resetFallDistance();
            return;
        }
        super.fallOn(level, state, pos, entity, fallDistance);
    }

    @Override
    protected void onProjectileHit(Level level, BlockState state, BlockHitResult hit, Projectile projectile) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        if (projectile.typeHolder().is(com.chronofield.core.ChronoFieldTags.IMMUNE_ENTITIES)) return;
        Direction facing = state.getValue(FACING);
        if (hit.getDirection() != facing) return;
        BlockPos frontPos = hit.getBlockPos().relative(facing);
        if (!serverLevel.isLoaded(frontPos) || serverLevel.getBlockState(frontPos).isCollisionShapeFullBlock(serverLevel, frontPos)) {
            return;
        }
        if (!(serverLevel.getBlockEntity(hit.getBlockPos()) instanceof KineticBufferBlockEntity be)) return;
        if (be.isCharged() || be.isInPostLaunchCooldown()) return;
        double speed = KineticBufferBlockEntity.speedFromProjectile(projectile.getDeltaMovement().length());
        if (speed <= 0.0) return;
        be.chargeFrom(serverLevel, state, speed, projectile.getUUID(), KineticBufferBlockEntity.OBJ_ARM_GRACE_TICKS);
        if (!(projectile instanceof net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile)) {
            projectile.setDeltaMovement(0.0, 0.0, 0.0);
            projectile.needsSync = true;
            projectile.syncVelocity = true;
        }
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player.isSpectator()) return InteractionResult.PASS;
        if (!(level instanceof ServerLevel serverLevel)) return InteractionResult.SUCCESS;
        if (!serverLevel.mayInteract(player, pos)) return InteractionResult.PASS;
        if (serverLevel.getBlockEntity(pos) instanceof KineticBufferBlockEntity be) {
            if (player.isShiftKeyDown()) {
                clearWithMessage(serverLevel, pos, state, player, be);
            } else if (be.isCharged()) {
                player.sendOverlayMessage(Component.translatable(
                        "message.chronofield.buffer_charged",
                        String.format(Locale.ROOT, "%.2f", be.getStoredSpeed()),
                        state.getValue(FACING).getSerializedName()
                ));
            } else {
                player.sendOverlayMessage(Component.translatable("message.chronofield.buffer_empty"));
            }
        }
        return InteractionResult.SUCCESS;
    }

    public static InteractionResult clearWithMessage(
            ServerLevel level, BlockPos pos, BlockState state, Player player, KineticBufferBlockEntity be
    ) {
        if (be.isCharged()) {
            be.clearCharge(level, state);
            player.sendOverlayMessage(Component.translatable("message.chronofield.buffer_cleared"));
        } else {
            player.sendOverlayMessage(Component.translatable("message.chronofield.buffer_empty"));
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    protected boolean hasAnalogOutputSignal(BlockState state) {
        return true;
    }

    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos, Direction direction) {
        if (level.getBlockEntity(pos) instanceof KineticBufferBlockEntity be) {
            return be.getComparatorOutput();
        }
        return 0;
    }
}
