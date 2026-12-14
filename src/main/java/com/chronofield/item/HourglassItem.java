package com.chronofield.item;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.feature.HourglassBubbles;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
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

/** Hourglass: right-click to slow everything around you for a few seconds while you keep your speed. */
public class HourglassItem extends Item {
    public HourglassItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.SUCCESS;
        }
        if (!HourglassBubbles.start(serverPlayer)) {
            return InteractionResult.FAIL;
        }
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        ItemStack stack = player.getItemInHand(hand);
        if (!player.isCreative() && cfg.hourglassCooldownTicks > 0) {
            player.getCooldowns().addCooldown(stack, cfg.hourglassCooldownTicks);
        }
        player.awardStat(Stats.ITEM_USED.get(this));
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.PLAYERS, 1.0f, 0.6f);
        player.sendOverlayMessage(Component.translatable("message.chronofield.hourglass_started",
                Math.max(1, cfg.hourglassDurationTicks / 20)));
        return InteractionResult.SUCCESS;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay,
                                Consumer<Component> tooltipAdder, TooltipFlag flag) {
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.hourglass.desc1",
                Math.max(1, cfg.hourglassDurationTicks / 20)).withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.hourglass.desc2",
                cfg.hourglassCooldownTicks / 20).withStyle(ChatFormatting.GRAY));
    }
}
