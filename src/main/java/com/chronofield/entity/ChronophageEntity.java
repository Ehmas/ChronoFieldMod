package com.chronofield.entity;

import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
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
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;

/**
 * Chronophage: a small monster drawn by bent time. It crawls to the Chrono Anchor whose field called it,
 * eats the Temporal Flux in the capacitors next to that anchor, and bites players in its way. Time fields
 * cannot hold it (it is in chronofield:immune_entities). {@link com.chronofield.feature.ChronophageSpawner}
 * brings it, only to survival players.
 */
public class ChronophageEntity extends Monster {
    /** Flux it eats per second at the anchor, from all capacitors there together. */
    public static final double FLUX_PER_SECOND = 40.0;
    private static final double EAT_RANGE_SQR = 2.5 * 2.5;

    @Nullable
    private BlockPos anchor;

    public ChronophageEntity(EntityType<? extends ChronophageEntity> type, Level level) {
        super(type, level);
        this.xpReward = 5;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 16.0)
                .add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.ATTACK_DAMAGE, 3.0)
                .add(Attributes.FOLLOW_RANGE, 24.0);
    }

    @Override
    protected void registerGoals() {
        goalSelector.addGoal(1, new FloatGoal(this));
        goalSelector.addGoal(2, new MeleeAttackGoal(this, 1.1, false));
        goalSelector.addGoal(3, new SeekAnchorGoal());
        goalSelector.addGoal(5, new WaterAvoidingRandomStrollGoal(this, 0.8));
        goalSelector.addGoal(7, new LookAtPlayerGoal(this, Player.class, 8.0f));
        goalSelector.addGoal(8, new RandomLookAroundGoal(this));
        targetSelector.addGoal(1, new HurtByTargetGoal(this));
        targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(this, Player.class, true));
    }

    public void setAnchor(@Nullable BlockPos anchor) {
        this.anchor = anchor == null ? null : anchor.immutable();
    }

    @Nullable
    public BlockPos getAnchor() {
        return anchor;
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (anchor != null && tickCount % 20 == 0 && level() instanceof ServerLevel level) {
            eat(level);
        }
    }

    private void eat(ServerLevel level) {
        if (!level.isLoaded(anchor)) return;
        if (!(level.getBlockEntity(anchor) instanceof ChronoAnchorBlockEntity)) {
            anchor = null;
            return;
        }
        if (distanceToSqr(Vec3.atCenterOf(anchor)) > EAT_RANGE_SQR) return;
        double eaten = 0.0;
        for (Direction dir : Direction.values()) {
            if (eaten >= FLUX_PER_SECOND) break;
            BlockPos neighbor = anchor.relative(dir);
            if (!level.isLoaded(neighbor)) continue;
            if (level.getBlockEntity(neighbor) instanceof TemporalCapacitorBlockEntity capacitor) {
                eaten += capacitor.drainFlux(FLUX_PER_SECOND - eaten);
            }
        }
        if (eaten > 0.0) {
            level.sendParticles(ParticleTypes.REVERSE_PORTAL, anchor.getX() + 0.5, anchor.getY() + 1.0, anchor.getZ() + 0.5,
                    6, 0.3, 0.2, 0.3, 0.02);
            level.playSound(null, getX(), getY(), getZ(), SoundEvents.GENERIC_EAT.value(), SoundSource.HOSTILE, 0.6f, 0.7f);
        }
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        if (anchor != null) output.putLong("Anchor", anchor.asLong());
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        anchor = input.getLong("Anchor").map(BlockPos::of).orElse(null);
    }

    @Override
    protected SoundEvent getAmbientSound() {
        return SoundEvents.ENDERMITE_AMBIENT;
    }

    @Override
    protected SoundEvent getHurtSound(DamageSource source) {
        return SoundEvents.ENDERMITE_HURT;
    }

    @Override
    protected SoundEvent getDeathSound() {
        return SoundEvents.ENDERMITE_DEATH;
    }

    @Override
    protected void playStepSound(BlockPos pos, BlockState state) {
        playSound(SoundEvents.ENDERMITE_STEP, 0.15f, 0.8f);
    }

    /** Walks to the anchor while nothing else is to be done. */
    private final class SeekAnchorGoal extends Goal {
        SeekAnchorGoal() {
            setFlags(EnumSet.of(Flag.MOVE));
        }

        @Override
        public boolean canUse() {
            return anchor != null && getTarget() == null && distanceToSqr(Vec3.atCenterOf(anchor)) > EAT_RANGE_SQR;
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
}
