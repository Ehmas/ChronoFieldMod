package com.chronofield.item;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.watch.PocketWatchRewinder;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;

import java.util.List;
import java.util.function.Consumer;

/**
 * Death Insurance: while held in either hand, a fatal blow rewinds the last 10 seconds instead.
 */
public class DeathInsuranceItem extends Item {
    public static final int COOLDOWN_TICKS = 6000; // 5 minutes

    public DeathInsuranceItem(Properties properties) {
        super(properties);
    }

    /** Returns true if the death was cancelled. */
    public static boolean trySave(ServerPlayer player, DamageSource source) {
        if (source.is(DamageTypes.GENERIC_KILL)) return false; // /kill means it
        for (InteractionHand hand : InteractionHand.values()) {
            ItemStack stack = player.getItemInHand(hand);
            if (!(stack.getItem() instanceof DeathInsuranceItem) || player.getCooldowns().isOnCooldown(stack)) continue;

            PocketWatchRewinder.Result result = PocketWatchRewinder.startFromDeath(player);
            if (result == PocketWatchRewinder.Result.NO_HISTORY) return false;

            player.setHealth(1.0f);
            player.clearFire();
            List<MobEffectInstance> effects = List.copyOf(player.getActiveEffects());
            for (MobEffectInstance effect : effects) {
                if (effect.getEffect().value().getCategory() == MobEffectCategory.HARMFUL) {
                    player.removeEffect(effect.getEffect());
                }
            }
            if (result == PocketWatchRewinder.Result.STARTED) {
                int cooldown = Math.max(0, ChronoFieldConfig.get().deathInsuranceCooldownTicks);
                if (!player.isCreative() && cooldown > 0) {
                    player.getCooldowns().addCooldown(stack, cooldown);
                }
                player.sendOverlayMessage(Component.translatable("message.chronofield.insurance_triggered"));
            }
            return true;
        }
        return false;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay, Consumer<Component> tooltipAdder, TooltipFlag flag) {
        int cdSecs = Math.max(0, ChronoFieldConfig.get().deathInsuranceCooldownTicks) / 20;
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.death_insurance.desc1").withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.death_insurance.desc2", cdSecs).withStyle(ChatFormatting.GRAY));
    }
}
