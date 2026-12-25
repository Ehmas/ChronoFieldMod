package com.chronofield.feature;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.entity.ReturnPearlEntity;
import com.chronofield.item.PhaseCaliperItem;
import com.chronofield.mixin.AbstractArrowAccessor;
import com.chronofield.mixin.ProjectileAccessor;
import com.chronofield.registry.ModAdvancements;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileDeflection;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Projectiles a player keeps waiting in the air, in local Stasis:
 * <ul>
 *   <li>Caught: a shield with Chrono Guard stopped them. They hang in front of the player and turn to
 *   where the player looks; raising the shield again throws them there. Left alone they drop.</li>
 *   <li>Delayed: arrows from a Delay bow or crossbow. The release key sends them on along their own
 *   path; left alone they go on their own. Sneaking, the same key marks a creature in view for the next
 *   unmarked arrow: on release a marked arrow flies at its own creature and follows it for a while.</li>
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
    /** How long a marked arrow keeps turning toward its creature after release. */
    public static final int HOMING_TICKS = 60;
    private static final double MIN_HOMING_SPEED = 2.0;
    /** Released marked arrows at once: a player cannot hold more than this many. */
    private static final int MAX_HOMING = 256;
    /** How often a player is shown the creatures their arrows are marked on. */
    private static final int MARK_SHOW_INTERVAL = 10;

    public enum MarkResult { MARKED, NO_ARROW, NO_TARGET }

    public enum Kind { CAUGHT, DELAYED }

    private static final class Held {
        @Nullable ResourceKey<Level> dimension;
        final List<UUID> caught = new ArrayList<>();
        final List<UUID> delayed = new ArrayList<>();
        /** Delayed arrow to the creature it is marked on. */
        final Map<UUID, UUID> marks = new HashMap<>();
        float aimYaw = Float.NaN;
        float aimPitch;

        List<UUID> of(Kind kind) {
            return kind == Kind.CAUGHT ? caught : delayed;
        }
    }

    private static final Map<UUID, Held> BY_PLAYER = new HashMap<>();

    /** A released marked arrow on its way to its creature. */
    private static final class Homing {
        final UUID arrow;
        final UUID target;
        final ResourceKey<Level> dimension;
        int ticksLeft = HOMING_TICKS;

        Homing(UUID arrow, UUID target, ResourceKey<Level> dimension) {
            this.arrow = arrow;
            this.target = target;
            this.dimension = dimension;
        }
    }

    private static final List<Homing> HOMING = new ArrayList<>();

    /** What a player blocking with a Chrono Guard shield does to a projectile; see EntityMixin. */
    public static final ProjectileDeflection CATCH = (projectile, entity, random, power) -> {
        if (entity instanceof ServerPlayer player) catchProjectile(player, projectile);
    };

    private HeldProjectiles() {}

    public static boolean canCatch(ServerPlayer player, Projectile projectile) {
        if (player.isSpectator() || !ModEnchantments.has(player.getItemBlockingWith(), ModEnchantments.CHRONO_GUARD)) {
            return false;
        }
        if (projectile instanceof net.minecraft.world.entity.projectile.FishingHook
                || projectile instanceof net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl
                || projectile instanceof ReturnPearlEntity
                || projectile instanceof net.minecraft.world.entity.projectile.arrow.ThrownTrident) {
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
        Vec3 desiredPos = eye.add(toward.normalize().scale(CATCH_DISTANCE));
        BlockHitResult clip = level.clip(new ClipContext(eye, desiredPos, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        Vec3 catchPos = clip.getType() == HitResult.Type.MISS
                ? desiredPos
                : eye.lerp(clip.getLocation(), 0.75);
        projectile.setPos(catchPos);
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        manager.applyLocalEntityStasis(projectile.getUUID(), HOLD_TICKS);
        aimAlongView(manager, player, projectile);
        Held held = held(player);
        ensureDimension(level.getServer(), held, level.dimension());
        held.caught.add(projectile.getUUID());
        level.sendParticles(ParticleTypes.SNOWFLAKE, projectile.getX(), projectile.getY(), projectile.getZ(),
                8, 0.15, 0.15, 0.15, 0.01);
        level.playSound(null, projectile.getX(), projectile.getY(), projectile.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 1.0f, 0.6f);
    }

    /** Holds an arrow just shot from a Delay weapon. */
    public static void onArrowShot(ServerLevel level, ServerPlayer player, AbstractArrow arrow) {
        if (!ModEnchantments.has(arrow.getWeaponItem(), ModEnchantments.DELAY)) return;
        if (arrow.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return;
        Held held = held(player);
        ensureDimension(level.getServer(), held, level.dimension());
        List<UUID> delayed = held.delayed;
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        if (delayed.size() >= MAX_PER_KIND) {
            UUID oldest = delayed.removeFirst();
            held.marks.remove(oldest);
            manager.releaseLocalEntityStasis(oldest);
        }
        manager.applyLocalEntityStasis(arrow.getUUID(), HOLD_TICKS);
        delayed.add(arrow.getUUID());
    }

    /**
     * Marks the creature the player looks at for their oldest unmarked delayed arrow. A creature may be
     * marked for several arrows.
     */
    public static MarkResult mark(ServerPlayer player) {
        Held held = BY_PLAYER.get(player.getUUID());
        if (held == null) return MarkResult.NO_ARROW;
        ServerLevel level = player.level();
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        prune(manager, level, held);
        UUID arrow = null;
        int number = 0;
        for (UUID id : held.delayed) {
            number++;
            if (!held.marks.containsKey(id)) {
                arrow = id;
                break;
            }
        }
        if (arrow == null) return MarkResult.NO_ARROW;
        LivingEntity target = lookedAt(level, player);
        if (target == null) return MarkResult.NO_TARGET;

        held.marks.put(arrow, target.getUUID());
        double y = target.getY() + target.getBbHeight() * 0.5;
        level.sendParticles(player, ParticleTypes.GLOW, true, false, target.getX(), y, target.getZ(),
                10, target.getBbWidth() * 0.4, target.getBbHeight() * 0.4, target.getBbWidth() * 0.4, 0.0);
        level.playSound(null, player.getX(), player.getEyeY(), player.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.7f, 1.2f + 0.05f * Math.min(number, 12));
        player.sendOverlayMessage(Component.translatable("message.chronofield.delay_marked",
                number, held.delayed.size(), target.getDisplayName()));
        return MarkResult.MARKED;
    }

    /** The creature under the player's crosshair, up to {@link #AIM_RANGE} and not behind a block. */
    @Nullable
    private static LivingEntity lookedAt(ServerLevel level, ServerPlayer player) {
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getLookAngle().scale(AIM_RANGE));
        BlockHitResult block = level.clip(new ClipContext(eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        if (block.getType() != HitResult.Type.MISS) end = block.getLocation();
        AABB area = player.getBoundingBox().expandTowards(end.subtract(eye)).inflate(1.0);
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(player, eye, end, area,
                e -> e instanceof LivingEntity living && living.isAlive() && !e.isSpectator() && e != player
                        && !(e instanceof Player other && (other.isCreative() || !player.canHarmPlayer(other)))
                        && !e.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                        && !ModEnchantments.hasTemporalProtection(e), eye.distanceToSqr(end));
        return hit != null && hit.getEntity() instanceof LivingEntity living ? living : null;
    }

    /**
     * Points a waiting arrow straight at the creature it is marked on, at no less than {@link #MIN_HOMING_SPEED}
     * so a weak shot still gets there, and has it keep after the creature once it flies.
     * @return false if the creature is gone
     */
    private static boolean aimAtMark(ChronoFieldManager manager, ServerLevel level, @Nullable ServerPlayer shooter,
                                     Entity arrow, UUID markedOn) {
        if (!(level.getEntity(markedOn) instanceof LivingEntity creature) || !creature.isAlive()
                || creature.isSpectator() || HOMING.size() >= MAX_HOMING) {
            return false;
        }
        if (creature.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                || ModEnchantments.hasTemporalProtection(creature)) {
            return false;
        }
        if (creature instanceof Player p && (p.isCreative() || (shooter != null && !shooter.canHarmPlayer(p)))) {
            return false;
        }
        Vec3 dir = center(creature).subtract(arrow.position());
        if (dir.lengthSqr() < 1.0E-4) return false;
        double speed = Math.max(MIN_HOMING_SPEED, manager.getPhaseShiftPhysics().getStoredVelocity(arrow.getUUID()).length());
        manager.getPhaseShiftPhysics().aimFrozenEntity(arrow, dir, speed);
        HOMING.add(new Homing(arrow.getUUID(), markedOn, level.dimension()));
        return true;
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
        Set<UUID> markedTargets = new HashSet<>();
        for (UUID id : ids) {
            Entity entity = level.getEntity(id);
            if (entity == null || !manager.isEntityInLocalStasis(id)) continue;
            UUID markedOn = kind == Kind.DELAYED ? held.marks.get(id) : null;
            if (markedOn != null && aimAtMark(manager, level, player, entity, markedOn)) {
                markedTargets.add(markedOn);
            } else if (target != null && entity instanceof Projectile projectile) {
                Vec3 dir = target.subtract(projectile.position());
                manager.getPhaseShiftPhysics().redirectFrozenEntity(projectile, dir.lengthSqr() < 1.0E-4 ? player.getLookAngle() : dir, 1.6);
                if (!(projectile instanceof net.minecraft.world.entity.projectile.arrow.ThrownTrident)
                        && !(projectile instanceof net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl)
                        && !(projectile instanceof net.minecraft.world.entity.projectile.FishingHook)) {
                    projectile.setOwner(player);
                }
                ((ProjectileAccessor) projectile).chronofield$setLastDeflectedBy(null);
            }
            manager.releaseLocalEntityStasis(id);
            released++;
        }
        ids.clear();
        if (kind == Kind.DELAYED) held.marks.clear();
        if (released > 0) {
            if (kind == Kind.CAUGHT) ModAdvancements.award(player, ModAdvancements.GUARD_THROW);
            else if (released >= 5) ModAdvancements.award(player, ModAdvancements.DELAY_VOLLEY);
            if (markedTargets.size() >= 3) ModAdvancements.award(player, ModAdvancements.MARKED_VOLLEY);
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
        if (!HOMING.isEmpty()) tickHoming(server);
        if (BY_PLAYER.isEmpty()) return;
        Iterator<Map.Entry<UUID, Held>> it = BY_PLAYER.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Held> entry = it.next();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            Held held = entry.getValue();
            if (player == null || !player.isAlive() || player.isSpectator()) {
                dropCaughtAndClear(server, held);
                it.remove();
                continue;
            }
            if (held.dimension != null && !held.dimension.equals(player.level().dimension())) {
                dropCaughtAndClear(server, held);
                it.remove();
                continue;
            }
            ChronoFieldManager manager = ChronoFieldManager.getIfPresent(player.level());
            if (manager == null) {
                held.caught.clear();
                held.delayed.clear();
                held.marks.clear();
                it.remove();
                continue;
            }
            prune(manager, player.level(), held);
            tickCaught(manager, player, held);
            if (!held.marks.isEmpty()) launchExpiringMarks(manager, player, player.level(), held);
            if (!held.marks.isEmpty() && server.getTickCount() % MARK_SHOW_INTERVAL == 0) showMarks(player, held);
            if (held.caught.isEmpty() && held.delayed.isEmpty()) it.remove();
        }
    }

    private static void prune(ChronoFieldManager manager, ServerLevel level, Held held) {
        prune(manager, level, held.delayed);
        prune(manager, level, held.caught);
        if (!held.marks.isEmpty()) {
            held.marks.keySet().retainAll(held.delayed);
        }
    }

    private static void prune(ChronoFieldManager manager, ServerLevel level, List<UUID> ids) {
        ids.removeIf(id -> !manager.isEntityInLocalStasis(id) || level.getEntity(id) == null);
    }

    /** A marked arrow whose wait runs out goes at its creature, as the release key would have sent it. */
    private static void launchExpiringMarks(ChronoFieldManager manager, ServerPlayer shooter, ServerLevel level, Held held) {
        Iterator<Map.Entry<UUID, UUID>> it = held.marks.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, UUID> mark = it.next();
            if (manager.getLocalStasisRemaining(mark.getKey()) > 1) continue;
            it.remove();
            Entity arrow = level.getEntity(mark.getKey());
            if (arrow != null) aimAtMark(manager, level, shooter, arrow, mark.getValue());
        }
    }

    /** A glint on each marked creature, for the player who marked it only. */
    private static void showMarks(ServerPlayer player, Held held) {
        ServerLevel level = player.level();
        Set<UUID> shown = new HashSet<>();
        for (UUID target : held.marks.values()) {
            if (!shown.add(target) || !(level.getEntity(target) instanceof LivingEntity creature) || !creature.isAlive()) continue;
            level.sendParticles(player, ParticleTypes.GLOW, true, false, creature.getX(), creature.getY() + creature.getBbHeight() + 0.3,
                    creature.getZ(), 2, 0.1, 0.05, 0.1, 0.0);
        }
    }

    private static void tickHoming(MinecraftServer server) {
        Iterator<Homing> it = HOMING.iterator();
        while (it.hasNext()) {
            Homing homing = it.next();
            ServerLevel level = server.getLevel(homing.dimension);
            if (level == null || --homing.ticksLeft < 0
                    || !(level.getEntity(homing.arrow) instanceof AbstractArrow arrow) || !arrow.isAlive()
                    || ((AbstractArrowAccessor) arrow).chronofield$isInGround()
                    || !(level.getEntity(homing.target) instanceof LivingEntity creature) || !creature.isAlive()
                    || ModEnchantments.hasTemporalProtection(creature)) {
                it.remove();
                continue;
            }
            if (ProjectileHistory.isRecalling(homing.arrow)) {
                it.remove();
                continue;
            }
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            // Held by a field on the way: it waits there, and may fly on later
            if (manager.getPhaseShiftPhysics().isLockedInStasis(homing.arrow) || manager.isEntityInLocalStasis(homing.arrow)) {
                continue;
            }
            Vec3 motion = arrow.getDeltaMovement();
            Vec3 toward = center(creature).subtract(arrow.position());
            if (toward.lengthSqr() < 1.0E-4) continue;
            double speed = Math.max(MIN_HOMING_SPEED, motion.length());
            // The arrow's own drop is put back each tick, so it flies straight at the creature
            arrow.setDeltaMovement(toward.normalize().scale(speed));
            arrow.needsSync = true;
            arrow.syncVelocity = true;
        }
    }

    private static Vec3 center(Entity entity) {
        return entity.getBoundingBox().getCenter();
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

    private static void ensureDimension(MinecraftServer server, Held held, ResourceKey<Level> dimension) {
        if (held.dimension != null && !held.dimension.equals(dimension)) {
            dropCaughtAndClear(server, held);
        }
        held.dimension = dimension;
    }

    private static void dropCaughtAndClear(@Nullable MinecraftServer server, Held held) {
        if (server != null && held.dimension != null) {
            ServerLevel oldLevel = server.getLevel(held.dimension);
            ChronoFieldManager mgr = oldLevel != null ? ChronoFieldManager.getIfPresent(oldLevel) : null;
            if (mgr != null) {
                for (UUID id : held.caught) {
                    mgr.getPhaseShiftPhysics().dropHeldMomentum(id);
                    mgr.releaseLocalEntityStasis(id);
                }
                for (UUID id : held.delayed) {
                    mgr.releaseLocalEntityStasis(id);
                }
            }
        }
        held.caught.clear();
        held.delayed.clear();
        held.marks.clear();
        held.dimension = null;
    }

    public static void forget(MinecraftServer server, UUID playerId) {
        Held removed = BY_PLAYER.remove(playerId);
        if (removed != null) {
            dropCaughtAndClear(server, removed);
        }
    }

    public static void clearAll() {
        BY_PLAYER.clear();
        HOMING.clear();
    }

    /** How many of a player's delayed arrows are marked, for the tests. */
    public static int markedCount(ServerPlayer player) {
        Held held = BY_PLAYER.get(player.getUUID());
        return held == null ? 0 : held.marks.size();
    }
}
