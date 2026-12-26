package com.chronofield.client.mixin;

import com.chronofield.client.ClientFieldCache;
import com.chronofield.client.ClientParticleRewind;
import com.chronofield.client.GateIllusions;
import com.chronofield.core.StasisEdge;
import com.chronofield.mixin.LivingEntityAccessor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mirrors TemporalTickScheduler on ClientLevel#tickNonPassenger:
 * - STASIS: hard-freezes physics, interpolation, velocity, and oldPos (zero rubber-banding).
 * - REWIND: smoothly steps backward interpolation, updates LivingEntity walkAnimation/bodyRot/headRot
 *   and tickCount so mobs walk & flap smoothly instead of sliding stiffly, while preserving xo/yo/zo
 *   from ClientPacketListenerMixin for non-interpolating projectiles/items/TNT!
 * - DILATION < 1.0x: skips intermediate ticks while preserving xo/yo/zo for continuous slow-motion.
 * - DILATION > 1.0x:
 *   * Server-interpolated entities (Mobs / LivingEntities / Boats / Minecarts using Stepped/LinearInterpolationHandler)
 *     run ONCE per real client tick so their InterpolationHandler plays back the server's accelerated PositionPath
 *     at full 60/144+ FPS smoothness without exhausting steps in 1 tick or teleporting between packets!
 *   * Client-simulated entities (Arrows / Projectiles / Items / TNT / FallingBlocks using NO_OP interpolation)
 *     run extra ticks in lockstep with the server AND preserve pre-burst (xo, yo, zo, yRotO, xRotO) so rendering
 *     interpolates continuously across the full 2x..4x displacement with zero tick-skipping teleportation!
 */
@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
    @Unique
    private record BurstStartPose(Vec3 pos, float yRot, float xRot) {}

    @Unique
    private static final ThreadLocal<Boolean> CHRONOFIELD$IN_EXTRA_CLIENT_TICK = ThreadLocal.withInitial(() -> false);
    @Unique
    private static final ThreadLocal<Integer> CHRONOFIELD$PENDING_EXTRA_CLIENT_TICKS = ThreadLocal.withInitial(() -> 0);
    @Unique
    private static final ThreadLocal<BurstStartPose> CHRONOFIELD$BURST_START_POSE = new ThreadLocal<>();

    @Unique
    private static final ThreadLocal<StasisEdge.Flight> CHRONOFIELD$FLIGHT = new ThreadLocal<>();

    @Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
    private void chronofield$onClientTickNonPassengerHead(Entity entity, CallbackInfo ci) {
        if (CHRONOFIELD$IN_EXTRA_CLIENT_TICK.get()) {
            CHRONOFIELD$PENDING_EXTRA_CLIENT_TICKS.set(0);
            CHRONOFIELD$FLIGHT.remove();
            return;
        }
        if (!ClientFieldCache.hasAnyActiveEffect()) {
            CHRONOFIELD$PENDING_EXTRA_CLIENT_TICKS.set(0);
            CHRONOFIELD$FLIGHT.remove();
            return;
        }

        CHRONOFIELD$BURST_START_POSE.remove();
        ClientFieldCache.ClientTickDecision decision = ClientFieldCache.evaluateClientEntityTick(entity);
        if (decision.ticksToRun() <= 0) {
            CHRONOFIELD$PENDING_EXTRA_CLIENT_TICKS.set(0);
            CHRONOFIELD$FLIGHT.remove();

            if (decision.stasis()) {
                if (entity.getInterpolation().hasActiveInterpolation()) {
                    var target = entity.getInterpolation().target();
                    entity.setPos(target.position());
                    entity.setYRot(target.yRot());
                    entity.setXRot(target.xRot());
                    entity.getInterpolation().cancel();
                }
                entity.setDeltaMovement(Vec3.ZERO);
                entity.setOldPosAndRot();
            } else if (decision.rewind()) {
                double dist;
                entity.setDeltaMovement(Vec3.ZERO);

                if (entity.getInterpolation().hasActiveInterpolation()) {
                    ClientFieldCache.consumeRewindSyncedThisTick(entity.getId());
                    double prevX = entity.getX();
                    double prevZ = entity.getZ();
                    entity.setOldPosAndRot();
                    entity.getInterpolation().interpolate();
                    dist = Math.hypot(entity.getX() - prevX, entity.getZ() - prevZ);
                } else {
                    // For Arrows/Items/TNT/FallingBlocks: ClientPacketListenerMixin already set xo/yo/zo
                    // right before updating x/y/z when a sync packet arrived this tick.
                    boolean syncedThisTick = ClientFieldCache.consumeRewindSyncedThisTick(entity.getId());
                    if (!syncedThisTick) {
                        entity.setOldPosAndRot();
                        dist = 0.0;
                    } else {
                        dist = Math.hypot(entity.getX() - entity.xo, entity.getZ() - entity.zo);
                    }
                }

                // Drive mob leg walking animation, body/head rotation, and ambient wing/tail age smoothly!
                if (entity instanceof LivingEntity living) {
                    LivingEntityAccessor accessor = (LivingEntityAccessor) living;
                    boolean animSynced = ClientFieldCache.consumeRewindAnimSyncedThisTick(entity.getId());
                    if (!animSynced) {
                        float targetWalkSpeed = (float) Math.min(dist * 4.0, 1.0);
                        living.walkAnimation.update(targetWalkSpeed, 0.4f, 1.0f);
                        living.yBodyRotO = living.yBodyRot;
                    }
                    living.yHeadRotO = living.yHeadRot;
                    int headSteps = accessor.chronofield$getLerpHeadSteps();
                    if (headSteps > 0) {
                        accessor.chronofield$lerpHeadRotationStep(headSteps, accessor.chronofield$getLerpYHeadRot());
                        accessor.chronofield$setLerpHeadSteps(headSteps - 1);
                    }
                    if (!animSynced) {
                        // Smoothly turn body yaw toward target yaw and keep head within natural angle of torso
                        float yawDiff = wrapDegrees(entity.getYRot() - living.yBodyRot);
                        living.yBodyRot += yawDiff * 0.35f;
                        float headBodyDiff = wrapDegrees(living.yHeadRot - living.yBodyRot);
                        if (headBodyDiff > 75.0f) {
                            living.yBodyRot = living.yHeadRot - 75.0f;
                        } else if (headBodyDiff < -75.0f) {
                            living.yBodyRot = living.yHeadRot + 75.0f;
                        }
                    }
                    if (living.getHealth() > 0.0f) {
                        accessor.chronofield$setDead(false);
                        living.deathTime = 0;
                    }
                }
                entity.tickCount++;
            }
            ci.cancel();
            return;
        }

        CHRONOFIELD$FLIGHT.set(ClientFieldCache.hasOperationalStasisField() ? StasisEdge.watch(entity) : null);
        int extra = decision.ticksToRun() - 1;
        if (extra > 0) {
            if (entity.getInterpolation() != InterpolationHandler.NO_OP) {
                // Server-interpolated entities (Mobs, Boats, Minecarts) receive accelerated paths from
                // ServerEntity in real-tick intervals; ticking them once per real client tick keeps
                // SteppedInterpolationHandler / LinearInterpolationHandler 100% smooth without teleporting!
                CHRONOFIELD$PENDING_EXTRA_CLIENT_TICKS.set(0);
            } else {
                // Client-simulated entities (Arrows, Projectiles, Items, TNT, FallingBlocks):
                // save pre-burst pose so rendering interpolates across the ENTIRE 2x..4x displacement!
                CHRONOFIELD$BURST_START_POSE.set(new BurstStartPose(entity.position(), entity.getYRot(), entity.getXRot()));
                CHRONOFIELD$PENDING_EXTRA_CLIENT_TICKS.set(extra);
            }
        } else {
            CHRONOFIELD$PENDING_EXTRA_CLIENT_TICKS.set(0);
        }
    }

    @Inject(method = "tickNonPassenger", at = @At("RETURN"))
    private void chronofield$onClientTickNonPassengerReturn(Entity entity, CallbackInfo ci) {
        int extra = CHRONOFIELD$PENDING_EXTRA_CLIENT_TICKS.get();
        StasisEdge.Flight flight = CHRONOFIELD$FLIGHT.get();
        CHRONOFIELD$FLIGHT.remove();
        if (flight != null && ClientFieldCache.freezeAtStasisEdge(entity, flight)) {
            CHRONOFIELD$PENDING_EXTRA_CLIENT_TICKS.set(0);
            CHRONOFIELD$BURST_START_POSE.remove();
            return;
        }
        if (extra <= 0 || CHRONOFIELD$IN_EXTRA_CLIENT_TICK.get()) return;

        BurstStartPose startPose = CHRONOFIELD$BURST_START_POSE.get();
        CHRONOFIELD$BURST_START_POSE.remove();
        CHRONOFIELD$PENDING_EXTRA_CLIENT_TICKS.set(0);
        CHRONOFIELD$IN_EXTRA_CLIENT_TICK.set(true);
        try {
            ClientLevel self = (ClientLevel) (Object) this;
            for (int i = 0; i < extra; i++) {
                if (entity.isRemoved() || !entity.isAlive()) break;
                StasisEdge.Flight extraFlight = ClientFieldCache.hasOperationalStasisField() ? StasisEdge.watch(entity) : null;
                self.tickNonPassenger(entity);
                if (extraFlight != null && ClientFieldCache.freezeAtStasisEdge(entity, extraFlight)) {
                    break;
                }
            }
        } finally {
            CHRONOFIELD$IN_EXTRA_CLIENT_TICK.set(false);
        }

        // Restore pre-burst old pos/rot so 60/144+ FPS rendering interpolates smoothly across
        // the entire accelerated tick instead of jumping past the intermediate sub-ticks!
        if (startPose != null && !entity.isRemoved()) {
            entity.setOldPosAndRot(startPose.pos(), startPose.yRot(), startPose.xRot());
        }
    }

    /** A replayed Chronometer Gate run keeps its picture of a block while the server updates the real one. */
    @ModifyVariable(method = "setServerVerifiedBlockState", at = @At("HEAD"), argsOnly = true)
    private BlockState chronofield$keepGateReplay(BlockState state, BlockPos pos) {
        return GateIllusions.onServerState((ClientLevel) (Object) this, pos, state);
    }

    @Inject(method = "doAddParticle", at = @At("HEAD"))
    private void chronofield$onDoAddParticle(
            ParticleOptions options, boolean force, boolean decreaseMinimal,
            double x, double y, double z, double vx, double vy, double vz, CallbackInfo ci
    ) {
        ClientParticleRewind.onParticleAdded(options, x, y, z, vx, vy, vz);
    }

    @Unique
    private static float wrapDegrees(float deg) {
        float d = deg % 360.0f;
        if (d >= 180.0f) d -= 360.0f;
        if (d < -180.0f) d += 360.0f;
        return d;
    }
}
