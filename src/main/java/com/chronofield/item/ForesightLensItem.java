package com.chronofield.item;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;

/**
 * Foresight Lens: wearable in the helmet slot OR held in mainhand/offhand.
 * Shows predicted projectile trajectories & final impact points, Rewind earliest start ghosts,
 * and Pocket Watch / Time Lock return destinations (including the wearer's own!).
 */
public class ForesightLensItem extends Item {
    public ForesightLensItem(Properties properties) {
        super(properties);
    }

    public static boolean isActiveFor(@Nullable Player player) {
        if (player == null) return false;
        return player.getItemBySlot(EquipmentSlot.HEAD).getItem() instanceof ForesightLensItem
                || player.getMainHandItem().getItem() instanceof ForesightLensItem
                || player.getOffhandItem().getItem() instanceof ForesightLensItem;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay,
                                Consumer<Component> tooltipAdder, TooltipFlag flag) {
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.foresight_lens.desc1").withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.foresight_lens.desc2").withStyle(ChatFormatting.GRAY));
    }
}
