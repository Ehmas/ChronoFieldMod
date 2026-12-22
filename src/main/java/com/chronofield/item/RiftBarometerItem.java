package com.chronofield.item;

import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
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
 * Rift Barometer: passive read-only forecast instrument.
 * When held in either hand while standing inside a Chrono Anchor field, displays a top-left HUD
 * estimating the probability and average time until a Temporal Rift opens in that Anchor's field.
 * Does not modify any Rift randomness.
 */
public class RiftBarometerItem extends Item {
    public RiftBarometerItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (level.isClientSide()) return InteractionResult.PASS;
        ServerLevel serverLevel = (ServerLevel) level;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(serverLevel);
        boolean insideAnchor = false;
        if (manager != null && manager.hasAnyFields()) {
            double x = player.getX();
            double y = player.getY() + player.getBbHeight() * 0.5;
            double z = player.getZ();
            var candidates = manager.getSpatialIndex().getFieldsAtChunkOf(x, z);
            if (candidates != null) {
                for (int i = 0; i < candidates.size(); i++) {
                    ChronoField field = candidates.get(i);
                    if (field.getAnchorPos() != null && field.contains(x, y, z)) {
                        insideAnchor = true;
                        break;
                    }
                }
            }
        }
        if (!insideAnchor) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.barometer_no_anchor"));
            return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay,
                                Consumer<Component> tooltipAdder, TooltipFlag flag) {
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.rift_barometer.desc1").withStyle(ChatFormatting.LIGHT_PURPLE));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.rift_barometer.desc2").withStyle(ChatFormatting.GRAY));
    }
}
