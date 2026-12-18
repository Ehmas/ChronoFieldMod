package com.chronofield.core;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.function.Predicate;

/**
 * Water and lava held in Stasis set like glass: whatever comes down onto them from above stands on their
 * surface. Something already in the liquid stays in it and swims, so nothing is ever shut inside.
 * <p>
 * This runs for every block a moving entity touches, so it bails out on a single flag unless a Stasis
 * field is running on that side, and only then looks the block up.
 */
public final class FrozenFluids {
    /** How far into the surface an entity standing on it may be, from rounding. */
    private static final double SURFACE_EPSILON = 1.0E-5;

    /** The client's answer: whether its copy of the fields holds the fluid at this block still. */
    private static volatile Predicate<BlockPos> clientFrozenAt = pos -> false;
    private static volatile boolean clientStasis = false;

    private FrozenFluids() {}

    public static void setClientQuery(Predicate<BlockPos> query) {
        clientFrozenAt = query;
    }

    /** Kept in step with the client's field cache. */
    public static void setClientStasis(boolean stasis) {
        clientStasis = stasis;
    }

    /** The collision shape of {@code state}, plus the fluid's surface if it is frozen and the entity is on top. */
    public static VoxelShape withFrozenSurface(BlockState state, BlockGetter getter, BlockPos pos,
                                               CollisionContext context, VoxelShape shape) {
        FluidState fluid = state.getFluidState();
        if (fluid.isEmpty() || !(context instanceof EntityCollisionContext entityContext) || entityContext.isPlacement()) {
            return shape;
        }
        Entity entity = entityContext.getEntity();
        if (entity == null) return shape;
        Level level = entity.level();
        if (level.isClientSide()) {
            if (!clientStasis) return shape;
            VoxelShape surface = fluid.getShape(getter, pos);
            if (surface.isEmpty() || !context.isAbove(surface, pos, false) || !clientFrozenAt.test(pos)) return shape;
            return shape.isEmpty() ? surface : Shapes.or(shape, surface);
        }
        if (!ChronoFieldManager.anyOperationalStasis()) return shape;
        if (!(level instanceof ServerLevel serverLevel)) return shape;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(serverLevel);
        if (manager == null || !manager.hasOperationalStasis()
                || !manager.getSpatialIndex().hasFieldsInChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return shape;
        }
        VoxelShape surface = fluid.getShape(getter, pos);
        if (surface.isEmpty() || !context.isAbove(surface, pos, false)) return shape;
        ChronoFieldManager.ResolvedFieldState resolved = manager.resolveAtBlock(pos);
        if (resolved.primaryField() == null || resolved.effectiveScale() > 0.0 || resolved.effectiveMode() == TimeMode.REWIND) {
            return shape;
        }
        return shape.isEmpty() ? surface : Shapes.or(shape, surface);
    }

    /**
     * Whether an entity that touches this fluid on its way from {@code from} to {@code to} only rests on its
     * frozen surface, and so is not in it. Called only when vanilla found the touch.
     */
    public static boolean staysOnSurface(Entity entity, FluidState fluid, BlockPos pos, Vec3 from, Vec3 to) {
        Level level = entity.level();
        if (level.isClientSide() ? !clientStasis : !ChronoFieldManager.anyOperationalStasis()) return false;
        double surface = pos.getY() + fluid.getHeight(level, pos);
        return Math.min(from.y, to.y) >= surface - SURFACE_EPSILON && isFrozenAt(level, pos);
    }

    /** Whether the fluid at this block is held by a Stasis field. */
    public static boolean isFrozenAt(Level level, BlockPos pos) {
        if (level.isClientSide()) return clientStasis && clientFrozenAt.test(pos);
        if (!(level instanceof ServerLevel serverLevel)) return false;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(serverLevel);
        if (manager == null || !manager.hasOperationalStasis()) return false;
        ChronoFieldManager.ResolvedFieldState resolved = manager.resolveAtBlock(pos);
        return resolved.primaryField() != null && resolved.effectiveScale() <= 0.0
                && resolved.effectiveMode() != TimeMode.REWIND;
    }
}
