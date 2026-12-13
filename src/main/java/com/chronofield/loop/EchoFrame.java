package com.chronofield.loop;

import net.minecraft.core.BlockPos;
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
        @Nullable BlockPos interactedBlock
) {}
