package com.chronofield.item;

import com.chronofield.entity.ChronoOrbEntity;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.Level;

import java.util.function.Consumer;

/**
 * Chrono Orb:
 * Throwable pocket temporal field (zero background overhead when not thrown!):
 * - Right-Click: throws a ChronoOrbEntity that opens a short-lived Stasis (0.0x, 6s),
 *   Slow-Motion (0.15x, 8s), or Accelerate (2.5x, 8s) sphere at the impact point, exempting the thrower.
 * - Sneak + Right-Click: cycles STASIS -> SLOW-MO -> ACCELERATE.
 */
public class ChronoOrbItem extends Item implements net.minecraft.world.item.ProjectileItem {
    public static final String KEY_ORB_MODE = "OrbMode";
    public static final String MODE_STASIS = "stasis";
    public static final String MODE_SLOW = "slow";
    public static final String MODE_ACCELERATE = "accelerate";

    public static final double STASIS_RADIUS = 4.5;
    public static final int STASIS_DURATION_TICKS = 120; // 6s

    public static final double SLOW_RADIUS = 5.0;
    public static final double SLOW_SCALE = 0.15;
    public static final int SLOW_DURATION_TICKS = 160; // 8s

    public static final double ACCELERATE_RADIUS = 5.0;
    public static final double ACCELERATE_SCALE = 2.5;
    public static final int ACCELERATE_DURATION_TICKS = 160; // 8s

    public enum OrbMode {
        STASIS(MODE_STASIS, "message.chronofield.orb_mode_stasis", ChatFormatting.WHITE, 1.4f, 1.35f),
        SLOW(MODE_SLOW, "message.chronofield.orb_mode_slow", ChatFormatting.AQUA, 0.9f, 0.95f),
        ACCELERATE(MODE_ACCELERATE, "message.chronofield.orb_mode_accelerate", ChatFormatting.GOLD, 1.75f, 1.55f);

        private final String serializedName;
        private final String messageKey;
        private final ChatFormatting color;
        private final float togglePitch;
        private final float throwPitch;

        OrbMode(String serializedName, String messageKey, ChatFormatting color, float togglePitch, float throwPitch) {
            this.serializedName = serializedName;
            this.messageKey = messageKey;
            this.color = color;
            this.togglePitch = togglePitch;
            this.throwPitch = throwPitch;
        }

        public String getSerializedName() {
            return serializedName;
        }

        public String getMessageKey() {
            return messageKey;
        }

        public ChatFormatting getColor() {
            return color;
        }

        public float getTogglePitch() {
            return togglePitch;
        }

        public float getThrowPitch() {
            return throwPitch;
        }

        public OrbMode next() {
            OrbMode[] values = values();
            return values[(this.ordinal() + 1) % values.length];
        }

        public static OrbMode byName(String name) {
            if (MODE_SLOW.equals(name)) return SLOW;
            if (MODE_ACCELERATE.equals(name)) return ACCELERATE;
            return STASIS;
        }
    }

    public ChronoOrbItem(Properties properties) {
        super(properties);
    }

    public static OrbMode getOrbMode(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return OrbMode.STASIS;
        return OrbMode.byName(data.copyTag().getStringOr(KEY_ORB_MODE, MODE_STASIS));
    }

    public static void setOrbMode(ItemStack stack, OrbMode mode) {
        OrbMode resolved = mode != null ? mode : OrbMode.STASIS;
        CustomData existing = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        CompoundTag tag = existing.copyTag();
        tag.putString(KEY_ORB_MODE, resolved.getSerializedName());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    public static boolean isStasisMode(ItemStack stack) {
        return getOrbMode(stack) == OrbMode.STASIS;
    }

    public static void setStasisMode(ItemStack stack, boolean stasis) {
        setOrbMode(stack, stasis ? OrbMode.STASIS : OrbMode.SLOW);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);

        // Sneak + Right-Click cycles STASIS -> SLOW-MO -> ACCELERATE
        if (player.isShiftKeyDown()) {
            if (!level.isClientSide()) {
                OrbMode next = getOrbMode(stack).next();
                setOrbMode(stack, next);
                level.playSound(null, player.getX(), player.getY(), player.getZ(),
                        SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.PLAYERS, 0.5f, next.getTogglePitch());
                player.sendOverlayMessage(Component.translatable(next.getMessageKey()));
            }
            return InteractionResult.SUCCESS;
        }

        OrbMode mode = getOrbMode(stack);
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.ENDER_PEARL_THROW, SoundSource.NEUTRAL, 0.6f, mode.getThrowPitch());

        if (level instanceof ServerLevel serverLevel) {
            ChronoOrbEntity orb = new ChronoOrbEntity(serverLevel, player, stack.copyWithCount(1), mode);
            orb.shootFromRotation(player, player.getXRot(), player.getYRot(), 0.0f, 1.45f, 0.8f);
            serverLevel.addFreshEntity(orb);
        }

        player.awardStat(Stats.ITEM_USED.get(this));
        if (!player.isCreative()) {
            player.getCooldowns().addCooldown(stack, 20);
            stack.consume(1, player);
        }
        return InteractionResult.SUCCESS;
    }

    /** Dispensers throw orbs too: the bubble then exempts nobody. */
    @Override
    public net.minecraft.world.entity.projectile.Projectile asProjectile(Level level, net.minecraft.core.Position pos,
                                                                        ItemStack stack, net.minecraft.core.Direction direction) {
        return new ChronoOrbEntity(level, pos.x(), pos.y(), pos.z(), stack.copyWithCount(1), getOrbMode(stack));
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay, Consumer<Component> tooltipAdder, TooltipFlag flag) {
        OrbMode mode = getOrbMode(stack);
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.chrono_orb.desc1").withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.chrono_orb.desc2").withStyle(ChatFormatting.GRAY));
        tooltipAdder.accept(Component.translatable(mode.getMessageKey()).withStyle(mode.getColor()));
    }
}
