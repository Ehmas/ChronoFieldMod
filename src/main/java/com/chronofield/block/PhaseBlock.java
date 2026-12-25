package com.chronofield.block;

import com.chronofield.core.TimeMode;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** A block that is solid only at a chosen flow of time; otherwise everything passes through it. */
public class PhaseBlock extends BaseEntityBlock {
    public enum Phase implements StringRepresentable {
        STASIS, SLOW, NORMAL, FAST, REWIND;

        public static Phase of(TimeMode mode, double scale) {
            return switch (mode) {
                case STASIS -> STASIS;
                case REWIND -> REWIND;
                case LOOP -> NORMAL;
                case DILATION, ANOMALY, KINETIC, PULSE ->
                        scale <= 0.0 ? STASIS : scale < 1.0 ? SLOW : scale > 1.0 ? FAST : NORMAL;
            };
        }

        @Override
        public String getSerializedName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** The time at which the block is solid. */
    public static final EnumProperty<Phase> PHASE = EnumProperty.create("phase", Phase.class);
    /** Solid at every other time instead. */
    public static final BooleanProperty INVERTED = BooleanProperty.create("inverted");
    public static final BooleanProperty SOLID = BooleanProperty.create("solid");

    private static final int MAX_GROUP = 512;

    public PhaseBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any()
                .setValue(PHASE, Phase.STASIS).setValue(INVERTED, false).setValue(SOLID, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(PHASE, INVERTED, SOLID);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        BlockState against = context.getLevel().getBlockState(
                context.getClickedPos().relative(context.getClickedFace().getOpposite()));
        return against.is(this)
                ? defaultBlockState().setValue(PHASE, against.getValue(PHASE)).setValue(INVERTED, against.getValue(INVERTED))
                : defaultBlockState();
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new PhaseBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide()) return null;
        return createTickerHelper(type, ModRegistry.PHASE_BLOCK_BE, PhaseBlockEntity::serverTick);
    }

    // The outline stays a full cube (default getShape) so an open block can still be targeted and broken
    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return state.getValue(SOLID) ? Shapes.block() : Shapes.empty();
    }

    @Override
    protected VoxelShape getOcclusionShape(BlockState state) {
        return state.getValue(SOLID) ? Shapes.block() : Shapes.empty();
    }

    @Override
    protected boolean propagatesSkylightDown(BlockState state) {
        return !state.getValue(SOLID);
    }

    @Override
    protected boolean skipRendering(BlockState state, BlockState neighbor, Direction direction) {
        return !state.getValue(SOLID) && neighbor.is(this) && !neighbor.getValue(SOLID);
    }

    @Override
    protected boolean isPathfindable(BlockState state, PathComputationType type) {
        return !state.getValue(SOLID) && type != PathComputationType.WATER;
    }

    @Override
    protected boolean canBeReplaced(BlockState state, Fluid fluid) {
        // The default lets a bucket overwrite any block without collision
        return false;
    }

    @Override
    protected InteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player,
                                          InteractionHand hand, BlockHitResult hit) {
        return stack.getItem() instanceof BlockItem ? InteractionResult.PASS : InteractionResult.TRY_WITH_EMPTY_HAND;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (!player.mayBuild()) return InteractionResult.PASS;
        if (level instanceof ServerLevel serverLevel) {
            if (!serverLevel.mayInteract(player, pos)) return InteractionResult.PASS;
            boolean invert = player.isSecondaryUseActive();
            Phase[] phases = Phase.values();
            Phase phase = invert ? state.getValue(PHASE) : phases[(state.getValue(PHASE).ordinal() + 1) % phases.length];
            boolean inverted = state.getValue(INVERTED) != invert;
            for (BlockPos member : group(serverLevel, pos, state, player)) {
                serverLevel.setBlock(member,
                        serverLevel.getBlockState(member).setValue(PHASE, phase).setValue(INVERTED, inverted),
                        Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            }
            player.sendOverlayMessage(Component.translatable(
                    inverted ? "message.chronofield.phase_block_inverted" : "message.chronofield.phase_block",
                    Component.translatable("message.chronofield.phase." + phase.getSerializedName())));
        }
        return InteractionResult.SUCCESS;
    }

    /** The face-connected phase blocks sharing the settings of the one at {@code origin}. */
    private List<BlockPos> group(ServerLevel level, BlockPos origin, BlockState settings, Player player) {
        List<BlockPos> group = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        group.add(origin);
        seen.add(origin);
        for (int i = 0; i < group.size(); i++) {
            for (Direction direction : Direction.values()) {
                BlockPos next = group.get(i).relative(direction);
                if (group.size() >= MAX_GROUP) return group;
                if (!seen.add(next) || !level.isLoaded(next) || !level.mayInteract(player, next)) continue;
                BlockState state = level.getBlockState(next);
                if (state.is(this) && state.getValue(PHASE) == settings.getValue(PHASE)
                        && state.getValue(INVERTED) == settings.getValue(INVERTED)) {
                    group.add(next);
                }
            }
        }
        return group;
    }
}
