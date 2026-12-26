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
            double tMin = Double.NEGATIVE_INFINITY;
            double tMax = Double.POSITIVE_INFINITY;
            if (Math.abs(move.x) < 1.0e-9) {
                if (from.x < box.minX || from.x >= box.maxX) return 1.0;
            } else {
                double a = (box.minX - from.x) / move.x;
                double b = (box.maxX - from.x) / move.x;
                tMin = Math.max(tMin, Math.min(a, b));
                tMax = Math.min(tMax, Math.max(a, b));
                if (tMin >= tMax) return 1.0;
            }
            if (Math.abs(move.y) < 1.0e-9) {
                if (from.y < box.minY || from.y >= box.maxY) return 1.0;
            } else {
                double a = (box.minY - from.y) / move.y;
                double b = (box.maxY - from.y) / move.y;
                tMin = Math.max(tMin, Math.min(a, b));
                tMax = Math.min(tMax, Math.max(a, b));
                if (tMin >= tMax) return 1.0;
            }
            if (Math.abs(move.z) < 1.0e-9) {
                if (from.z < box.minZ || from.z >= box.maxZ) return 1.0;
            } else {
                double a = (box.minZ - from.z) / move.z;
                double b = (box.maxZ - from.z) / move.z;
                tMin = Math.max(tMin, Math.min(a, b));
                tMax = Math.min(tMax, Math.max(a, b));
                if (tMin >= tMax) return 1.0;
            }
            enter = tMin;
            exit = tMax;
        }
        if (enter < 0.0 || enter >= 1.0 || exit <= enter) return 1.0;
        return Math.min(1.0, enter + Math.min(DEPTH / move.length(), (exit - enter) * 0.5));
    }
}
