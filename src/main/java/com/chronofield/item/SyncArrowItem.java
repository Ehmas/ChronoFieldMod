package com.chronofield.item;

import com.chronofield.feature.SyncLinks;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;

import java.util.function.Consumer;

/** Sync Arrow: links the time of the two living things it hits, one after the other. */
public class SyncArrowItem extends ArrowItem {
    public SyncArrowItem(Properties properties) {
        super(properties);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay,
                                Consumer<Component> tooltipAdder, TooltipFlag flag) {
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.sync_arrow.desc1",
                SyncLinks.LINK_TICKS / 20).withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.sync_arrow.desc2")
                .withStyle(ChatFormatting.GRAY));
    }
}
