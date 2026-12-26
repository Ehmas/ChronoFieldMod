package com.chronofield.core;

import com.chronofield.mixin.AbstractArrowAccessor;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Phase-Shift Boundary Physics:
 * Tracks momentum-bearing entities (arrows, fireballs, ender pearls, falling sand, primed TNT, items)
 * as they cross into or out of ChronoFields.
 * - Entering Stasis (0.0x): snapshots original velocity & noGravity flag, zeros network velocity and
 *   disables gravity so neither server nor client ever suffers gravity rubber-banding!
 * - While frozen in Stasis: an exempt player can redirect a frozen projectile with Phase Caliper,
 *   updating its stored release momentum cleanly.
 * - Leaving Stasis or exiting a slowed field: restores the exact stored momentum and gravity state!
 */
public final class PhaseShiftPhysics {
    public static final int MAX_KINETIC_CHARGES = 5;
    private static final double MAX_KINETIC_SPEED = 5.5;

    private static final class MomentumState {
        Vec3 storedVelocity;
        double baseSpeed;
        double baseArrowDamage;
        int kineticCharges;
        boolean originalNoGravity;
        double lastAppliedScale;
        boolean frozenInStasis;
        boolean isProjectile;
        int ticksSinceSeen;

        MomentumState(Vec3 storedVelocity, boolean originalNoGravity, double lastAppliedScale, boolean frozenInStasis, Entity entity) {
            this.storedVelocity = storedVelocity;
            this.baseSpeed = Math.max(0.8, storedVelocity.length());
            this.baseArrowDamage = entity instanceof AbstractArrow arrow
                    ? Math.max(2.0, ((AbstractArrowAccessor) arrow).chronofield$getBaseDamage())
                    : 2.0;
            this.kineticCharges = 0;
            this.originalNoGravity = originalNoGravity;
            this.lastAppliedScale = lastAppliedScale;
            this.frozenInStasis = frozenInStasis;
            this.isProjectile = entity instanceof Projectile;
            this.ticksSinceSeen = 0;
        }
    }

    private final Map<UUID, MomentumState> tracked = new HashMap<>();
    private int frozenProjectileCount = 0;

    public boolean hasAnyFrozenProjectiles() {
        return frozenProjectileCount > 0;
    }

    private void recomputeFrozenProjectileCount() {
        int count = 0;
        for (MomentumState s : tracked.values()) {
            if (s.frozenInStasis && s.isProjectile) count++;
        }
        frozenProjectileCount = count;
    }

    public static boolean isMomentumSubject(Entity entity) {
        return entity instanceof Projectile
                || entity instanceof FallingBlockEntity
                || entity instanceof PrimedTnt
                || entity instanceof ItemEntity;
    }

    /**
     * Called before an entity ticks on the server to enforce smooth boundary speed transitions
     * and rock-solid zero-rubber-band Stasis freezing.
     */
    public void updateBoundaryState(Entity entity, double effectiveScale, boolean inAnyField) {
        if (!isMomentumSubject(entity)) return;

        UUID id = entity.getUUID();
        MomentumState state = tracked.get(id);

        if (inAnyField) {
            boolean isStasisNow = effectiveScale == 0.0;
            if (state == null) {
                Vec3 originalVel = entity.getDeltaMovement();
                boolean origNoGrav = entity.isNoGravity();
                state = new MomentumState(originalVel, origNoGrav, effectiveScale, isStasisNow, entity);
                tracked.put(id, state);
                if (isStasisNow) {
                    applyStasisLock(entity);
                    recomputeFrozenProjectileCount();
                }
            } else {
                state.ticksSinceSeen = 0;
                if (state.frozenInStasis && !isStasisNow) {
                    // Transitioning OUT of Stasis -> restore exact stored (or kinetically boosted) momentum and gravity!
                    state.frozenInStasis = false;
                    releaseMomentum(entity, state, effectiveScale > 0.0);
                    recomputeFrozenProjectileCount();
                } else if (!state.frozenInStasis && isStasisNow) {
                    // Transitioning INTO Stasis -> snapshot momentum and lock velocity to ZERO!
                    state.storedVelocity = entity.getDeltaMovement();
                    state.baseSpeed = Math.max(0.8, state.storedVelocity.length());
                    state.kineticCharges = 0;
                    state.originalNoGravity = entity.isNoGravity();
                    state.frozenInStasis = true;
                    applyStasisLock(entity);
                    recomputeFrozenProjectileCount();
                } else if (isStasisNow) {
                    // Keep velocity pinned to ZERO while frozen so no drift packet can ever be sent
                    if (entity.getDeltaMovement().lengthSqr() > 1e-8) {
                        entity.setDeltaMovement(Vec3.ZERO);
                    }
                    if (!entity.isNoGravity()) {
                        entity.setNoGravity(true);
                    }
                } else if (effectiveScale > 0.0) {
                    // Moving normally inside Dilation: keep stored velocity synced
                    state.storedVelocity = entity.getDeltaMovement();
                }
                state.lastAppliedScale = effectiveScale;
            }
        } else if (state != null) {
            // Entity exited ChronoField back into normal 1.0x world!
            if (state.frozenInStasis) {
                releaseMomentum(entity, state, true);
            } else if (state.lastAppliedScale < 1.0
                    && state.storedVelocity.lengthSqr() > 1e-6
                    && entity.getDeltaMovement().lengthSqr() > 1e-6) {
                entity.setDeltaMovement(state.storedVelocity);
                entity.needsSync = true;
                entity.syncVelocity = true;
            }
            tracked.remove(id);
            recomputeFrozenProjectileCount();
        }
    }

    private static void releaseMomentum(Entity entity, MomentumState state, boolean applyVelocity) {
        entity.setNoGravity(state.originalNoGravity);
        if (applyVelocity) {
            entity.setDeltaMovement(state.storedVelocity);
            entity.needsSync = true;
            entity.syncVelocity = true;
            if (state.kineticCharges > 0 && entity.level() instanceof ServerLevel serverLevel) {
                serverLevel.sendParticles(
                        ParticleTypes.CRIT,
                        entity.getX(), entity.getY(), entity.getZ(),
                        6 + state.kineticCharges * 3, 0.15, 0.15, 0.15, 0.12
                );
                serverLevel.playSound(null, entity.getX(), entity.getY(), entity.getZ(),
                        SoundEvents.FIREWORK_ROCKET_LAUNCH, SoundSource.NEUTRAL,
                        0.55f + 0.08f * state.kineticCharges, 1.1f + 0.12f * state.kineticCharges);
            }
        }
        state.kineticCharges = 0;
    }

    private static void applyStasisLock(Entity entity) {
        entity.setNoGravity(true);
        entity.setDeltaMovement(Vec3.ZERO);
        entity.setOldPosAndRot();
        entity.needsSync = true;
    }

    /**
     * Allows an exempt player to redirect a frozen projectile/entity inside Stasis.
     * Keeps the entity visually locked in place while aiming it along the new release trajectory.
     */
    public void redirectFrozenEntity(Entity entity, Vec3 newDirection, double fallbackSpeed) {
        MomentumState state = tracked.get(entity.getUUID());
        double speed = state != null && state.storedVelocity.length() > 0.05
                ? state.storedVelocity.length()
                : fallbackSpeed;
        aimFrozenEntity(entity, newDirection, speed);
    }

    /** Like {@link #redirectFrozenEntity}, but the entity leaves at exactly {@code speed}. */
    public void aimFrozenEntity(Entity entity, Vec3 direction, double speed) {
        Vec3 updated = direction.normalize().scale(speed);
        MomentumState state = tracked.get(entity.getUUID());
        if (state != null) {
            state.storedVelocity = updated;
        } else {
            tracked.put(entity.getUUID(), new MomentumState(updated, entity.isNoGravity(), 0.0, true, entity));
            recomputeFrozenProjectileCount();
        }
        orientEntityToVelocity(entity, updated);
    }

    /**
     * Projectile-only Kinetic Storage (BotW Stasis mechanic):
     * Punching/hitting a frozen projectile accumulates speed & damage (up to 5 charges) and aims it
     * along the strike direction; all stored energy unleashes the moment Stasis ends!
     * Strictly applies ONLY to Projectiles (never mobs).
     */
    public int chargeFrozenProjectile(
            ServerLevel level,
            Projectile projectile,
            Vec3 strikeDirection,
            @Nullable ServerPlayer striker
    ) {
        if (strikeDirection.lengthSqr() < 1e-6) return 0;
        UUID id = projectile.getUUID();
        MomentumState state = tracked.get(id);
        if (state == null) {
            state = new MomentumState(strikeDirection.normalize().scale(1.6), projectile.isNoGravity(), 0.0, true, projectile);
            tracked.put(id, state);
            applyStasisLock(projectile);
            recomputeFrozenProjectileCount();
        }

        if (state.kineticCharges < MAX_KINETIC_CHARGES) {
            state.kineticCharges++;
        }
        double multiplier = 1.0 + 0.45 * state.kineticCharges;
        double targetSpeed = Math.min(MAX_KINETIC_SPEED, Math.max(1.2, state.baseSpeed) * multiplier);
        Vec3 updated = strikeDirection.normalize().scale(targetSpeed);
        state.storedVelocity = updated;

        if (projectile instanceof AbstractArrow arrow) {
            arrow.setCritArrow(true);
            arrow.setBaseDamage(Math.min(20.0, state.baseArrowDamage + 1.5 * state.kineticCharges));
        }

        orientEntityToVelocity(projectile, updated);

        // Escalating visual & audio feedback per charge stack
        var particle = state.kineticCharges >= MAX_KINETIC_CHARGES
                ? ParticleTypes.SOUL_FIRE_FLAME
                : (state.kineticCharges >= 3 ? ParticleTypes.FLAME : ParticleTypes.ELECTRIC_SPARK);
        level.sendParticles(particle, projectile.getX(), projectile.getY(), projectile.getZ(),
                6 + state.kineticCharges * 2, 0.15, 0.15, 0.15, 0.05);
        level.playSound(null, projectile.getX(), projectile.getY(), projectile.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS,
                0.85f, 0.75f + 0.22f * state.kineticCharges);

        if (striker != null) {
            striker.sendOverlayMessage(Component.translatable(
                    "message.chronofield.kinetic_charge",
                    state.kineticCharges, MAX_KINETIC_CHARGES, String.format(java.util.Locale.ROOT, "%.1fx", multiplier)
            ));
        }
        return state.kineticCharges;
    }

    /** A frozen entity drops when it is let go, instead of flying on. */
    public void dropHeldMomentum(UUID entityId) {
        MomentumState state = tracked.get(entityId);
        if (state != null) {
            state.storedVelocity = Vec3.ZERO;
            state.kineticCharges = 0;
        }
    }

    private static void orientEntityToVelocity(Entity entity, Vec3 vel) {
        double horizontal = Math.sqrt(vel.x * vel.x + vel.z * vel.z);
        float yRot = (float) (Math.atan2(vel.x, vel.z) * (180.0 / Math.PI));
        float xRot = (float) (Math.atan2(vel.y, horizontal) * (180.0 / Math.PI));
        entity.setYRot(yRot);
        entity.setXRot(xRot);
        entity.yRotO = yRot;
        entity.xRotO = xRot;
        entity.setDeltaMovement(Vec3.ZERO);
        entity.needsSync = true;
    }

    public Vec3 getStoredVelocity(UUID entityId) {
        MomentumState state = tracked.get(entityId);
        return state != null ? state.storedVelocity : Vec3.ZERO;
    }

    /** The motion a frozen entity will get back, or null if it is not frozen. */
    @Nullable
    public HeldMotion heldMotion(UUID entityId) {
        MomentumState state = tracked.get(entityId);
        return state != null && state.frozenInStasis ? new HeldMotion(state.storedVelocity, state.originalNoGravity) : null;
    }

    public boolean isLockedInStasis(UUID entityId) {
        MomentumState state = tracked.get(entityId);
        return state != null && state.frozenInStasis;
    }

    public boolean isTracked(UUID entityId) {
        return tracked.containsKey(entityId);
    }

    public boolean hasTrackedEntities() {
        return !tracked.isEmpty();
    }

    /**
     * Returns the entity's true pre-Stasis noGravity flag so Rewind doesn't mistake
     * PhaseShiftPhysics' temporary Stasis gravity lock for the entity's natural state.
     */
    public boolean getOriginalNoGravity(Entity entity) {
        MomentumState state = tracked.get(entity.getUUID());
        return state != null ? state.originalNoGravity : entity.isNoGravity();
    }

    public void releaseControlToRewind(UUID entityId) {
        if (tracked.remove(entityId) != null) {
            recomputeFrozenProjectileCount();
        }
    }

    public void tickCleanup(net.minecraft.server.level.ServerLevel level) {
        boolean removedAny = false;
        Iterator<Map.Entry<UUID, MomentumState>> it = tracked.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, MomentumState> entry = it.next();
            MomentumState state = entry.getValue();
            state.ticksSinceSeen++;
            if (state.ticksSinceSeen > 2 && (state.ticksSinceSeen % 20 == 0 || state.ticksSinceSeen > 600)
                    && level.getEntity(entry.getKey()) == null) {
                it.remove();
                removedAny = true;
            }
        }
        if (removedAny) {
            recomputeFrozenProjectileCount();
        }
    }

    public void clear() {
        tracked.clear();
        frozenProjectileCount = 0;
    }
}
