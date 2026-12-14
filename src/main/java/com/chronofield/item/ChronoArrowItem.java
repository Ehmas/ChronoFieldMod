package com.chronofield.item;

import com.chronofield.config.ChronoFieldConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;

import java.util.function.Consumer;

/**
 * Chrono Arrow: a creature it hits is frozen in time for a moment; where it sticks into a block it leaves
 * a small Stasis bubble. The effect itself lives in AbstractArrowMixin.
 */
public class ChronoArrowItem extends ArrowItem {
    /** Size and life of the bubble a Chrono Arrow leaves in a block. */
    public static final double BUBBLE_RADIUS = 2.5;
    public static final int BUBBLE_TICKS = 60;

    public ChronoArrowItem(Properties properties) {
        super(properties);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay,
                                Consumer<Component> tooltipAdder, TooltipFlag flag) {
        int seconds = Math.max(1, ChronoFieldConfig.get().chronoArrowStasisTicks / 20);
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.chrono_arrow.desc1", seconds).withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.chrono_arrow.desc2").withStyle(ChatFormatting.GRAY));
    }
}
