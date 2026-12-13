package com.chronofield.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Stops fast movers at the edge of a Stasis field. Fields are checked at the start of a tick, so an arrow
 * flying three blocks per tick would otherwise freeze up to three blocks past the boundary.
 *
 * <p>The entity makes its normal move first (hit detection and damage see its real speed) and is then put
 * back to the point where that move crossed into the field.
 */
public final class StasisEdge {
    /** Slower movers end up close enough to the edge without help. */
    private static final double MIN_SPEED = 0.5;
    /** How far inside the boundary they stop, so the next tick sees them in the field. */
    private static final double DEPTH = 0.1;
    /** Gravity may bend a move this much; anything further off means the entity hit something. */
    private static final double TOLERANCE = 0.25;

    /** Where the fields come from differs between server and client. */
    @FunctionalInterface
    public interface Fields {
        /** Fraction of {@code move} after which {@code entity} has to stop, or 1 if nothing stops it. */
        double stopFraction(Entity entity, Vec3 from, Vec3 move);
    }

    /** An entity's state before its move. */
    public record Flight(Vec3 start, Vec3 velocity) {}

    private StasisEdge() {}

    @Nullable
    public static Flight watch(Entity entity) {
        Vec3 velocity = entity.getDeltaMovement();
        if (velocity.lengthSqr() < MIN_SPEED * MIN_SPEED || !PhaseShiftPhysics.isMomentumSubject(entity)) return null;
        return new Flight(entity.position(), velocity);
    }

    /** Computes the position on the field's edge if the entity's last move crossed one, or null. */
    @Nullable
    public static Vec3 stopPosition(Entity entity, Flight flight, Fields fields) {
        if (entity.isRemoved()) return null;
        Vec3 move = entity.position().subtract(flight.start());
        if (move.distanceToSqr(flight.velocity()) > TOLERANCE * TOLERANCE) return null;
        Vec3 from = flight.start().add(0.0, entity.getBbHeight() * 0.5, 0.0);
        double fraction = fields.stopFraction(entity, from, move);
        if (fraction >= 1.0) return null;
        return flight.start().add(move.scale(fraction));
    }

    /** Puts the entity on the field's edge if its last move went past one. */
    public static boolean stop(Entity entity, Flight flight, Fields fields) {
        Vec3 stopPos = stopPosition(entity, flight, fields);
        if (stopPos == null) return false;
        entity.setPos(stopPos);
        return true;
    }

    /**
     * Fraction of {@code move}, starting at {@code from}, that ends just inside the field.
     * Returns 1 if the move never enters it, starts inside it, or already ends close to its edge.
     */
    public static double stopFraction(FieldShape shape, Vec3 center, double radius, AABB box, Vec3 from, Vec3 move) {
        double enter;
        double exit;
        if (shape == FieldShape.SPHERE) {
            Vec3 offset = from.subtract(center);
            double a = move.lengthSqr();
            double b = 2.0 * offset.dot(move);
            double c = offset.lengthSqr() - radius * radius;
            double discriminant = b * b - 4.0 * a * c;
            if (c <= 0.0 || a < 1.0e-12 || discriminant <= 0.0) return 1.0;
            enter = (-b - Math.sqrt(discriminant)) / (2.0 * a);
            exit = (-b + Math.sqrt(discriminant)) / (2.0 * a);
        } else {
            if (box.contains(from)) return 1.0;
            double[] span = {Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY};
            if (!clip(span, from.x, move.x, box.minX, box.maxX)
                    || !clip(span, from.y, move.y, box.minY, box.maxY)
                    || !clip(span, from.z, move.z, box.minZ, box.maxZ)) {
                return 1.0;
            }
            enter = span[0];
            exit = span[1];
        }
        if (enter < 0.0 || enter >= 1.0 || exit <= enter) return 1.0;
        return Math.min(1.0, enter + Math.min(DEPTH / move.length(), (exit - enter) * 0.5));
    }

    /** Narrows {@code span} to the part of the move between two parallel faces of a box. */
    private static boolean clip(double[] span, double from, double move, double min, double max) {
        if (Math.abs(move) < 1.0e-9) return from >= min && from < max;
        double a = (min - from) / move;
        double b = (max - from) / move;
        span[0] = Math.max(span[0], Math.min(a, b));
        span[1] = Math.min(span[1], Math.max(a, b));
        return span[0] < span[1];
    }
}
