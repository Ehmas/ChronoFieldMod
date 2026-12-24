package com.chronofield.block;

import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * Stores captured kinetic speed indefinitely (no expiration timer) and launches the first
 * eligible living entity that touches the active face (reaches cleanly through thin covers
 * such as carpets, pressure plates, trapdoors, and snow layers).
 * Not in immune_blocks so Stasis cleanly pauses capture & release until time resumes.
 */
public class KineticBufferBlockEntity extends BlockEntity {
    public static final double MIN_STORED_SPEED = 0.55;
    public static final double MAX_STORED_SPEED = 2.35;
    public static final double MIN_FALL_DISTANCE = 0.65;
    public static final double MIN_HORIZONTAL_SPEED = 0.28;
    public static final double MIN_UPWARD_SPEED = 0.22;
    public static final double MIN_PROJECTILE_SPEED = 0.30;
    public static final double MIN_ITEM_SPEED = 0.22;
    public static final double DETECT_DEPTH = 0.30;
    public static final int ENTITY_ARM_GRACE_TICKS = 8;
    public static final int OBJ_ARM_GRACE_TICKS = 3;
    public static final int POST_LAUNCH_COOLDOWN_TICKS = 12;

    private double storedSpeed = 0.0;
    @Nullable
    private UUID holdRecorderId;
    private int armGraceTicks = 0;
    private int postLaunchCooldown = 0;

    public KineticBufferBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.KINETIC_BUFFER_BE, pos, state);
    }

    public boolean isCharged() {
        return storedSpeed > 0.0;
    }

    public boolean isInPostLaunchCooldown() {
        return postLaunchCooldown > 0;
    }

    public double getStoredSpeed() {
        return storedSpeed;
    }

    public int getComparatorOutput() {
        if (!isCharged()) return 0;
        double norm = (storedSpeed - MIN_STORED_SPEED) / (MAX_STORED_SPEED - MIN_STORED_SPEED);
        return Math.clamp(1 + (int) Math.round(norm * 14.0), 1, 15);
    }

    public static double speedFromFall(double fallDistance) {
        if (fallDistance <= MIN_FALL_DISTANCE || !Double.isFinite(fallDistance)) return 0.0;
        double impact = Math.sqrt(2.0 * 0.08 * fallDistance) * 1.15;
        return Math.clamp(impact, MIN_STORED_SPEED, MAX_STORED_SPEED);
    }

    public static double speedFromProjectile(double rawSpeed) {
        if (rawSpeed < MIN_PROJECTILE_SPEED || !Double.isFinite(rawSpeed)) return 0.0;
        return Math.clamp(rawSpeed * 0.85, MIN_STORED_SPEED, MAX_STORED_SPEED);
    }

    public static double speedFromItem(double rawSpeed) {
        if (rawSpeed < MIN_ITEM_SPEED || !Double.isFinite(rawSpeed)) return 0.0;
        return Math.clamp(rawSpeed * 2.2, MIN_STORED_SPEED, 1.85);
    }

    public static Vec3 computeLaunchVector(Direction facing, double speed) {
        double clamped = Math.clamp(speed, MIN_STORED_SPEED, MAX_STORED_SPEED);
        Vec3 out = Vec3.atLowerCornerOf(facing.getUnitVec3i()).scale(clamped);
        if (facing.getAxis().isHorizontal()) {
            return new Vec3(out.x, Math.max(0.28, clamped * 0.22), out.z);
        }
        return out;
    }

    public static AABB computeDetectionBox(BlockPos pos, Direction facing) {
        double x = pos.getX(), y = pos.getY(), z = pos.getZ();
        return switch (facing) {
            case UP -> new AABB(x + 0.02, y + 1.0, z + 0.02, x + 0.98, y + 1.0 + DETECT_DEPTH, z + 0.98);
            case DOWN -> new AABB(x + 0.02, y - DETECT_DEPTH, z + 0.02, x + 0.98, y, z + 0.98);
            case NORTH -> new AABB(x + 0.02, y + 0.02, z - DETECT_DEPTH, x + 0.98, y + 0.98, z);
            case SOUTH -> new AABB(x + 0.02, y + 0.02, z + 1.0, x + 0.98, y + 0.98, z + 1.0 + DETECT_DEPTH);
            case WEST -> new AABB(x - DETECT_DEPTH, y + 0.02, z + 0.02, x, y + 0.98, z + 0.98);
            case EAST -> new AABB(x + 1.0, y + 0.02, z + 0.02, x + 1.0 + DETECT_DEPTH, y + 0.98, z + 0.98);
        };
    }

    public void chargeFrom(ServerLevel level, BlockState state, double speed, @Nullable UUID recorderId, int graceTicks) {
        this.storedSpeed = Math.clamp(speed, MIN_STORED_SPEED, MAX_STORED_SPEED);
        this.holdRecorderId = recorderId;
        this.armGraceTicks = Math.max(0, graceTicks);
        if (state.hasProperty(KineticBufferBlock.CHARGED) && !state.getValue(KineticBufferBlock.CHARGED)) {
            level.setBlock(worldPosition, state.setValue(KineticBufferBlock.CHARGED, true), Block.UPDATE_ALL);
        }
        level.updateNeighbourForOutputSignal(worldPosition, state.getBlock());
        setChanged();

        Vec3 c = Vec3.atCenterOf(worldPosition).add(Vec3.atLowerCornerOf(state.getValue(KineticBufferBlock.FACING).getUnitVec3i()).scale(0.6));
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, c.x, c.y, c.z, 10, 0.25, 0.25, 0.25, 0.06);
        level.playSound(null, worldPosition, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 0.85f,
                (float) (0.75 + (this.storedSpeed / MAX_STORED_SPEED) * 0.7));
    }

    public void clearCharge(ServerLevel level, BlockState state) {
        this.storedSpeed = 0.0;
        this.holdRecorderId = null;
        this.armGraceTicks = 0;
        this.postLaunchCooldown = 0;
        if (state.hasProperty(KineticBufferBlock.CHARGED) && state.getValue(KineticBufferBlock.CHARGED)) {
            level.setBlock(worldPosition, state.setValue(KineticBufferBlock.CHARGED, false), Block.UPDATE_ALL);
        }
        level.updateNeighbourForOutputSignal(worldPosition, state.getBlock());
        setChanged();

        Vec3 c = Vec3.atCenterOf(worldPosition);
        level.sendParticles(ParticleTypes.CLOUD, c.x, c.y + 0.5, c.z, 5, 0.2, 0.1, 0.2, 0.02);
        level.playSound(null, worldPosition, SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.BLOCKS, 0.6f, 0.6f);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, KineticBufferBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        Direction facing = state.getValue(KineticBufferBlock.FACING);
        BlockPos frontPos = pos.relative(facing);
        if (!serverLevel.isLoaded(frontPos)) return;
        BlockState frontState = serverLevel.getBlockState(frontPos);
        // Full solid blocks block the pad (carpets, pressure plates, snow layers, trapdoors do NOT).
        if (frontState.isCollisionShapeFullBlock(serverLevel, frontPos)) return;

        AABB box = computeDetectionBox(pos, facing);

        if (be.armGraceTicks > 0) {
            be.armGraceTicks--;
        }
        if (be.postLaunchCooldown > 0) {
            be.postLaunchCooldown--;
        }

        if (!be.isCharged()) {
            // Do not re-capture the outgoing momentum of an entity we just launched!
            if (be.postLaunchCooldown > 0) return;
            // Empty pad: listen for high-momentum arrivals (never normal walking!)
            List<Entity> candidates = serverLevel.getEntities((Entity) null, box, e -> !e.isRemoved() && !e.isSpectator());
            for (int i = 0; i < candidates.size(); i++) {
                Entity e = candidates.get(i);
                if (e instanceof Projectile proj) {
                    if (proj.typeHolder().is(com.chronofield.core.ChronoFieldTags.IMMUNE_ENTITIES)) continue;
                    double speed = speedFromProjectile(proj.getDeltaMovement().length());
                    if (speed > 0.0) {
                        be.chargeFrom(serverLevel, state, speed, proj.getUUID(), OBJ_ARM_GRACE_TICKS);
                        if (!(proj instanceof net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile)) {
                            proj.setDeltaMovement(Vec3.ZERO);
                            proj.needsSync = true;
                            proj.syncVelocity = true;
                        }
                        return;
                    }
                } else if (e instanceof ItemEntity || e instanceof FallingBlockEntity) {
                    double speed = speedFromItem(e.getDeltaMovement().length());
                    if (speed > 0.0) {
                        be.chargeFrom(serverLevel, state, speed, e.getUUID(), OBJ_ARM_GRACE_TICKS);
                        e.setDeltaMovement(Vec3.ZERO);
                        e.needsSync = true;
                        e.syncVelocity = true;
                        return;
                    }
                } else if (e instanceof LivingEntity living && canBeLaunched(living)) {
                    double captured = evaluateLivingCapture(living, facing);
                    if (captured > 0.0) {
                        be.chargeFrom(serverLevel, state, captured, living.getUUID(), ENTITY_ARM_GRACE_TICKS);
                        if (facing == Direction.UP) {
                            living.resetFallDistance();
                        }
                        return;
                    }
                }
            }
            return;
        }

        // Charged pad: wait for recorder to leave the detection zone before arming for launch
        List<LivingEntity> touchers = serverLevel.getEntitiesOfClass(LivingEntity.class, box,
                KineticBufferBlockEntity::canBeLaunched);
        if (be.holdRecorderId != null) {
            boolean recorderStillHere = false;
            for (int i = 0; i < touchers.size(); i++) {
                if (be.holdRecorderId.equals(touchers.get(i).getUUID())) {
                    recorderStillHere = true;
                    break;
                }
            }
            if (!recorderStillHere && be.armGraceTicks <= 0) {
                be.holdRecorderId = null;
            } else {
                // Only launch someone OTHER than the recorder if grace elapsed; wait for recorder to step off
                LivingEntity other = null;
                if (be.armGraceTicks <= 0) {
                    for (int i = 0; i < touchers.size(); i++) {
                        LivingEntity cand = touchers.get(i);
                        if (!be.holdRecorderId.equals(cand.getUUID())) {
                            other = cand;
                            break;
                        }
                    }
                }
                if (other == null) return;
                be.launch(serverLevel, state, facing, other);
                return;
            }
        }
        if (be.armGraceTicks > 0 || touchers.isEmpty()) return;
        be.launch(serverLevel, state, facing, touchers.getFirst());
    }

    private static boolean canBeLaunched(LivingEntity living) {
        if (!living.isAlive() || living.isSpectator() || living.isPassenger()) return false;
        if (living instanceof net.minecraft.world.entity.decoration.ArmorStand) return false;
        if (living instanceof net.minecraft.world.entity.player.Player p && p.getAbilities().flying) return false;
        return !living.typeHolder().is(com.chronofield.core.ChronoFieldTags.IMMUNE_ENTITIES);
    }

    /** Returns captured speed > 0 only for non-walking momentum (fall/jump/dash), 0.0 otherwise. */
    public static double evaluateLivingCapture(LivingEntity living, Direction facing) {
        Vec3 vel = living.getDeltaMovement();
        return switch (facing) {
            // Covers falling onto a carpet/pressure plate above an UP pad where Block#fallOn hits the cover
            case UP -> {
                if (living.fallDistance > MIN_FALL_DISTANCE) {
                    yield speedFromFall(living.fallDistance);
                }
                if (vel.y < -0.38) {
                    yield Math.clamp(Math.abs(vel.y) * 1.4, MIN_STORED_SPEED, MAX_STORED_SPEED);
                }
                yield 0.0;
            }
            // Ceiling pad: only upward jump momentum
            case DOWN -> vel.y > MIN_UPWARD_SPEED ? Math.clamp(vel.y * 2.2, MIN_STORED_SPEED, MAX_STORED_SPEED) : 0.0;
            // Wall pads: only airborne dash or high incoming speed toward the wall (ignore walking past)
            default -> {
                Vec3 inward = Vec3.atLowerCornerOf(facing.getOpposite().getUnitVec3i());
                double approach = vel.dot(inward);
                double horiz = Math.hypot(vel.x, vel.z);
                if (approach > MIN_HORIZONTAL_SPEED || (!living.onGround() && horiz > MIN_HORIZONTAL_SPEED)) {
                    double basis = Math.max(approach, horiz);
                    yield Math.clamp(basis * 2.1, MIN_STORED_SPEED, MAX_STORED_SPEED);
                }
                yield 0.0;
            }
        };
    }

    private void launch(ServerLevel level, BlockState state, Direction facing, LivingEntity target) {
        Vec3 launchVel = computeLaunchVector(facing, storedSpeed);
        double launchedSpeed = storedSpeed;

        this.storedSpeed = 0.0;
        this.holdRecorderId = null;
        this.armGraceTicks = 0;
        this.postLaunchCooldown = POST_LAUNCH_COOLDOWN_TICKS;
        if (state.hasProperty(KineticBufferBlock.CHARGED) && state.getValue(KineticBufferBlock.CHARGED)) {
            level.setBlock(worldPosition, state.setValue(KineticBufferBlock.CHARGED, false), Block.UPDATE_ALL);
        }
        level.updateNeighbourForOutputSignal(worldPosition, state.getBlock());
        setChanged();

        target.resetFallDistance();
        target.setDeltaMovement(launchVel);
        target.needsSync = true;
        target.syncVelocity = true;

        Vec3 c = Vec3.atCenterOf(worldPosition).add(Vec3.atLowerCornerOf(facing.getUnitVec3i()).scale(0.65));
        level.sendParticles(ParticleTypes.CLOUD, c.x, c.y, c.z, 12, 0.25, 0.25, 0.25, 0.08);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, c.x, c.y, c.z, 8, 0.2, 0.2, 0.2, 0.12);
        level.playSound(null, worldPosition, SoundEvents.FIREWORK_ROCKET_LAUNCH, SoundSource.BLOCKS,
                0.85f, (float) (0.85 + (launchedSpeed / MAX_STORED_SPEED) * 0.55));
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        output.putDouble("StoredSpeed", storedSpeed);
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        double loaded = input.getDoubleOr("StoredSpeed", 0.0);
        this.storedSpeed = (Double.isFinite(loaded) && loaded > 0.0)
                ? Math.clamp(loaded, MIN_STORED_SPEED, MAX_STORED_SPEED)
                : 0.0;
        this.holdRecorderId = null;
        this.armGraceTicks = 0;
        this.postLaunchCooldown = 0;
    }
}
