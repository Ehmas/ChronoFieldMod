package com.chronofield.item;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;

import java.util.function.Consumer;

/**
 * Fast-Forward Arrow: accelerates time on hit entities (burning through active status effects & fire
 * at 4x speed for 3 seconds), and opens a temporary entity-only Accelerate bubble where it hits a block.
 */
public class FastForwardArrowItem extends ArrowItem {
    public static final double BUBBLE_RADIUS = 2.5;
    public static final double BUBBLE_SCALE = 3.0;
    public static final int BUBBLE_TICKS = 60;
    public static final int ENTITY_EFFECT_TICKS = 60;

    public FastForwardArrowItem(Properties properties) {
        super(properties);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay,
                                Consumer<Component> tooltipAdder, TooltipFlag flag) {
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.fast_forward_arrow.desc1",
                ENTITY_EFFECT_TICKS / 20).withStyle(ChatFormatting.GOLD));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.fast_forward_arrow.desc2")
                .withStyle(ChatFormatting.GRAY));
    }
}
