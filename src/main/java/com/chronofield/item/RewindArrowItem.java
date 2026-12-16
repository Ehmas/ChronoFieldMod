package com.chronofield.item;

import com.chronofield.feature.RewindMarks;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;

import java.util.function.Consumer;

/** Rewind Arrow: see {@link RewindMarks}. The hit is handled in AbstractArrowMixin. */
public class RewindArrowItem extends ArrowItem {
    public RewindArrowItem(Properties properties) {
        super(properties);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay,
                                Consumer<Component> tooltipAdder, TooltipFlag flag) {
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.rewind_arrow.desc1", RewindMarks.REWIND_TICKS / 20)
                .withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.rewind_arrow.desc2").withStyle(ChatFormatting.GRAY));
    }
}
