package com.chronofield.loop;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

/**
 * Single tick snapshot of a recorded player's state for Chrono-Echo Loop replay.
 */
public record EchoFrame(
        double x,
        double y,
        double z,
        float yRot,
        float xRot,
        boolean sneaking,
        boolean sprinting,
        boolean swinging,
        @Nullable BlockPos interactedBlock,
        Item heldItem
) {
    public EchoFrame(
            double x, double y, double z,
            float yRot, float xRot,
            boolean sneaking, boolean sprinting, boolean swinging,
            @Nullable BlockPos interactedBlock
    ) {
        this(x, y, z, yRot, xRot, sneaking, sprinting, swinging, interactedBlock, Items.AIR);
    }

    public EchoFrame withHeldItem(Item item) {
        return new EchoFrame(x, y, z, yRot, xRot, sneaking, sprinting, swinging, interactedBlock, item != null ? item : Items.AIR);
    }
}
