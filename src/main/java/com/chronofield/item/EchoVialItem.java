package com.chronofield.item;

import com.chronofield.feature.EchoVials;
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

/**
 * Echo Vial: portable bottle storing up to 4 recorded 5-second Echo clones.
 * Sneak + Right-Click records/stops (or double-taps to clear when 4/4 full).
 * Right-Click replays stored clones using the owner player's inventory.
 */
public class EchoVialItem extends Item {
    public EchoVialItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.SUCCESS;
        }
        if (player.isShiftKeyDown()) {
            EchoVials.handleSneakUse(serverPlayer, stack);
        } else {
            EchoVials.tryPlayVial(serverPlayer, stack);
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        return EchoVials.getTrackCount(stack) > 0 || super.isFoil(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay,
                                Consumer<Component> tooltipAdder, TooltipFlag flag) {
        int count = EchoVials.getTrackCount(stack);
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.echo_vial.slots",
                count, EchoVials.MAX_SLOTS_PER_VIAL).withStyle(count > 0 ? ChatFormatting.AQUA : ChatFormatting.GRAY));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.echo_vial.use").withStyle(ChatFormatting.GRAY));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.echo_vial.record").withStyle(ChatFormatting.GRAY));
    }
}
