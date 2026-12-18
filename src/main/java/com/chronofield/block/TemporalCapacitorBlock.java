package com.chronofield.block;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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

import java.util.Map;

public class TemporalCapacitorBlock extends BaseEntityBlock {
    public static final BooleanProperty CHARGED = BooleanProperty.create("charged");

    /** Thematic fuel items that can be right-clicked into a Temporal Capacitor for instant Temporal Flux. */
    public static final Map<Item, Double> FLUX_FUELS = Map.of(
            Items.REDSTONE, 150.0,
            Items.AMETHYST_SHARD, 250.0,
            Items.ENDER_PEARL, 500.0,
            Items.AMETHYST_BLOCK, 1000.0,
            Items.REDSTONE_BLOCK, 1350.0,
            Items.CLOCK, 1500.0,
            Items.ECHO_SHARD, 2500.0,
            Items.NETHER_STAR, 10000.0
    );

    public static double getFuelFlux(Item item) {
        return FLUX_FUELS.getOrDefault(item, 0.0);
    }

    public TemporalCapacitorBlock(Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(CHARGED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(CHARGED);
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new TemporalCapacitorBlockEntity(pos, state);
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide()) return null;
        return createTickerHelper(type, ModRegistry.TEMPORAL_CAPACITOR_BE, TemporalCapacitorBlockEntity::serverTick);
    }

    @Override
    protected InteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
                                          Player player, InteractionHand hand, BlockHitResult hit) {
        if (player.isSpectator()) {
            return InteractionResult.PASS;
        }
        double fluxPerItem = getFuelFlux(stack.getItem());
        if (fluxPerItem <= 0.0) {
            return InteractionResult.TRY_WITH_EMPTY_HAND;
        }
        if (level.isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        return feed((ServerLevel) level, pos, player, stack, false);
    }

    /**
     * Feeds fuel into the capacitor: one item, or with {@code bulk} as many as it has room for.
     * Bulk feeding comes from Sneak + Right-Click, which vanilla never hands to a block while the
     * player holds an item, so ChronoFieldMod catches it first.
     */
    public static InteractionResult feed(ServerLevel serverLevel, BlockPos pos, Player player, ItemStack stack, boolean bulk) {
        if (player.isSpectator() || !serverLevel.mayInteract(player, pos)) return InteractionResult.PASS;
        double fluxPerItem = getFuelFlux(stack.getItem());
        if (fluxPerItem <= 0.0) return InteractionResult.PASS;
        BlockEntity be = serverLevel.getBlockEntity(pos);
        if (be instanceof TemporalCapacitorBlockEntity cap) {
            double room = cap.getMaxFlux() - cap.getStoredFlux();
            if (room <= 0.0) {
                player.sendOverlayMessage(Component.translatable("message.chronofield.capacitor_full"));
                return InteractionResult.CONSUME;
            }
            int maxNeeded = Math.max(1, (int) Math.ceil(room / fluxPerItem));
            int toConsume = bulk ? Math.min(stack.getCount(), maxNeeded) : 1;
            double added = cap.addFlux(toConsume * fluxPerItem);
            if (added > 0.0) {
                if (!player.isCreative()) {
                    stack.consume(toConsume, player);
                }
                serverLevel.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 0.8f, 1.35f);
                serverLevel.sendParticles(ParticleTypes.END_ROD, pos.getX() + 0.5, pos.getY() + 1.1, pos.getZ() + 0.5,
                        10, 0.3, 0.3, 0.3, 0.05);
                int pct = (int) Math.round(cap.getFillRatio() * 100.0);
                player.sendOverlayMessage(Component.translatable(
                        "message.chronofield.capacitor_fed",
                        String.format(java.util.Locale.ROOT, "%.0f", added),
                        String.format(java.util.Locale.ROOT, "%.0f", cap.getStoredFlux()),
                        String.format(java.util.Locale.ROOT, "%.0f", cap.getMaxFlux()),
                        pct
                ));
            }
        }
        return InteractionResult.CONSUME;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player.isSpectator()) {
            return InteractionResult.PASS;
        }
        if (level.isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        if (level instanceof ServerLevel serverLevel && !serverLevel.mayInteract(player, pos)) {
            return InteractionResult.PASS;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof TemporalCapacitorBlockEntity cap && level instanceof ServerLevel serverLevel) {
            // Infuse XP into Temporal Flux if player has XP and capacitor isn't full
            int owned = experiencePoints(player);
            double room = cap.getMaxFlux() - cap.getStoredFlux();
            double fluxPerXp = ChronoFieldConfig.get().capacitorFluxPerXpPoint;
            if (room > 0.0 && fluxPerXp > 0.0 && (player.isCreative() || owned > 0)) {
                int xpToTake = player.isShiftKeyDown() ? 50 : 10;
                int neededXp = Math.max(1, (int) Math.ceil(room / fluxPerXp));
                xpToTake = Math.min(xpToTake, neededXp);
                if (!player.isCreative()) {
                    xpToTake = Math.min(xpToTake, owned);
                }
                if (xpToTake > 0) {
                    double added = cap.addFlux(xpToTake * fluxPerXp);
                    if (added > 0.0) {
                        if (!player.isCreative()) {
                            player.giveExperiencePoints(-xpToTake);
                        }
                        serverLevel.playSound(null, pos, SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.BLOCKS, 0.7f, 1.3f);
                        serverLevel.sendParticles(ParticleTypes.ENCHANT, pos.getX() + 0.5, pos.getY() + 1.1, pos.getZ() + 0.5, 10, 0.3, 0.3, 0.3, 0.2);
                    }
                }
            }
            int pct = (int) Math.round(cap.getFillRatio() * 100.0);
            player.sendOverlayMessage(Component.translatable(
                    "message.chronofield.capacitor_status",
                    String.format(java.util.Locale.ROOT, "%.0f", cap.getStoredFlux()),
                    String.format(java.util.Locale.ROOT, "%.0f", cap.getMaxFlux()),
                    pct
            ));
        }
        return InteractionResult.CONSUME;
    }

    /**
     * The experience the player has right now. {@code totalExperience} is no use: spending levels
     * at an enchanting table or anvil does not lower it.
     */
    public static int experiencePoints(Player player) {
        int level = Math.max(0, player.experienceLevel);
        double whole = level <= 16 ? level * (double) level + 6.0 * level
                : level <= 31 ? 2.5 * level * level - 40.5 * level + 360.0
                : 4.5 * level * level - 162.5 * level + 2220.0;
        double total = whole + Math.round(player.experienceProgress * player.getXpNeededForNextLevel());
        return (int) Math.clamp(total, 0.0, Integer.MAX_VALUE);
    }

    @Override
    protected boolean hasAnalogOutputSignal(BlockState state) {
        return true;
    }

    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos, Direction direction) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof TemporalCapacitorBlockEntity cap) {
            return cap.getComparatorOutput();
        }
        return 0;
    }
}
