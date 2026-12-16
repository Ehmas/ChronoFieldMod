package com.chronofield.feature;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.item.PhaseCaliperItem;
import com.chronofield.mixin.ProjectileAccessor;
import com.chronofield.registry.ModAdvancements;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileDeflection;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Projectiles a player keeps waiting in the air, in local Stasis:
 * <ul>
 *   <li>Caught: a shield with Chrono Guard stopped them. They hang in front of the player and turn to
 *   where the player looks; raising the shield again throws them there. Left alone they drop.</li>
 *   <li>Delayed: arrows from a Delay bow or crossbow. The release key sends them on along their own
 *   path; left alone they go on their own.</li>
 * </ul>
 * Both wait {@link #HOLD_TICKS} at most, and a player holds {@link #MAX_PER_KIND} of each.
 */
public final class HeldProjectiles {
    public static final int HOLD_TICKS = 600;
    public static final int MAX_PER_KIND = 32;
    private static final double CATCH_DISTANCE = 1.5;
    private static final double AIM_RANGE = 48.0;
    /** How far the view must turn, in degrees, before caught projectiles turn with it. */
    private static final float REAIM_DEGREES = 1.5f;

    public enum Kind { CAUGHT, DELAYED }

    private static final class Held {
        final List<UUID> caught = new ArrayList<>();
        final List<UUID> delayed = new ArrayList<>();
        float aimYaw = Float.NaN;
        float aimPitch;

        List<UUID> of(Kind kind) {
            return kind == Kind.CAUGHT ? caught : delayed;
        }
    }

    private static final Map<UUID, Held> BY_PLAYER = new HashMap<>();

    /** What a player blocking with a Chrono Guard shield does to a projectile; see EntityMixin. */
    public static final ProjectileDeflection CATCH = (projectile, entity, random, power) -> {
        if (entity instanceof ServerPlayer player) catchProjectile(player, projectile);
    };

    private HeldProjectiles() {}

    public static boolean canCatch(ServerPlayer player, Projectile projectile) {
        if (player.isSpectator() || !ModEnchantments.has(player.getItemBlockingWith(), ModEnchantments.CHRONO_GUARD)) {
            return false;
        }
        if (projectile.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return false;
        if (ChronoFieldManager.get(player.level()).isEntityInLocalStasis(projectile.getUUID())) return false;
        if (count(player, Kind.CAUGHT) >= MAX_PER_KIND) return false;
        // Same arc as the shield itself: only what comes at its front
        Vec3 to = projectile.position().subtract(player.position());
        Vec3 view = player.getViewVector(1.0f);
        return to.x * view.x + to.z * view.z >= 0.0;
    }

    private static void catchProjectile(ServerPlayer player, Projectile projectile) {
        ServerLevel level = player.level();
        Vec3 eye = player.getEyePosition();
        Vec3 toward = projectile.position().subtract(eye);
        if (toward.lengthSqr() < 1.0E-4) toward = player.getLookAngle();
        projectile.setPos(eye.add(toward.normalize().scale(CATCH_DISTANCE)));
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        manager.applyLocalEntityStasis(projectile.getUUID(), HOLD_TICKS);
        aimAlongView(manager, player, projectile);
        held(player).caught.add(projectile.getUUID());
        level.sendParticles(ParticleTypes.SNOWFLAKE, projectile.getX(), projectile.getY(), projectile.getZ(),
                8, 0.15, 0.15, 0.15, 0.01);
        level.playSound(null, projectile.getX(), projectile.getY(), projectile.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 1.0f, 0.6f);
    }

    /** Holds an arrow just shot from a Delay weapon. */
    public static void onArrowShot(ServerLevel level, ServerPlayer player, AbstractArrow arrow) {
        if (!ModEnchantments.has(arrow.getWeaponItem(), ModEnchantments.DELAY)) return;
        if (arrow.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return;
        List<UUID> delayed = held(player).delayed;
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        if (delayed.size() >= MAX_PER_KIND) {
            manager.releaseLocalEntityStasis(delayed.removeFirst());
        }
        manager.applyLocalEntityStasis(arrow.getUUID(), HOLD_TICKS);
        delayed.add(arrow.getUUID());
    }

    /** Sends a player's projectiles of one kind on their way. @return how many went */
    public static int release(ServerPlayer player, Kind kind) {
        Held held = BY_PLAYER.get(player.getUUID());
        if (held == null) return 0;
        List<UUID> ids = held.of(kind);
        if (ids.isEmpty()) return 0;
        ServerLevel level = player.level();
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        Vec3 target = kind == Kind.CAUGHT
                ? PhaseCaliperItem.computeAimTargetPoint(level, player, player.getEyePosition(), player.getLookAngle(), AIM_RANGE)
                : null;
        int released = 0;
        for (UUID id : ids) {
            Entity entity = level.getEntity(id);
            if (entity == null || !manager.isEntityInLocalStasis(id)) continue;
            if (target != null && entity instanceof Projectile projectile) {
                Vec3 dir = target.subtract(projectile.position());
                manager.getPhaseShiftPhysics().redirectFrozenEntity(projectile, dir.lengthSqr() < 1.0E-4 ? player.getLookAngle() : dir, 1.6);
                projectile.setOwner(player);
                ((ProjectileAccessor) projectile).chronofield$setLastDeflectedBy(null);
            }
            manager.releaseLocalEntityStasis(id);
            released++;
        }
        ids.clear();
        if (released > 0) {
            if (kind == Kind.CAUGHT) ModAdvancements.award(player, ModAdvancements.GUARD_THROW);
            else if (released >= 5) ModAdvancements.award(player, ModAdvancements.DELAY_VOLLEY);
            level.playSound(null, player.getX(), player.getEyeY(), player.getZ(),
                    SoundEvents.FIREWORK_ROCKET_LAUNCH, SoundSource.PLAYERS, 0.7f, 1.3f);
        }
        return released;
    }

    public static int count(ServerPlayer player, Kind kind) {
        Held held = BY_PLAYER.get(player.getUUID());
        return held == null ? 0 : held.of(kind).size();
    }

    /** Whether the player holds a weapon whose arrows wait for the release key. */
    public static boolean holdsDelayWeapon(ServerPlayer player) {
        return ModEnchantments.has(player.getItemInHand(InteractionHand.MAIN_HAND), ModEnchantments.DELAY)
                || ModEnchantments.has(player.getItemInHand(InteractionHand.OFF_HAND), ModEnchantments.DELAY);
    }

    public static void tick(MinecraftServer server) {
        if (BY_PLAYER.isEmpty()) return;
        Iterator<Map.Entry<UUID, Held>> it = BY_PLAYER.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Held> entry = it.next();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            Held held = entry.getValue();
            if (player != null) {
                ChronoFieldManager manager = ChronoFieldManager.get(player.level());
                prune(manager, player.level(), held.delayed);
                prune(manager, player.level(), held.caught);
                tickCaught(manager, player, held);
            }
            if (player == null || (held.caught.isEmpty() && held.delayed.isEmpty())) it.remove();
        }
    }

    private static void prune(ChronoFieldManager manager, ServerLevel level, List<UUID> ids) {
        ids.removeIf(id -> !manager.isEntityInLocalStasis(id) || level.getEntity(id) == null);
    }

    private static void tickCaught(ChronoFieldManager manager, ServerPlayer player, Held held) {
        if (held.caught.isEmpty()) return;
        boolean turned = Float.isNaN(held.aimYaw)
                || Math.abs(player.getYRot() - held.aimYaw) > REAIM_DEGREES
                || Math.abs(player.getXRot() - held.aimPitch) > REAIM_DEGREES;
        boolean follow = turned && (ModEnchantments.has(player.getMainHandItem(), ModEnchantments.CHRONO_GUARD)
                || ModEnchantments.has(player.getOffhandItem(), ModEnchantments.CHRONO_GUARD));
        if (follow) {
            held.aimYaw = player.getYRot();
            held.aimPitch = player.getXRot();
        }
        for (UUID id : held.caught) {
            Entity entity = player.level().getEntity(id);
            if (entity == null) continue;
            if (manager.getLocalStasisRemaining(id) <= 1) {
                // Its time ran out: it falls instead of flying at whatever the player looks at now
                manager.getPhaseShiftPhysics().dropHeldMomentum(id);
            } else if (follow) {
                aimAlongView(manager, player, entity);
            }
        }
    }

    private static void aimAlongView(ChronoFieldManager manager, ServerPlayer player, Entity projectile) {
        Vec3 target = player.getEyePosition().add(player.getLookAngle().scale(32.0));
        Vec3 dir = target.subtract(projectile.position());
        manager.getPhaseShiftPhysics().redirectFrozenEntity(projectile, dir.lengthSqr() < 1.0E-4 ? player.getLookAngle() : dir, 1.6);
    }

    private static Held held(ServerPlayer player) {
        return BY_PLAYER.computeIfAbsent(player.getUUID(), id -> new Held());
    }

    public static void forget(UUID playerId) {
        BY_PLAYER.remove(playerId);
    }

    public static void clearAll() {
        BY_PLAYER.clear();
    }
}
