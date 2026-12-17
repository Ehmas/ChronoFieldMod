package com.chronofield.item;

import com.chronofield.watch.ParadoxTwins;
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

/** Paradox Mirror: right-click to call up yourself as you were five seconds ago, who does it all again. */
public class ParadoxMirrorItem extends Item {
    public static final int COOLDOWN_TICKS = 600; // 30s

    public ParadoxMirrorItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.SUCCESS;
        }
        switch (ParadoxTwins.summon(serverPlayer)) {
            case SUMMONED -> {
                player.awardStat(Stats.ITEM_USED.get(this));
                if (!player.isCreative()) player.getCooldowns().addCooldown(player.getItemInHand(hand), COOLDOWN_TICKS);
                return InteractionResult.SUCCESS;
            }
            case NO_HISTORY -> player.sendOverlayMessage(Component.translatable("message.chronofield.mirror_no_history"));
            case ALREADY_ACTIVE -> player.sendOverlayMessage(Component.translatable("message.chronofield.mirror_active"));
        }
        return InteractionResult.FAIL;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay, Consumer<Component> tooltipAdder, TooltipFlag flag) {
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.paradox_mirror.desc1").withStyle(ChatFormatting.LIGHT_PURPLE));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.paradox_mirror.desc2", COOLDOWN_TICKS / 20).withStyle(ChatFormatting.GRAY));
    }
}
