package com.chronofield.item;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.watch.BlockHistoryLog;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.context.UseOnContext;

import java.util.List;
import java.util.function.Consumer;

/**
 * Chrono Lens: right-click a block (or the empty space where one was) to see what happened there lately:
 * who broke it, who placed it, or whether an explosion took it.
 */
public class ChronoLensItem extends Item {
    public ChronoLensItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        if (!(context.getLevel() instanceof ServerLevel level)) return InteractionResult.SUCCESS;
        Player player = context.getPlayer();
        if (player == null) return InteractionResult.PASS;
        // Sneaking looks at the space in front of the face: where a broken block used to be
        BlockPos pos = player.isShiftKeyDown()
                ? context.getClickedPos().relative(context.getClickedFace())
                : context.getClickedPos();
        show(level, player, pos);
        // Holding the button down would otherwise print the same history five times a second
        player.getCooldowns().addCooldown(context.getItemInHand(), 10);
        return InteractionResult.SUCCESS;
    }

    public static void show(ServerLevel level, Player player, BlockPos pos) {
        List<BlockHistoryLog.Entry> history = BlockHistoryLog.history(level, pos);
        long now = level.getGameTime();
        player.sendSystemMessage(Component.translatable("message.chronofield.lens_header",
                pos.getX(), pos.getY(), pos.getZ()).withStyle(ChatFormatting.AQUA));
        if (history.isEmpty()) {
            player.sendSystemMessage(Component.translatable("message.chronofield.lens_empty").withStyle(ChatFormatting.GRAY));
        }
        for (BlockHistoryLog.Entry entry : history) {
            long seconds = Math.max(0, (now - entry.gameTime()) / 20);
            Component block = entry.block().getName();
            MutableComponent line = switch (entry.kind()) {
                case BROKEN -> Component.translatable("message.chronofield.lens_broken", ago(seconds), actor(entry), block);
                case PLACED -> Component.translatable("message.chronofield.lens_placed", ago(seconds), actor(entry), block);
                case EXPLODED -> Component.translatable("message.chronofield.lens_exploded", ago(seconds), block);
            };
            player.sendSystemMessage(line.withStyle(ChatFormatting.GRAY));
        }
        ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
        var state = mgr != null ? mgr.resolveAtBlock(pos) : ChronoFieldManager.ResolvedFieldState.NORMAL;
        if (state.primaryField() != null) {
            player.sendSystemMessage(Component.translatable("message.chronofield.lens_field",
                    state.primaryField().getId(), state.effectiveMode().name(),
                    String.format(java.util.Locale.ROOT, "%.2fx", state.effectiveScale())).withStyle(ChatFormatting.DARK_AQUA));
        }
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.SPYGLASS_USE, SoundSource.PLAYERS, 0.8f, 1.2f);
    }

    private static Component ago(long seconds) {
        if (seconds < 60) return Component.translatable("message.chronofield.lens_seconds", seconds);
        if (seconds < 3600) return Component.translatable("message.chronofield.lens_minutes", seconds / 60);
        return Component.translatable("message.chronofield.lens_hours", seconds / 3600);
    }

    private static Component actor(BlockHistoryLog.Entry entry) {
        return entry.actor() != null ? Component.literal(entry.actor())
                : Component.translatable("message.chronofield.lens_someone");
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay,
                                Consumer<Component> tooltipAdder, TooltipFlag flag) {
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.chrono_lens.desc1").withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.chrono_lens.desc2").withStyle(ChatFormatting.GRAY));
    }
}
