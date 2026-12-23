package com.chronofield.block;

import com.chronofield.core.AnchorAccess;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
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
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

/**
 * Compact floor-plate time mine / rune:
 * - Modes: 0 = STASIS (0.0x, 2.5s), 1 = SLOW (0.15x, 5s), 2 = ACCEL (3.0x, 5s).
 * - Creative-placed runes fire whenever stepped on or redstone-pulsed (0 Flux, 0 cooldown).
 * - Survival-placed runes draw Flux from adjacent/relayed Temporal Capacitors and enforce a 5s cooldown.
 * Immune to ChronoFields so Survival cooldowns stay exact even inside their own Stasis/Slow bubble.
 */
public class ChronoRuneBlock extends BaseEntityBlock {
    public static final int MODE_STASIS = 0;
    public static final int MODE_SLOW = 1;
    public static final int MODE_ACCEL = 2;

    public static final IntegerProperty MODE = IntegerProperty.create("mode", 0, 2);
    public static final BooleanProperty READY = BooleanProperty.create("ready");
    private static final VoxelShape OUTLINE_SHAPE = Block.box(1.0, 0.0, 1.0, 15.0, 2.0, 15.0);

    public ChronoRuneBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any()
                .setValue(MODE, MODE_STASIS)
                .setValue(READY, true));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(MODE, READY);
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return OUTLINE_SHAPE;
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return Shapes.empty();
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level instanceof ServerLevel serverLevel
                && serverLevel.getBlockEntity(pos) instanceof ChronoRuneBlockEntity be) {
            be.initialize(serverLevel, placer instanceof ServerPlayer sp ? sp : null);
        }
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ChronoRuneBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide()) return null;
        return createTickerHelper(type, ModRegistry.CHRONO_RUNE_BE, ChronoRuneBlockEntity::serverTick);
    }

    @Override
    protected void entityInside(BlockState state, Level level, BlockPos pos, Entity entity,
                                InsideBlockEffectApplier effectApplier, boolean isPrecise) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        if (!(entity instanceof LivingEntity living) || !living.isAlive() || living.isSpectator()) return;
        if (!(serverLevel.getBlockEntity(pos) instanceof ChronoRuneBlockEntity be)) return;
        be.tryTrigger(serverLevel, state, living);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player.isSpectator()) return InteractionResult.PASS;
        if (!(level instanceof ServerLevel serverLevel)) return InteractionResult.SUCCESS;
        if (!(serverLevel.getBlockEntity(pos) instanceof ChronoRuneBlockEntity be)) return InteractionResult.PASS;
        if (!mayConfigure(serverLevel, pos, player, be)) return InteractionResult.PASS;

        if (player.isShiftKeyDown()) {
            return toggleOwnerExempt(serverLevel, pos, player, be);
        }
        int nextMode = (state.getValue(MODE) + 1) % 3;
        be.setMode(serverLevel, state, nextMode);
        String modeKey = switch (nextMode) {
            case MODE_SLOW -> "message.chronofield.rune_mode_slow";
            case MODE_ACCEL -> "message.chronofield.rune_mode_accel";
            default -> "message.chronofield.rune_mode_stasis";
        };
        player.sendOverlayMessage(Component.translatable(modeKey));
        return InteractionResult.SUCCESS;
    }

    public static boolean mayConfigure(ServerLevel level, BlockPos pos, Player player, ChronoRuneBlockEntity be) {
        if (!(player instanceof ServerPlayer sp)) return false;
        boolean allowed = level.mayInteract(sp, pos) && AnchorAccess.mayConfigure(
                be.getOwner(), sp.getUUID(), sp.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER),
                ChronoFieldConfig.get().anchorOwnerOnly);
        if (!allowed) {
            sp.sendOverlayMessage(Component.translatable("message.chronofield.anchor_locked"));
        }
        return allowed;
    }

    public static InteractionResult toggleOwnerExempt(ServerLevel level, BlockPos pos, Player player, ChronoRuneBlockEntity be) {
        boolean next = be.toggleOwnerExempt();
        player.sendOverlayMessage(Component.translatable(
                next ? "message.chronofield.rune_exempt_on" : "message.chronofield.rune_exempt_off"));
        return InteractionResult.SUCCESS;
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        if (level instanceof ServerLevel serverLevel) {
            ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(serverLevel);
            if (mgr != null) mgr.removeField(ChronoRuneBlockEntity.fieldIdFor(pos));
        }
        return super.playerWillDestroy(level, pos, state, player);
    }
}
