package com.chronofield.item;

import com.chronofield.watch.PocketWatchRewinder;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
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
 * Pocket Watch: right-click to rewind yourself 5 seconds (position, health, hunger, air, fire).
 */
public class PocketWatchItem extends Item {
    public static final int COOLDOWN_TICKS = 600; // 30s

    public PocketWatchItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.SUCCESS;
        }
        ItemStack stack = player.getItemInHand(hand);
        switch (PocketWatchRewinder.rewind(serverPlayer)) {
            case REWOUND -> {
                player.awardStat(Stats.ITEM_USED.get(this));
                if (!player.isCreative()) {
                    player.getCooldowns().addCooldown(stack, COOLDOWN_TICKS);
                }
                return InteractionResult.SUCCESS;
            }
            case NO_HISTORY -> player.sendOverlayMessage(Component.translatable("message.chronofield.watch_no_history"));
            case BLOCKED -> player.sendOverlayMessage(Component.translatable("message.chronofield.watch_blocked"));
        }
        return InteractionResult.FAIL;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay, Consumer<Component> tooltipAdder, TooltipFlag flag) {
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.pocket_watch.desc1").withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.pocket_watch.desc2").withStyle(ChatFormatting.GRAY));
    }
}
