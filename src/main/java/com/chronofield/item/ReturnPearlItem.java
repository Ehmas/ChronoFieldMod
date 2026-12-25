package com.chronofield.item;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.feature.ReturnPearls;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.Level;

import java.util.function.Consumer;

/** Teleports its thrower where it lands and pulls them back a few seconds later. Not used up. */
public class ReturnPearlItem extends Item {
    public ReturnPearlItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.SUCCESS;
        }
        ReturnPearls.use(serverPlayer, hand);
        // Always consumed, so a second pearl in the other hand does not act on the same click
        return InteractionResult.CONSUME;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay, Consumer<Component> tooltipAdder, TooltipFlag flag) {
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.return_pearl.desc1",
                cfg.returnPearlDelayTicks / 20).withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.return_pearl.desc2",
                cfg.returnPearlCooldownTicks / 20).withStyle(ChatFormatting.GRAY));
    }
}
