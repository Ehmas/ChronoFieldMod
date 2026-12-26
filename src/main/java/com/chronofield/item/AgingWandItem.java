package com.chronofield.item;

import com.chronofield.core.ChronoFieldTags;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.WeatheringCopper;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Aging Wand: right-click lets time pass for one block (it gets the random ticks of a long wait) or grows
 * a young animal up. Sneak + right-click turns time back: copper loses its patina, cracked and mossy
 * stone heals, anvils mend, plants shrink a stage and animals become young again.
 */
public class AgingWandItem extends Item {
    /** About eleven minutes of random ticks for one block. */
    public static final int AGING_TICKS = 48;
    private static final int COOLDOWN_TICKS = 10;
    private static final int BABY_AGE = -24000;

    private static final Map<Block, Block> YOUNGER = Map.ofEntries(
            Map.entry(Blocks.CRACKED_STONE_BRICKS, Blocks.STONE_BRICKS),
            Map.entry(Blocks.MOSSY_STONE_BRICKS, Blocks.STONE_BRICKS),
            Map.entry(Blocks.MOSSY_COBBLESTONE, Blocks.COBBLESTONE),
            Map.entry(Blocks.CRACKED_DEEPSLATE_BRICKS, Blocks.DEEPSLATE_BRICKS),
            Map.entry(Blocks.CRACKED_DEEPSLATE_TILES, Blocks.DEEPSLATE_TILES),
            Map.entry(Blocks.CRACKED_NETHER_BRICKS, Blocks.NETHER_BRICKS),
            Map.entry(Blocks.CRACKED_POLISHED_BLACKSTONE_BRICKS, Blocks.POLISHED_BLACKSTONE_BRICKS),
            Map.entry(Blocks.DAMAGED_ANVIL, Blocks.CHIPPED_ANVIL),
            Map.entry(Blocks.CHIPPED_ANVIL, Blocks.ANVIL)
    );

    public AgingWandItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        BlockPos pos = context.getClickedPos();
        BlockState before = level.getBlockState(pos);
        if (before.hasBlockEntity() || before.is(ChronoFieldTags.IMMUNE_BLOCKS)) return InteractionResult.PASS;
        Player player = context.getPlayer();
        if (player != null && player.getCooldowns().isOnCooldown(context.getItemInHand())) {
            return InteractionResult.PASS;
        }
        boolean backwards = player != null && player.isShiftKeyDown();
        if (level.isClientSide()) {
            return backwards ? (younger(before) != null ? InteractionResult.SUCCESS : InteractionResult.PASS)
                    : (before.isRandomlyTicking() ? InteractionResult.SUCCESS : InteractionResult.PASS);
        }
        ServerLevel serverLevel = (ServerLevel) level;
        if (player != null && (!player.mayBuild() || !serverLevel.mayInteract(player, pos))) {
            return InteractionResult.PASS;
        }
        boolean changed;
        if (backwards) {
            BlockState target = younger(before);
            changed = target != null && serverLevel.setBlock(pos, target, Block.UPDATE_ALL);
        } else {
            changed = age(serverLevel, pos, before);
        }
        if (!changed) {
            if (player != null) player.sendOverlayMessage(Component.translatable("message.chronofield.wand_nothing"));
            return InteractionResult.PASS;
        }
        effects(serverLevel, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, backwards);
        spend(context.getItemInHand(), player, context.getHand());
        return InteractionResult.SUCCESS;
    }

    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target, InteractionHand hand) {
        if (!(target instanceof AgeableMob mob) || !mob.isAlive() || player.getCooldowns().isOnCooldown(stack)) return InteractionResult.PASS;
        boolean backwards = player.isShiftKeyDown();
        if (backwards == mob.isBaby()) return InteractionResult.PASS;
        if (!(player.level() instanceof ServerLevel level)) return InteractionResult.SUCCESS;
        if (ModEnchantments.hasTemporalProtection(mob)) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.entity_immune"));
            return InteractionResult.FAIL;
        }
        if (!level.mayInteract(player, target.blockPosition())) return InteractionResult.PASS;
        mob.setAge(backwards ? BABY_AGE : 0);
        effects(level, mob.getX(), mob.getY() + mob.getBbHeight() * 0.5, mob.getZ(), backwards);
        spend(stack, player, hand);
        return InteractionResult.SUCCESS;
    }

    /** Gives the block the random ticks it would get over a long wait. */
    public static boolean age(ServerLevel level, BlockPos pos, BlockState before) {
        if (!before.isRandomlyTicking()) return false;
        for (int i = 0; i < AGING_TICKS; i++) {
            BlockState current = level.getBlockState(pos);
            if (!current.isRandomlyTicking() || current.hasBlockEntity()) break;
            current.randomTick(level, pos, level.getRandom());
        }
        return level.getBlockState(pos) != before;
    }

    /** The block one step back in time, or null if it has no younger form. */
    @Nullable
    public static BlockState younger(BlockState state) {
        Block younger = YOUNGER.get(state.getBlock());
        if (younger != null) return younger.withPropertiesOf(state);
        var copper = WeatheringCopper.getPrevious(state);
        if (copper.isPresent()) return copper.get();
        for (Property<?> property : state.getProperties()) {
            if (property instanceof IntegerProperty age && ("age".equals(age.getName()) || "stage".equals(age.getName()))) {
                int value = state.getValue(age);
                int min = age.getPossibleValues().getFirst();
                return value > min ? state.setValue(age, value - 1) : null;
            }
        }
        return null;
    }

    private static void spend(ItemStack stack, @Nullable Player player, InteractionHand hand) {
        if (player == null) return;
        stack.hurtAndBreak(1, player, hand);
        player.getCooldowns().addCooldown(stack, COOLDOWN_TICKS);
    }

    private static void effects(ServerLevel level, double x, double y, double z, boolean backwards) {
        level.sendParticles(backwards ? ParticleTypes.REVERSE_PORTAL : ParticleTypes.HAPPY_VILLAGER,
                x, y, z, 14, 0.4, 0.4, 0.4, 0.02);
        level.playSound(null, x, y, z, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS,
                0.8f, backwards ? 0.6f : 1.4f);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay,
                                Consumer<Component> tooltipAdder, TooltipFlag flag) {
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.aging_wand.desc1").withStyle(ChatFormatting.GREEN));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.aging_wand.desc2").withStyle(ChatFormatting.LIGHT_PURPLE));
    }
}
