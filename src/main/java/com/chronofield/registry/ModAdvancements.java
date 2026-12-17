package com.chronofield.registry;

import com.chronofield.ChronoFieldMod;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/** Advancements no vanilla trigger can see: each has one "minecraft:impossible" criterion named "done". */
public final class ModAdvancements {
    public static final String FROZEN_EXPLOSION = "frozen_explosion";
    public static final String GUARD_THROW = "guard_throw";
    public static final String DELAY_VOLLEY = "delay_volley";
    public static final String PARADOX = "paradox";
    public static final String PARADOX_LIGHTNING = "paradox_lightning";
    public static final String REWIND_ARROW = "rewind_arrow";
    public static final String TIME_DEBT = "time_debt";
    public static final String MARKED_VOLLEY = "marked_volley";
    public static final String PARADOX_TWIN = "paradox_twin";

    private static final double WITNESS_RANGE_SQR = 24.0 * 24.0;

    private ModAdvancements() {}

    public static void award(ServerPlayer player, String name) {
        AdvancementHolder holder = player.level().getServer().getAdvancements()
                .get(Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, name));
        if (holder != null) player.getAdvancements().award(holder, "done");
    }

    /** Awards every player who saw it happen. */
    public static void awardNear(ServerLevel level, Vec3 at, String name) {
        for (ServerPlayer player : level.players()) {
            if (!player.isSpectator() && player.distanceToSqr(at) <= WITNESS_RANGE_SQR) award(player, name);
        }
    }
}
