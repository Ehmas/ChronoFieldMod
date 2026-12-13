package com.chronofield.item;

import com.chronofield.config.ChronoFieldConfig;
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
 * Pocket Watch: right-click to play your last 5 seconds backwards, including the blocks you broke or placed.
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
        int cooldown = Math.max(0, ChronoFieldConfig.get().pocketWatchCooldownTicks);

        // Sneak + Right-Click: Temporal Bookmark (15s Time Lock)
        if (player.isShiftKeyDown()) {
            switch (PocketWatchRewinder.toggleBookmark(serverPlayer)) {
                case LOCKED -> {
                    int seconds = Math.max(1, ChronoFieldConfig.get().temporalBookmarkTicks / 20);
                    player.sendOverlayMessage(Component.translatable("message.chronofield.watch_bookmark_set", seconds));
                    return InteractionResult.SUCCESS;
                }
                case RETURNED -> {
                    player.awardStat(Stats.ITEM_USED.get(this));
                    if (!player.isCreative() && cooldown > 0) {
                        player.getCooldowns().addCooldown(stack, cooldown);
                    }
                    player.sendOverlayMessage(Component.translatable("message.chronofield.watch_bookmark_returned"));
                    return InteractionResult.SUCCESS;
                }
                case ALREADY_REWINDING -> {
                    return InteractionResult.FAIL;
                }
            }
        }

        switch (PocketWatchRewinder.start(serverPlayer)) {
            case STARTED -> {
                player.awardStat(Stats.ITEM_USED.get(this));
                if (!player.isCreative() && cooldown > 0) {
                    player.getCooldowns().addCooldown(stack, cooldown);
                }
                return InteractionResult.SUCCESS;
            }
            case NO_HISTORY -> player.sendOverlayMessage(Component.translatable("message.chronofield.watch_no_history"));
            case ALREADY_REWINDING -> {}
        }
        return InteractionResult.FAIL;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay, Consumer<Component> tooltipAdder, TooltipFlag flag) {
        int cdSecs = Math.max(0, ChronoFieldConfig.get().pocketWatchCooldownTicks) / 20;
        int lockSecs = Math.max(1, ChronoFieldConfig.get().temporalBookmarkTicks / 20);
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.pocket_watch.desc1").withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.pocket_watch.desc2", cdSecs).withStyle(ChatFormatting.GRAY));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.pocket_watch.desc3", lockSecs).withStyle(ChatFormatting.GOLD));
    }
}
