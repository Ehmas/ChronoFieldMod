package com.chronofield.entity;

import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.FluxRelayBlockEntity;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.FieldShape;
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
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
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
 * It only lives actively inside an operational Anchor or Temporal Rift field: it cannot walk out
 * willingly, and whenever it is outside any such field it freezes completely in Stasis like a
 * statue (holding its last animation pose, immovable, and invulnerable to normal damage) until
 * an Anchor or Rift field covers it again. Inside its area it drains Flux from adjacent and relayed
 * capacitors and attacks every living entity like a Wither, prioritizing survival/adventure players.
 */
public class ChronophageEntity extends Monster {
    /** Flux it drains per second while right next to its anchor (from adjacent and relayed capacitors combined). */
    public static final double FLUX_PER_SECOND = 40.0;
    private static final double UNBOUND_TETHER_RADIUS = 12.0;
    private static final double EAT_RANGE_SQR = 3.5 * 3.5;
    private static final double PASSIVE_DRAIN_MULTIPLIER = 0.4;

    private static final EntityDataAccessor<Boolean> DATA_FROZEN_STASIS =
            SynchedEntityData.defineId(ChronophageEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_FROZEN_AGE =
            SynchedEntityData.defineId(ChronophageEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_FROZEN_WALK_POS =
            SynchedEntityData.defineId(ChronophageEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_FROZEN_WALK_SPEED =
            SynchedEntityData.defineId(ChronophageEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Float> DATA_FROZEN_SWING =
            SynchedEntityData.defineId(ChronophageEntity.class, EntityDataSerializers.FLOAT);

    // Client-side transient pose cache (plain primitives so dedicated server stays clean)
    public boolean clientHasRenderedUnfrozen;
    public boolean clientHasCapturedFrozenPose;
    public float clientFrozenAge, clientFrozenWalkPos, clientFrozenWalkSpeed, clientFrozenSwing;
    public float clientFrozenBodyRot, clientFrozenHeadRot, clientFrozenXRot;
    public float clientLastAge, clientLastWalkPos, clientLastWalkSpeed, clientLastSwing;
    public float clientLastBodyRot, clientLastHeadRot, clientLastXRot;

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
        builder.define(DATA_FROZEN_AGE, 0.0f);
        builder.define(DATA_FROZEN_WALK_POS, 0.0f);
        builder.define(DATA_FROZEN_WALK_SPEED, 0.0f);
        builder.define(DATA_FROZEN_SWING, 0.0f);
    }

    public boolean isFrozenInStasis() {
        return this.entityData.get(DATA_FROZEN_STASIS);
    }

    public void setFrozenInStasis(boolean frozen) {
        this.entityData.set(DATA_FROZEN_STASIS, frozen);
    }

    public float getFrozenAge() {
        return this.entityData.get(DATA_FROZEN_AGE);
    }

    public float getFrozenWalkPos() {
        return this.entityData.get(DATA_FROZEN_WALK_POS);
    }

    public float getFrozenWalkSpeed() {
        return this.entityData.get(DATA_FROZEN_WALK_SPEED);
    }

    public float getFrozenSwing() {
        return this.entityData.get(DATA_FROZEN_SWING);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 80.0)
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

    public boolean isInsideField(ChronoField field) {
        return field.contains(getX(), getY() + getBbHeight() * 0.5, getZ());
    }

    @Nullable
    private ChronoField findActiveContainingField(ServerLevel level) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null) return null;
        List<ChronoField> candidates = manager.getSpatialIndex().getFieldsAtChunkOf(getX(), getZ());
        if (candidates == null || candidates.isEmpty()) return null;

        ChronoField bestRift = null;
        ChronoField bestAnchor = null;
        for (int i = 0; i < candidates.size(); i++) {
            ChronoField f = candidates.get(i);
            if (!f.isOperational() || (f.getAnchorPos() == null && f.getMode() != TimeMode.ANOMALY)) continue;
            if (!isInsideField(f)) continue;
            if (boundFieldId != null && boundFieldId.equals(f.getId())) {
                return f;
            }
            if (f.getMode() == TimeMode.ANOMALY) {
                if (bestRift == null) bestRift = f;
            } else if (bestAnchor == null) {
                bestAnchor = f;
            }
        }
        return bestRift != null ? bestRift : bestAnchor;
    }

    public Vec3 getTetherCenter(@Nullable ChronoField field) {
        if (field != null) return field.getCenter();
        return anchor != null ? Vec3.atCenterOf(anchor) : position();
    }

    public double getTetherRadius(@Nullable ChronoField field) {
        if (field != null) {
            return field.getRadius();
        }
        return UNBOUND_TETHER_RADIUS;
    }

    public boolean isWithinTether(Vec3 pos, ServerLevel level) {
        ChronoField field = findActiveContainingField(level);
        if (field == null) return false;
        return field.contains(pos.x, pos.y, pos.z);
    }

    private boolean isValidFieldTarget(LivingEntity target, ServerLevel level) {
        if (target == this || !target.isAlive() || target.isInvulnerable()) return false;
        if (target instanceof ChronophageEntity || target instanceof ArmorStand) {
            return false;
        }
        if (target instanceof Player player && (player.isCreative() || player.isSpectator())) {
            return false;
        }
        ChronoField field = findActiveContainingField(level);
        return field != null && field.contains(target.getX(), target.getY() + target.getBbHeight() * 0.5, target.getZ());
    }

    @Override
    protected boolean isImmobile() {
        return isFrozenInStasis() || super.isImmobile();
    }

    @Override
    public boolean isInvulnerableTo(ServerLevel level, DamageSource source) {
        if (isFrozenInStasis() && !source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            return true;
        }
        return super.isInvulnerableTo(level, source);
    }

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        if (isFrozenInStasis() && !source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            return false;
        }
        return super.hurtServer(level, source, amount);
    }

    @Override
    public void knockback(double strength, double x, double z, DamageSource source, float damage, boolean applyResistance) {
        if (isFrozenInStasis()) return;
        super.knockback(strength, x, z, source, damage, applyResistance);
    }

    @Override
    public boolean isPushable() {
        return !isFrozenInStasis() && super.isPushable();
    }

    @Override
    public void push(double x, double y, double z) {
        if (isFrozenInStasis()) return;
        super.push(x, y, z);
    }

    @Override
    public void push(Entity entity) {
        if (isFrozenInStasis()) return;
        super.push(entity);
    }

    @Override
    public boolean isPushedByFluid() {
        return !isFrozenInStasis() && super.isPushedByFluid();
    }

    @Override
    public void travel(Vec3 travelVector) {
        if (isFrozenInStasis()) {
            setDeltaMovement(Vec3.ZERO);
            return;
        }
        super.travel(travelVector);
    }

    @Override
    public void move(MoverType type, Vec3 movement) {
        if (isFrozenInStasis()) return;
        super.move(type, movement);
    }

    @Override
    public boolean isAffectedByPotions() {
        return !isFrozenInStasis() && super.isAffectedByPotions();
    }

    @Override
    public void playAmbientSound() {
        if (isFrozenInStasis()) return;
        super.playAmbientSound();
    }

    @Override
    public boolean doHurtTarget(ServerLevel level, Entity target) {
        if (isFrozenInStasis()) return false;
        this.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, true);
        return super.doHurtTarget(level, target);
    }

    private void lockFrozenPose() {
        setDeltaMovement(Vec3.ZERO);
        setOldPosAndRot();
        this.yHeadRotO = this.yHeadRot;
        this.yBodyRotO = this.yBodyRot;
    }

    public static boolean shouldDrainFluxFromAnchor(
            @Nullable BlockPos mobOriginAnchor,
            @Nullable String originAnchorFieldId,
            @Nullable ChronoField activeField
    ) {
        if (mobOriginAnchor == null || activeField == null || !activeField.isOperational()) {
            return false;
        }
        if (mobOriginAnchor.equals(activeField.getAnchorPos())) {
            return true;
        }
        if (activeField.getMode() == TimeMode.ANOMALY) {
            String suppressedId = activeField.getSuppressedAnchorFieldId();
            return suppressedId != null && suppressedId.equals(originAnchorFieldId);
        }
        return false;
    }

    private boolean canDrainFluxIn(ServerLevel level, ChronoField activeField) {
        if (anchor == null || activeField == null) {
            return false;
        }
        if (anchor.equals(activeField.getAnchorPos())) {
            return shouldDrainFluxFromAnchor(anchor, null, activeField);
        }
        if (activeField.getMode() == TimeMode.ANOMALY
                && level.isLoaded(anchor)
                && level.getBlockEntity(anchor) instanceof ChronoAnchorBlockEntity anchorBe) {
            return shouldDrainFluxFromAnchor(anchor, anchorBe.getFieldId(), activeField);
        }
        return false;
    }

    @Override
    public void tick() {
        if (!this.isAlive()) {
            super.tick();
            return;
        }

        if (!(level() instanceof ServerLevel serverLevel)) {
            if (isFrozenInStasis()) {
                if (getInterpolation().hasActiveInterpolation()) {
                    var target = getInterpolation().target();
                    setPos(target.position());
                    setYRot(target.yRot());
                    setXRot(target.xRot());
                    getInterpolation().cancel();
                }
                lockFrozenPose();
                return;
            }
            this.clientHasCapturedFrozenPose = false;
            super.tick();
            return;
        }

        if (serverLevel.getDifficulty() == Difficulty.PEACEFUL) {
            this.discard();
            return;
        }

        ChronoField activeField = findActiveContainingField(serverLevel);
        if (activeField == null) {
            if (!isFrozenInStasis()) {
                this.entityData.set(DATA_FROZEN_AGE, (float) this.tickCount);
                this.entityData.set(DATA_FROZEN_WALK_POS, this.walkAnimation.position());
                this.entityData.set(DATA_FROZEN_WALK_SPEED, this.walkAnimation.speed());
                this.entityData.set(DATA_FROZEN_SWING, getSwingAnimation(0.0f));
                setFrozenInStasis(true);
            }
            setNoGravity(true);
            setTarget(null);
            getNavigation().stop();
            lockFrozenPose();
            if (this.getY() < serverLevel.getMinY() - 64) {
                this.onBelowWorld();
            }
            if (serverLevel.getGameTime() % 8L == 0L) {
                serverLevel.sendParticles(ParticleTypes.END_ROD, getX(), getY() + 1.4, getZ(), 2, 0.35, 0.85, 0.35, 0.01);
                serverLevel.sendParticles(ParticleTypes.SNOWFLAKE, getX(), getY() + 1.4, getZ(), 2, 0.35, 0.85, 0.35, 0.01);
            }
            return;
        }

        if (isFrozenInStasis()) {
            setFrozenInStasis(false);
            setNoGravity(false);
        }
        super.tick();
    }

    @Override
    public void aiStep() {
        if (!(level() instanceof ServerLevel level)) {
            if (isFrozenInStasis()) {
                lockFrozenPose();
                return;
            }
            super.aiStep();
            return;
        }

        ChronoField field = findActiveContainingField(level);
        if (field == null) {
            lockFrozenPose();
            return;
        }

        LivingEntity currentTarget = getTarget();
        if (currentTarget != null && !isValidFieldTarget(currentTarget, level)) {
            setTarget(null);
        }

        super.aiStep();

        // Prevent willing exit from its Anchor/Rift boundary (external knockback/shrinking Rift can still push out -> Stasis!)
        if (this.hurtTime == 0) {
            preventWillingExit(field);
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

        // Flux siphoning every second: only from the Anchor this Chronophage originated from (even while its Rift is active)
        if (tickCount % 20 == 0 && canDrainFluxIn(level, field)) {
            drainFlux(level);
        }
    }

    private void preventWillingExit(ChronoField field) {
        Vec3 pos = position();
        Vec3 vel = getDeltaMovement();
        Vec3 next = pos.add(vel);
        if (field.getShape() == FieldShape.BOX) {
            AABB inner = field.getBoundingBox().deflate(0.35, 0.0, 0.35);
            double vx = vel.x;
            double vz = vel.z;
            boolean clamped = false;
            if ((next.x < inner.minX && vx < 0.0) || (next.x > inner.maxX && vx > 0.0)) {
                vx = 0.0;
                clamped = true;
            }
            if ((next.z < inner.minZ && vz < 0.0) || (next.z > inner.maxZ && vz > 0.0)) {
                vz = 0.0;
                clamped = true;
            }
            if (clamped) {
                setDeltaMovement(vx, vel.y, vz);
                getNavigation().stop();
            }
            return;
        }
        Vec3 center = field.getCenter();
        double softLimit = Math.max(1.0, field.getRadius() - 0.25);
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
    private Player findPriorityPlayer(ServerLevel level, ChronoField field) {
        ServerPlayer best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (ServerPlayer player : level.players()) {
            if (!player.isAlive() || player.isCreative() || player.isSpectator() || player.isInvulnerable()) continue;
            if (!field.contains(player.getX(), player.getY() + player.getBbHeight() * 0.5, player.getZ())) continue;
            double dSq = distanceToSqr(player);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = player;
            }
        }
        return best;
    }

    @Nullable
    private LivingEntity findFieldMobTarget(ServerLevel level, ChronoField field) {
        AABB search = field.getBoundingBox();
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
        if (isFrozenInStasis()) {
            output.putBoolean("FrozenStasis", true);
            output.putFloat("FrozenAge", getFrozenAge());
            output.putFloat("FrozenWalkPos", getFrozenWalkPos());
            output.putFloat("FrozenWalkSpeed", getFrozenWalkSpeed());
            output.putFloat("FrozenSwing", getFrozenSwing());
        }
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        anchor = input.getLong("Anchor").map(BlockPos::of).orElse(null);
        boundFieldId = input.getString("BoundFieldId").filter(s -> !s.isEmpty()).orElse(null);
        boolean frozen = input.getBooleanOr("FrozenStasis", false);
        setFrozenInStasis(frozen);
        if (frozen) {
            this.entityData.set(DATA_FROZEN_AGE, input.getFloatOr("FrozenAge", 0.0f));
            this.entityData.set(DATA_FROZEN_WALK_POS, input.getFloatOr("FrozenWalkPos", 0.0f));
            this.entityData.set(DATA_FROZEN_WALK_SPEED, input.getFloatOr("FrozenWalkSpeed", 0.0f));
            this.entityData.set(DATA_FROZEN_SWING, input.getFloatOr("FrozenSwing", 0.0f));
        }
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
            ChronoField field = findActiveContainingField(sl);
            if (field == null) return false;
            if (field.getShape() == FieldShape.BOX) {
                AABB inner = field.getBoundingBox().deflate(0.8, 0.0, 0.8);
                return !inner.contains(getX(), field.getCenter().y, getZ());
            }
            double maxR = Math.max(1.0, field.getRadius() - 0.8);
            return position().distanceToSqr(field.getCenter()) > maxR * maxR;
        }

        @Override
        public boolean canContinueToUse() {
            return canUse() && !getNavigation().isDone();
        }

        @Override
        public void start() {
            if (level() instanceof ServerLevel sl) {
                ChronoField field = findActiveContainingField(sl);
                if (field != null) {
                    Vec3 center = field.getCenter();
                    getNavigation().moveTo(center.x, center.y, center.z, 1.2);
                }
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
            if (isFrozenInStasis() || anchor == null || getTarget() != null || !(level() instanceof ServerLevel sl)) {
                return false;
            }
            ChronoField field = findActiveContainingField(sl);
            return field != null
                    && canDrainFluxIn(sl, field)
                    && field.contains(anchor.getX() + 0.5, anchor.getY() + 0.5, anchor.getZ() + 0.5)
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
            ChronoField field = findActiveContainingField(sl);
            if (field == null) {
                return null;
            }
            Vec3 center = field.getCenter();
            double maxR = Math.max(1.0, field.getRadius() - 1.0);
            for (int i = 0; i < 6; i++) {
                Vec3 pos = DefaultRandomPos.getPosTowards(mob, (int) Math.ceil(Math.min(maxR, 8.0)), 4, center, Math.PI * 0.5);
                if (pos != null && field.contains(pos.x, pos.y + getBbHeight() * 0.5, pos.z)) {
                    return pos;
                }
            }
            return center;
        }
    }
}
