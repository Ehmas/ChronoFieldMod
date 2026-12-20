package com.chronofield.entity;

import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.FluxRelayBlockEntity;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TimeMode;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Chronophage: an Enderman-scale (~2.9 blocks tall) faceless horror drawn by severely bent time.
 * It is bound to its Anchor or Temporal Rift field: it cannot walk out willingly, and if pushed
 * outside the field boundary it freezes completely in Stasis until brought back inside (or the
 * field disappears). Inside its area it drains Flux from adjacent and relayed capacitors and
 * attacks every living entity like a Wither, prioritizing survival/adventure players.
 */
public class ChronophageEntity extends Monster {
    /** Flux it drains per second while right next to its anchor (from adjacent and relayed capacitors combined). */
    public static final double FLUX_PER_SECOND = 40.0;
    private static final double MIN_TETHER_RADIUS = 5.0;
    private static final double UNBOUND_TETHER_RADIUS = 12.0;
    private static final double EAT_RANGE_SQR = 3.5 * 3.5;
    private static final double PASSIVE_DRAIN_MULTIPLIER = 0.4;

    private static final EntityDataAccessor<Boolean> DATA_FROZEN_STASIS =
            SynchedEntityData.defineId(ChronophageEntity.class, EntityDataSerializers.BOOLEAN);

    @Nullable
    private BlockPos anchor;
    @Nullable
    private String boundFieldId;

    public ChronophageEntity(EntityType<? extends ChronophageEntity> type, Level level) {
        super(type, level);
        this.xpReward = 20;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_FROZEN_STASIS, false);
    }

    public boolean isFrozenInStasis() {
        return this.entityData.get(DATA_FROZEN_STASIS);
    }

    public void setFrozenInStasis(boolean frozen) {
        this.entityData.set(DATA_FROZEN_STASIS, frozen);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 48.0)
                .add(Attributes.MOVEMENT_SPEED, 0.28)
                .add(Attributes.ATTACK_DAMAGE, 7.0)
                .add(Attributes.FOLLOW_RANGE, 32.0)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.35)
                .add(Attributes.STEP_HEIGHT, 1.0);
    }

    @Override
    protected void registerGoals() {
        goalSelector.addGoal(1, new FloatGoal(this));
        goalSelector.addGoal(2, new MeleeAttackGoal(this, 1.15, true));
        goalSelector.addGoal(3, new ReturnToAnchorRadiusGoal());
        goalSelector.addGoal(4, new SeekAnchorGoal());
        goalSelector.addGoal(5, new TetheredStrollGoal(this, 0.75));
        goalSelector.addGoal(7, new LookAtPlayerGoal(this, Player.class, 12.0f));
        goalSelector.addGoal(8, new RandomLookAroundGoal(this));

        // Player primary focus, then HurtByTarget, then Wither-style aggression against any living entity in field
        targetSelector.addGoal(1, new NearestAttackableTargetGoal<>(
                this, Player.class, 4, false, false, this::isValidFieldTarget));
        targetSelector.addGoal(2, new HurtByTargetGoal(this));
        targetSelector.addGoal(3, new NearestAttackableTargetGoal<>(
                this, LivingEntity.class, 4, false, false,
                (target, sl) -> !(target instanceof Player) && isValidFieldTarget(target, sl)));
    }

    public void setAnchor(@Nullable BlockPos anchor) {
        this.anchor = anchor == null ? null : anchor.immutable();
    }

    @Nullable
    public BlockPos getAnchor() {
        return anchor;
    }

    public void setBoundFieldId(@Nullable String boundFieldId) {
        this.boundFieldId = (boundFieldId == null || boundFieldId.isEmpty()) ? null : boundFieldId;
    }

    @Nullable
    public String getBoundFieldId() {
        return boundFieldId;
    }

    @Nullable
    private ChronoField resolveBoundField(ServerLevel level) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (boundFieldId != null && manager != null) {
            ChronoField byId = manager.getField(boundFieldId);
            if (byId != null) {
                return byId;
            }
        }
        if (anchor != null && level.isLoaded(anchor)) {
            if (!(level.getBlockEntity(anchor) instanceof ChronoAnchorBlockEntity anchorBe)) {
                anchor = null;
                return null;
            }
            String fieldId = anchorBe.getFieldId();
            if (fieldId != null && manager != null) {
                return manager.getField(fieldId);
            }
        }
        return null;
    }

    public Vec3 getTetherCenter(@Nullable ChronoField field) {
        if (field != null) return field.getCenter();
        return anchor != null ? Vec3.atCenterOf(anchor) : position();
    }

    public double getTetherRadius(@Nullable ChronoField field) {
        if (field != null && field.getMode() == TimeMode.ANOMALY) {
            return Math.max(3.0, field.getRadius());
        }
        if (field != null) {
            return Math.max(field.getRadius(), MIN_TETHER_RADIUS);
        }
        return UNBOUND_TETHER_RADIUS;
    }

    public boolean isWithinTether(Vec3 pos, ServerLevel level) {
        ChronoField field = resolveBoundField(level);
        if (field == null && anchor == null) return true;
        Vec3 center = getTetherCenter(field);
        double r = getTetherRadius(field);
        return pos.distanceToSqr(center) <= r * r;
    }

    private boolean isValidFieldTarget(LivingEntity target, ServerLevel level) {
        if (target == this || !target.isAlive() || target.isInvulnerable()) return false;
        if (target instanceof ChronophageEntity || target instanceof ArmorStand) {
            return false;
        }
        if (target instanceof Player player && (player.isCreative() || player.isSpectator())) {
            return false;
        }
        return isWithinTether(target.position(), level);
    }

    @Override
    protected boolean isImmobile() {
        return isFrozenInStasis() || super.isImmobile();
    }

    @Override
    public boolean doHurtTarget(ServerLevel level, Entity target) {
        if (isFrozenInStasis()) return false;
        this.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, true);
        return super.doHurtTarget(level, target);
    }

    private void lockFrozenPose() {
        setDeltaMovement(Vec3.ZERO);
        this.yRotO = this.getYRot();
        this.xRotO = this.getXRot();
        this.yHeadRotO = this.yHeadRot;
        this.yBodyRotO = this.yBodyRot;
    }

    @Override
    public void aiStep() {
        if (!(level() instanceof ServerLevel level)) {
            if (isFrozenInStasis()) {
                lockFrozenPose();
                super.aiStep();
                setDeltaMovement(Vec3.ZERO);
                return;
            }
            super.aiStep();
            return;
        }

        ChronoField field = resolveBoundField(level);

        // If bound field disappeared and no anchor remains, release stasis cleanly
        if (boundFieldId != null && field == null && anchor == null) {
            boundFieldId = null;
            if (isFrozenInStasis()) {
                setFrozenInStasis(false);
                setNoGravity(false);
            }
        }

        // Bound to an active Anchor or Temporal Rift
        if (field != null) {
            Vec3 center = getTetherCenter(field);
            double r = getTetherRadius(field);
            boolean outside = position().distanceToSqr(center) > r * r;

            if (outside) {
                if (!isFrozenInStasis()) {
                    setFrozenInStasis(true);
                }
                setNoGravity(true);
                setTarget(null);
                getNavigation().stop();
                lockFrozenPose();
                if (tickCount % 6 == 0) {
                    level.sendParticles(ParticleTypes.END_ROD, getX(), getY() + 1.4, getZ(), 2, 0.35, 0.85, 0.35, 0.01);
                    level.sendParticles(ParticleTypes.SNOWFLAKE, getX(), getY() + 1.4, getZ(), 2, 0.35, 0.85, 0.35, 0.01);
                }
                super.aiStep();
                setDeltaMovement(Vec3.ZERO);
                return;
            }

            if (isFrozenInStasis()) {
                setFrozenInStasis(false);
                setNoGravity(false);
            }

            LivingEntity currentTarget = getTarget();
            if (currentTarget != null && !isValidFieldTarget(currentTarget, level)) {
                setTarget(null);
            }

            super.aiStep();

            // Prevent willing exit from its Anchor/Rift boundary (external knockback/shrinking Rift can still push out -> Stasis!)
            if (this.hurtTime == 0) {
                preventWillingExit(center, r);
            }
        } else {
            if (isFrozenInStasis()) {
                setFrozenInStasis(false);
                setNoGravity(false);
            }
            super.aiStep();
        }

        // Active Player priority + Wither-style field target acquisition every 10 ticks
        if (tickCount % 10 == 0) {
            LivingEntity current = getTarget();
            if (current == null || !(current instanceof Player)) {
                Player priority = findPriorityPlayer(level, field);
                if (priority != null && canAttack(priority)) {
                    setTarget(priority);
                } else if (current == null) {
                    LivingEntity mobTarget = findFieldMobTarget(level, field);
                    if (mobTarget != null) {
                        setTarget(mobTarget);
                    }
                }
            }
        }

        // Flux siphoning every second (adjacent + wirelessly relayed Capacitors)
        if (anchor != null && tickCount % 20 == 0) {
            drainFlux(level);
        }
    }

    private void preventWillingExit(Vec3 center, double r) {
        double softLimit = Math.max(1.5, r - 0.25);
        Vec3 pos = position();
        Vec3 vel = getDeltaMovement();
        Vec3 next = pos.add(vel);
        if (next.distanceToSqr(center) > softLimit * softLimit) {
            Vec3 fromCenter = pos.subtract(center);
            double horizLenSq = fromCenter.x * fromCenter.x + fromCenter.z * fromCenter.z;
            if (horizLenSq > 1.0E-6) {
                double invLen = 1.0 / Math.sqrt(horizLenSq);
                double nx = fromCenter.x * invLen;
                double nz = fromCenter.z * invLen;
                double outward = vel.x * nx + vel.z * nz;
                if (outward > 0.0) {
                    setDeltaMovement(vel.x - nx * outward, vel.y, vel.z - nz * outward);
                    getNavigation().stop();
                }
            }
        }
    }

    @Nullable
    private Player findPriorityPlayer(ServerLevel level, @Nullable ChronoField field) {
        boolean bounded = field != null || anchor != null;
        Vec3 center = bounded ? getTetherCenter(field) : position();
        double range = bounded ? getTetherRadius(field) : getAttributeValue(Attributes.FOLLOW_RANGE);
        double rangeSq = range * range;

        ServerPlayer best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (ServerPlayer player : level.players()) {
            if (!player.isAlive() || player.isCreative() || player.isSpectator() || player.isInvulnerable()) continue;
            if (player.position().distanceToSqr(center) > rangeSq) continue;
            double dSq = distanceToSqr(player);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = player;
            }
        }
        return best;
    }

    @Nullable
    private LivingEntity findFieldMobTarget(ServerLevel level, @Nullable ChronoField field) {
        boolean bounded = field != null || anchor != null;
        Vec3 center = bounded ? getTetherCenter(field) : position();
        double range = bounded ? getTetherRadius(field) : getAttributeValue(Attributes.FOLLOW_RANGE);
        AABB search = AABB.ofSize(center, range * 2.0, range * 2.0, range * 2.0);
        LivingEntity best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, search)) {
            if (entity instanceof Player) continue;
            if (!isValidFieldTarget(entity, level) || !canAttack(entity)) continue;
            double dSq = distanceToSqr(entity);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = entity;
            }
        }
        return best;
    }

    private void drainFlux(ServerLevel level) {
        if (!level.isLoaded(anchor)) return;
        if (!(level.getBlockEntity(anchor) instanceof ChronoAnchorBlockEntity)) {
            anchor = null;
            return;
        }

        double distSq = distanceToSqr(Vec3.atCenterOf(anchor));
        double budget = distSq <= EAT_RANGE_SQR ? FLUX_PER_SECOND : FLUX_PER_SECOND * PASSIVE_DRAIN_MULTIPLIER;
        double eaten = 0.0;

        Set<BlockPos> seen = new HashSet<>();
        for (Direction dir : Direction.values()) {
            if (eaten >= budget) break;
            BlockPos neighbor = anchor.relative(dir);
            if (!level.isLoaded(neighbor)) continue;
            if (level.getBlockEntity(neighbor) instanceof TemporalCapacitorBlockEntity capacitor) {
                seen.add(neighbor);
                eaten += capacitor.drainFlux(budget - eaten);
            }
        }

        if (eaten < budget && FluxRelayBlockEntity.hasAnyRelays(level)) {
            List<TemporalCapacitorBlockEntity> relayed = new ArrayList<>();
            FluxRelayBlockEntity.collectWirelessCapacitors(level, anchor, seen, relayed, null);
            for (TemporalCapacitorBlockEntity capacitor : relayed) {
                if (eaten >= budget) break;
                eaten += capacitor.drainFlux(budget - eaten);
            }
        }

        if (eaten > 0.0) {
            level.sendParticles(ParticleTypes.REVERSE_PORTAL,
                    anchor.getX() + 0.5, anchor.getY() + 1.0, anchor.getZ() + 0.5,
                    6, 0.3, 0.25, 0.3, 0.03);
            level.sendParticles(ParticleTypes.REVERSE_PORTAL,
                    getX(), getY() + 1.9, getZ(),
                    5, 0.25, 0.25, 0.25, 0.02);
            level.playSound(null, getX(), getY() + 1.5, getZ(),
                    SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.HOSTILE, 0.65f, 0.45f);
        }
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        if (anchor != null) output.putLong("Anchor", anchor.asLong());
        if (boundFieldId != null) output.putString("BoundFieldId", boundFieldId);
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        anchor = input.getLong("Anchor").map(BlockPos::of).orElse(null);
        boundFieldId = input.getString("BoundFieldId").filter(s -> !s.isEmpty()).orElse(null);
    }

    @Override
    public float getVoicePitch() {
        return 0.52f + this.random.nextFloat() * 0.14f;
    }

    @Override
    protected SoundEvent getAmbientSound() {
        return SoundEvents.ENDERMAN_AMBIENT;
    }

    @Override
    protected SoundEvent getHurtSound(DamageSource source) {
        return SoundEvents.ENDERMAN_HURT;
    }

    @Override
    protected SoundEvent getDeathSound() {
        return SoundEvents.ENDERMAN_DEATH;
    }

    @Override
    protected void playStepSound(BlockPos pos, BlockState state) {
        playSound(SoundEvents.WARDEN_STEP, 0.35f, 0.65f);
    }

    /** Steers back toward the center when nearing the edge of its Anchor/Rift radius. */
    private final class ReturnToAnchorRadiusGoal extends Goal {
        ReturnToAnchorRadiusGoal() {
            setFlags(EnumSet.of(Flag.MOVE));
        }

        @Override
        public boolean canUse() {
            if (isFrozenInStasis() || !(level() instanceof ServerLevel sl)) return false;
            ChronoField field = resolveBoundField(sl);
            if (field == null) return false;
            double maxR = Math.max(1.5, getTetherRadius(field) - 0.8);
            return position().distanceToSqr(getTetherCenter(field)) > maxR * maxR;
        }

        @Override
        public boolean canContinueToUse() {
            return canUse() && !getNavigation().isDone();
        }

        @Override
        public void start() {
            if (level() instanceof ServerLevel sl) {
                Vec3 center = getTetherCenter(resolveBoundField(sl));
                getNavigation().moveTo(center.x, center.y, center.z, 1.2);
            }
        }
    }

    /** Walks to the anchor to siphon its Flux while nothing inside the field needs hunting. */
    private final class SeekAnchorGoal extends Goal {
        SeekAnchorGoal() {
            setFlags(EnumSet.of(Flag.MOVE));
        }

        @Override
        public boolean canUse() {
            return !isFrozenInStasis() && anchor != null && getTarget() == null
                    && distanceToSqr(Vec3.atCenterOf(anchor)) > EAT_RANGE_SQR;
        }

        @Override
        public boolean canContinueToUse() {
            return canUse() && !getNavigation().isDone();
        }

        @Override
        public void start() {
            getNavigation().moveTo(anchor.getX() + 0.5, anchor.getY() + 1.0, anchor.getZ() + 0.5, 1.0);
        }
    }

    /** Random stroll strictly clamped inside the Anchor/Rift tether radius. */
    private final class TetheredStrollGoal extends WaterAvoidingRandomStrollGoal {
        TetheredStrollGoal(PathfinderMob mob, double speed) {
            super(mob, speed);
        }

        @Nullable
        @Override
        protected Vec3 getPosition() {
            if (isFrozenInStasis()) return null;
            if (!(level() instanceof ServerLevel sl)) {
                return super.getPosition();
            }
            ChronoField field = resolveBoundField(sl);
            if (field == null) {
                return super.getPosition();
            }
            Vec3 center = getTetherCenter(field);
            double maxR = Math.max(1.5, getTetherRadius(field) - 1.0);
            double maxRSq = maxR * maxR;
            for (int i = 0; i < 6; i++) {
                Vec3 pos = DefaultRandomPos.getPosTowards(mob, (int) Math.ceil(Math.min(maxR, 8.0)), 4, center, Math.PI * 0.5);
                if (pos != null && pos.distanceToSqr(center) <= maxRSq) {
                    return pos;
                }
            }
            return center;
        }
    }
}
