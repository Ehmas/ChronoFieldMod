package com.chronofield.mixin;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.TimeMode;
import com.chronofield.mixin.AbstractArrowAccessor;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Optional;

/**
 * Enables projectile-only Kinetic Storage when punching/striking a frozen Projectile in Stasis
 * (since Arrows and most projectiles are non-pickable in vanilla Minecraft).
 * O(1) fast-path exit when no projectiles are frozen in Stasis (zero idle overhead!).
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplMixin {
    @Shadow
    public ServerPlayer player;

    @Inject(method = "handlePunch", at = @At("RETURN"))
    private void chronofield$onPunchFrozenProjectile(ServerboundPunchPacket packet, CallbackInfo ci) {
        if (this.player == null || this.player.isSpectator() || this.player.isDeadOrDying()) return;
        ServerLevel level = this.player.level();
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.getPhaseShiftPhysics().hasAnyFrozenProjectiles()
                || manager.isStasisFrozen(this.player.getUUID())) {
            return; // O(1) zero-overhead fast path!
        }

        Vec3 eye = this.player.getEyePosition();
        Vec3 look = this.player.getLookAngle();
        Vec3 farEnd = eye.add(look.scale(5.5));
        HitResult blockHit = level.clip(new ClipContext(eye, farEnd, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this.player));
        Vec3 end = blockHit.getType() != HitResult.Type.MISS ? blockHit.getLocation() : farEnd;
        AABB search = this.player.getBoundingBox().expandTowards(end.subtract(eye)).inflate(1.5);

        List<Projectile> projectiles = level.getEntitiesOfClass(Projectile.class, search,
                p -> !p.isRemoved()
                        && !(p instanceof AbstractArrow a && ((AbstractArrowAccessor) a).chronofield$isInGround())
                        && !p.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                        && (manager.getPhaseShiftPhysics().isLockedInStasis(p.getUUID())
                        || manager.isEntityInLocalStasis(p.getUUID())
                        || manager.resolveAt(p.getX(), p.getY() + p.getBbHeight() * 0.5, p.getZ(), p).effectiveMode() == TimeMode.STASIS));
        if (projectiles.isEmpty()) return;

        Projectile best = null;
        double bestDist = Double.MAX_VALUE;
        for (Projectile p : projectiles) {
            Optional<Vec3> hit = p.getBoundingBox().inflate(0.55).clip(eye, end);
            if (hit.isPresent()) {
                double d = eye.distanceToSqr(hit.get());
                if (d < bestDist) {
                    bestDist = d;
                    best = p;
                }
            }
        }
        if (best != null) {
            manager.getPhaseShiftPhysics().chargeFrozenProjectile(level, best, look, this.player);
        }
    }
}
