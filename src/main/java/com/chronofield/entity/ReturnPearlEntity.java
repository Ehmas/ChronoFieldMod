package com.chronofield.entity;

import com.chronofield.feature.ReturnPearls;
import com.chronofield.registry.ModRegistry;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.HitResult;

/** A thrown Return Pearl. What it does on landing belongs to the thrower's run, see {@link ReturnPearls}. */
public class ReturnPearlEntity extends ThrowableItemProjectile {
    public ReturnPearlEntity(EntityType<? extends ReturnPearlEntity> type, Level level) {
        super(type, level);
    }

    public ReturnPearlEntity(Level level, LivingEntity thrower, ItemStack stack) {
        super(ModRegistry.RETURN_PEARL_ENTITY, thrower, level, stack);
    }

    @Override
    protected Item getDefaultItem() {
        return ModRegistry.RETURN_PEARL_ITEM;
    }

    @Override
    protected void onHit(HitResult result) {
        super.onHit(result);
        if (this.level() instanceof ServerLevel && !this.isRemoved()) {
            ReturnPearls.land(this);
            this.discard();
        }
    }

    // The throw and the return stay in one dimension, so the pearl flies past portals
    @Override
    public boolean canUsePortal(boolean ignorePassenger) {
        return false;
    }
}
