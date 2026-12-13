package com.chronofield.core;

import net.minecraft.world.phys.Vec3;

/** What an entity held still by a field really has, so that the save does not keep the frozen state. */
public record HeldMotion(Vec3 velocity, boolean noGravity) {}
