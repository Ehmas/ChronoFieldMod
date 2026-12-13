package com.chronofield.entity;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TimeMode;
import com.chronofield.item.ChronoOrbItem;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/**
 * Thrown Chrono Orb projectile that bursts into a temporary Stasis (0.0x) or Slow-Motion (0.15x)
 * ChronoField on impact, exempting the thrower and auto-expiring with zero background overhead.
 */
public class ChronoOrbEntity extends ThrowableItemProjectile {
    private boolean stasisMode = true;

    public ChronoOrbEntity(EntityType<? extends ChronoOrbEntity> type, Level level) {
        super(type, level);
    }

    public ChronoOrbEntity(Level level, LivingEntity thrower, ItemStack stack, boolean stasisMode) {
        super(ModRegistry.CHRONO_ORB_ENTITY, thrower, level, stack);
        this.stasisMode = stasisMode;
    }

    public ChronoOrbEntity(Level level, double x, double y, double z, ItemStack stack, boolean stasisMode) {
        super(ModRegistry.CHRONO_ORB_ENTITY, x, y, z, level, stack);
        this.stasisMode = stasisMode;
    }

    @Override
    protected Item getDefaultItem() {
        return ModRegistry.CHRONO_ORB_ITEM;
    }

    @Override
    protected void onHit(HitResult result) {
        super.onHit(result);
        if (this.level() instanceof ServerLevel serverLevel && !this.isRemoved()) {
            Vec3 hitPos = result.getLocation();
            Entity owner = this.getOwner();
            UUID exemptId = owner != null ? owner.getUUID() : null;

            if (this.stasisMode) {
                ChronoFieldManager.get(serverLevel).createTemporarySphereField(
                        hitPos,
                        ChronoOrbItem.STASIS_RADIUS,
                        TimeMode.STASIS,
                        0.0,
                        ChronoOrbItem.STASIS_DURATION_TICKS,
                        exemptId
                );
                serverLevel.sendParticles(ParticleTypes.SNOWFLAKE, hitPos.x, hitPos.y, hitPos.z, 28, 1.4, 1.4, 1.4, 0.04);
                serverLevel.playSound(null, hitPos.x, hitPos.y, hitPos.z,
                        SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.NEUTRAL, 1.0f, 0.55f);
            } else {
                ChronoFieldManager.get(serverLevel).createTemporarySphereField(
                        hitPos,
                        ChronoOrbItem.SLOW_RADIUS,
                        TimeMode.DILATION,
                        ChronoOrbItem.SLOW_SCALE,
                        ChronoOrbItem.SLOW_DURATION_TICKS,
                        exemptId
                );
                serverLevel.sendParticles(ParticleTypes.END_ROD, hitPos.x, hitPos.y, hitPos.z, 28, 1.6, 1.6, 1.6, 0.05);
                serverLevel.playSound(null, hitPos.x, hitPos.y, hitPos.z,
                        SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.NEUTRAL, 1.0f, 1.15f);
            }
            this.discard();
        }
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        super.addAdditionalSaveData(output);
        output.putBoolean("StasisMode", this.stasisMode);
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        super.readAdditionalSaveData(input);
        this.stasisMode = input.getBooleanOr("StasisMode", true);
    }
}
