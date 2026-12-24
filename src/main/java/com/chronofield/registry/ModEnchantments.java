package com.chronofield.registry;

import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import org.jetbrains.annotations.Nullable;

/** The mod's enchantments. They are data-driven: what they do lives in code that checks {@link #has}. */
public final class ModEnchantments {
    /** Shields: a blocked projectile freezes in front of the player instead of bouncing off. */
    public static final ResourceKey<Enchantment> CHRONO_GUARD = key("chrono_guard");
    /** Bows and crossbows: arrows wait in the air until released. */
    public static final ResourceKey<Enchantment> DELAY = key("delay");
    /** Melee weapons and tridents: a hit lands a second time a second later. */
    public static final ResourceKey<Enchantment> PARADOX = key("paradox");
    /** Melee weapons: hits on a creature held in Stasis are kept and land together when its time runs again. */
    public static final ResourceKey<Enchantment> TIME_DEBT = key("time_debt");
    /** Armor (and animal body armor): protects the wearer from temporal fields, Chrono Orbs, Rewind, Time Debt, Paradox echoes, and temporal arrows. */
    public static final ResourceKey<Enchantment> TEMPORAL_WARD = key("temporal_ward");
    /** Melee weapons: siphons speed from the target (and its projectiles) into the attacker for 2 seconds. */
    public static final ResourceKey<Enchantment> TIME_SIPHON = key("time_siphon");
    /** Boots: mid-air jump summons a time-affected Echo Platform beneath the wearer. */
    public static final ResourceKey<Enchantment> ECHO_STEP = key("echo_step");
    /** Chestplate: splits sudden damage so half arrives immediately and half drains over 4 seconds. */
    public static final ResourceKey<Enchantment> TIME_BUFFER = key("time_buffer");

    private static final EquipmentSlot[] WARD_SLOTS = {
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.BODY
    };

    private ModEnchantments() {}

    private static ResourceKey<Enchantment> key(String path) {
        return ResourceKey.create(Registries.ENCHANTMENT, ModRegistry.id(path));
    }

    public static boolean has(@Nullable ItemStack stack, ResourceKey<Enchantment> enchantment) {
        if (stack == null || stack.isEmpty()) return false;
        ItemEnchantments enchantments = stack.get(DataComponents.ENCHANTMENTS);
        if (enchantments == null || enchantments.isEmpty()) return false;
        for (Holder<Enchantment> holder : enchantments.keySet()) {
            if (holder.is(enchantment)) return true;
        }
        return false;
    }

    /** True if this living entity wears any armor piece (or animal body armor) enchanted with Temporal Ward. */
    public static boolean hasTemporalWard(@Nullable Entity entity) {
        if (!(entity instanceof LivingEntity living)) return false;
        for (int i = 0; i < WARD_SLOTS.length; i++) {
            if (has(living.getItemBySlot(WARD_SLOTS[i]), TEMPORAL_WARD)) {
                return true;
            }
        }
        return false;
    }

    /** True if this living entity is protected by either Temporal Ward armor or the Temporal Immunity potion effect. */
    public static boolean hasTemporalProtection(@Nullable Entity entity) {
        if (!(entity instanceof LivingEntity living)) return false;
        if (ModRegistry.TEMPORAL_IMMUNITY_EFFECT != null && living.hasEffect(ModRegistry.TEMPORAL_IMMUNITY_EFFECT)) {
            return true;
        }
        return hasTemporalWard(living);
    }
}
