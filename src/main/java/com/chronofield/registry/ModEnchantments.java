package com.chronofield.registry;

import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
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
}
