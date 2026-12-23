package com.chronofield.item;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.feature.ProjectileHistory;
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
 * Recall Rod: reverses a flying or stuck projectile back along its recorded trajectory
 * so it can strike its original shooter. Projectiles only (never mobs).
 */
public class RecallRodItem extends Item {
    public RecallRodItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (player.isSpectator()) return InteractionResult.PASS;
        if (level.isClientSide()) return InteractionResult.SUCCESS;

        if (!(player instanceof ServerPlayer serverPlayer)) return InteractionResult.PASS;
        if (ProjectileHistory.tryRecall(serverPlayer)) {
            if (!serverPlayer.isCreative()) {
                stack.hurtAndBreak(1, serverPlayer, hand);
                int cd = ChronoFieldConfig.get().recallRodCooldownTicks;
                if (cd > 0) serverPlayer.getCooldowns().addCooldown(stack, cd);
            } else {
                serverPlayer.getCooldowns().addCooldown(stack, 5);
            }
            return InteractionResult.SUCCESS;
        }

        serverPlayer.sendOverlayMessage(Component.translatable("message.chronofield.recall_no_projectile"));
        return InteractionResult.PASS;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay,
                                Consumer<Component> tooltipAdder, TooltipFlag flag) {
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.recall_rod.desc1").withStyle(ChatFormatting.LIGHT_PURPLE));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.recall_rod.desc2").withStyle(ChatFormatting.GRAY));
    }
}
