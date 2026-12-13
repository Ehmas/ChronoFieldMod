package com.chronofield.item;

import com.chronofield.entity.ChronoOrbEntity;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.Level;

import java.util.function.Consumer;

/**
 * Chrono Orb:
 * Throwable pocket temporal field (zero background overhead when not thrown!):
 * - Right-Click: throws a ChronoOrbEntity that opens a short-lived Stasis (0.0x, 6s) or
 *   Slow-Motion (0.15x, 8s) sphere at the impact point, exempting the thrower.
 * - Sneak + Right-Click: toggles between STASIS and SLOW-MO mode.
 */
public class ChronoOrbItem extends Item {
    public static final String KEY_ORB_MODE = "OrbMode";
    public static final String MODE_STASIS = "stasis";
    public static final String MODE_SLOW = "slow";

    public static final double STASIS_RADIUS = 4.5;
    public static final int STASIS_DURATION_TICKS = 120; // 6s

    public static final double SLOW_RADIUS = 5.0;
    public static final double SLOW_SCALE = 0.15;
    public static final int SLOW_DURATION_TICKS = 160; // 8s

    public ChronoOrbItem(Properties properties) {
        super(properties);
    }

    public static boolean isStasisMode(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return true;
        return !MODE_SLOW.equals(data.copyTag().getStringOr(KEY_ORB_MODE, MODE_STASIS));
    }

    public static void setStasisMode(ItemStack stack, boolean stasis) {
        CustomData existing = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        CompoundTag tag = existing.copyTag();
        tag.putString(KEY_ORB_MODE, stasis ? MODE_STASIS : MODE_SLOW);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);

        // Sneak + Right-Click toggles between STASIS and SLOW-MO
        if (player.isShiftKeyDown()) {
            if (!level.isClientSide()) {
                boolean nextStasis = !isStasisMode(stack);
                setStasisMode(stack, nextStasis);
                level.playSound(null, player.getX(), player.getY(), player.getZ(),
                        SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.PLAYERS, 0.5f, nextStasis ? 1.4f : 0.9f);
                player.sendOverlayMessage(Component.translatable(
                        nextStasis ? "message.chronofield.orb_mode_stasis" : "message.chronofield.orb_mode_slow"
                ));
            }
            return InteractionResult.SUCCESS;
        }

        boolean stasis = isStasisMode(stack);
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.ENDER_PEARL_THROW, SoundSource.NEUTRAL, 0.6f, stasis ? 1.35f : 0.95f);

        if (level instanceof ServerLevel serverLevel) {
            ChronoOrbEntity orb = new ChronoOrbEntity(serverLevel, player, stack.copyWithCount(1), stasis);
            orb.shootFromRotation(player, player.getXRot(), player.getYRot(), 0.0f, 1.45f, 0.8f);
            serverLevel.addFreshEntity(orb);
        }

        player.awardStat(Stats.ITEM_USED.get(this));
        if (!player.isCreative()) {
            player.getCooldowns().addCooldown(stack, 20);
            stack.consume(1, player);
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay, Consumer<Component> tooltipAdder, TooltipFlag flag) {
        boolean stasis = isStasisMode(stack);
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.chrono_orb.desc1").withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.chrono_orb.desc2").withStyle(ChatFormatting.GRAY));
        tooltipAdder.accept(Component.translatable(
                stasis ? "message.chronofield.orb_mode_stasis" : "message.chronofield.orb_mode_slow"
        ).withStyle(stasis ? ChatFormatting.WHITE : ChatFormatting.AQUA));
    }
}
