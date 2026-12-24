package com.chronofield.block;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.AnchorAccess;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

/**
 * Temporal Bell: activates ONLY when struck by an arrow (never redstone!).
 * Opens a 16-block sphere that smoothly expands over 1.5 seconds (30 ticks), exempting only
 * the arrow's shooter. Stays open until the shooter closes it or 30 seconds (600 ticks) elapse.
 */
public class TemporalBellBlock extends BaseEntityBlock {
    public static final BooleanProperty RINGING = BooleanProperty.create("ringing");

    public TemporalBellBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(RINGING, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(RINGING);
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new TemporalBellBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide()) return null;
        return createTickerHelper(type, ModRegistry.TEMPORAL_BELL_BE, TemporalBellBlockEntity::serverTick);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (placer instanceof Player player && level.getBlockEntity(pos) instanceof TemporalBellBlockEntity be) {
            be.setOwner(player.getUUID());
        }
    }

    @Override
    protected void onProjectileHit(Level level, BlockState state, BlockHitResult hit, Projectile projectile) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        // Strictly arrow-triggered only (never redstone, snowballs, orbs, etc.)
        if (!(projectile instanceof AbstractArrow arrow)) return;
        BlockPos pos = hit.getBlockPos();
        if (serverLevel.getBlockEntity(pos) instanceof TemporalBellBlockEntity be) {
            be.onArrowHit(serverLevel, pos, state, arrow);
        }
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player.isSpectator()) return InteractionResult.PASS;
        if (!(level instanceof ServerLevel serverLevel)) return InteractionResult.SUCCESS;
        if (!(serverLevel.getBlockEntity(pos) instanceof TemporalBellBlockEntity be)) return InteractionResult.PASS;

        boolean isOp = player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
        if (be.isRinging()) {
            // Only the active shooter (or OP) can close the bell early; unowned bells require mayInteract
            boolean allowed = be.getActiveShooterId() != null
                    ? be.canClose(player.getUUID(), isOp)
                    : (isOp || serverLevel.mayInteract(player, pos));
            if (allowed) {
                be.deactivate(serverLevel, pos, state, player);
                return InteractionResult.SUCCESS;
            }
            player.sendOverlayMessage(Component.translatable("message.chronofield.bell_active_other"));
            return InteractionResult.SUCCESS;
        }

        if (!serverLevel.mayInteract(player, pos) || !AnchorAccess.mayConfigure(
                be.getOwner(), player.getUUID(), isOp, ChronoFieldConfig.get().anchorOwnerOnly)) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.anchor_locked"));
            return InteractionResult.SUCCESS;
        }
        be.cycleMode(player);
        return InteractionResult.SUCCESS;
    }

    @Override
    protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
        if (level.getBlockEntity(pos) instanceof TemporalBellBlockEntity be) {
            be.removeFieldOnly(level);
        }
        super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston);
    }

    @Override
    protected boolean hasAnalogOutputSignal(BlockState state) {
        return true;
    }

    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos, Direction direction) {
        return state.getValue(RINGING) ? 15 : 0;
    }
}
