package com.chronofield.feature;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.entity.ReturnPearlEntity;
import com.chronofield.mixin.AbstractArrowAccessor;
import com.chronofield.mixin.ProjectileAccessor;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/**
 * High-performance primitive ring-buffer history for projectiles ONLY (never mobs or players).
 * Lets the Recall Rod pull flying or stuck projectiles back along their exact recorded trajectory
 * so they strike and damage their original shooter (or hit blocks/buttons along the reverse path).
 *
 * Allocation-free on steady ticks: each Trail stores packed XYZ doubles in a flat array.
 */
public final class ProjectileHistory {
    public static final int MAX_FRAMES = 100; // 5 seconds at 20 TPS
    public static final int MAX_TRACKED_PER_LEVEL = 256;
    private static final int IDLE_PRUNE_TICKS = 100; // 5s after stopping
    private static final double MIN_MOVE_SQ = 1.0E-6;
    private static final double RECALL_RANGE = 24.0;
    private static final double RECALL_RANGE_SQ = RECALL_RANGE * RECALL_RANGE;
    private static final double LOOK_CONE_COS = 0.90; // ~25 degrees

    /** Flat ring buffer storing up to MAX_FRAMES XYZ positions without allocating Vec3 objects. */
    public static final class Trail {
        final UUID id;
        final double[] coords = new double[MAX_FRAMES * 3];
        int head = 0;   // next write index
        int count = 0;  // valid frames (0..MAX_FRAMES)
        int idleTicks = 0;
        double lastSpeed = 1.6;
        boolean originalNoGravity = false;
        boolean recalling = false;
        int recallStepsDone = 0;
        @Nullable UUID recallerId;
        double lastStepX = 0.0, lastStepY = 0.0, lastStepZ = 0.0;

        public Trail(UUID id, double x, double y, double z, boolean noGravity) {
            this.id = id;
            this.originalNoGravity = noGravity;
            push(x, y, z, 0.0);
        }

        public int frameCount() {
            return count;
        }

        public boolean push(double x, double y, double z, double speed) {
            if (count > 0) {
                int lastIdx = (head - 1 + MAX_FRAMES) % MAX_FRAMES;
                int base = lastIdx * 3;
                double dx = x - coords[base];
                double dy = y - coords[base + 1];
                double dz = z - coords[base + 2];
                if (dx * dx + dy * dy + dz * dz < MIN_MOVE_SQ) {
                    idleTicks++;
                    return false;
                }
            }
            int base = head * 3;
            coords[base] = x;
            coords[base + 1] = y;
            coords[base + 2] = z;
            head = (head + 1) % MAX_FRAMES;
            if (count < MAX_FRAMES) count++;
            idleTicks = 0;
            if (speed > 0.05) lastSpeed = speed;
            return true;
        }

        /** Pops the most recent recorded coordinate into {@code out[0..2]}; returns false if empty. */
        public boolean popLatest(double[] out) {
            if (count <= 0) return false;
            head = (head - 1 + MAX_FRAMES) % MAX_FRAMES;
            int base = head * 3;
            out[0] = coords[base];
            out[1] = coords[base + 1];
            out[2] = coords[base + 2];
            count--;
            return true;
        }
    }

    private static final Map<ServerLevel, Map<UUID, Trail>> BY_LEVEL = new WeakHashMap<>();
    /** Global set of currently-recalling projectile UUIDs for O(1) skip in TemporalTickScheduler. */
    private static final Map<UUID, Boolean> RECALLING_IDS = new HashMap<>();
    private static volatile boolean anyRecalling = false;
    private static final double[] SCRATCH_XYZ = new double[3];

    private ProjectileHistory() {}

    public static boolean anyRecalling() {
        return anyRecalling;
    }

    public static boolean isRecalling(UUID entityId) {
        return anyRecalling && RECALLING_IDS.containsKey(entityId);
    }

    public static int trackedCount(ServerLevel level) {
        Map<UUID, Trail> map = BY_LEVEL.get(level);
        return map == null ? 0 : map.size();
    }

    public static void onProjectileLoaded(ServerLevel level, Projectile projectile) {
        if (projectile.isRemoved() || projectile.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return;
        if (projectile instanceof FishingHook || projectile instanceof ThrownEnderpearl
                || projectile instanceof ReturnPearlEntity) return;
        Map<UUID, Trail> trails = BY_LEVEL.computeIfAbsent(level, k -> new HashMap<>());
        UUID id = projectile.getUUID();
        if (trails.containsKey(id)) return;
        if (trails.size() >= MAX_TRACKED_PER_LEVEL) {
            evictOldestIdle(trails);
            if (trails.size() >= MAX_TRACKED_PER_LEVEL) return;
        }
        trails.put(id, new Trail(id, projectile.getX(), projectile.getY(), projectile.getZ(), projectile.isNoGravity()));
    }

    private static void evictOldestIdle(Map<UUID, Trail> trails) {
        UUID bestKey = null;
        int bestIdle = -1;
        for (Trail t : trails.values()) {
            if (t.recalling) continue;
            if (t.idleTicks > bestIdle) {
                bestIdle = t.idleTicks;
                bestKey = t.id;
            }
        }
        if (bestKey != null) {
            trails.remove(bestKey);
        }
    }

    public static void tickLevel(ServerLevel level) {
        Map<UUID, Trail> trails = BY_LEVEL.get(level);
        if (trails == null || trails.isEmpty()) return;

        long gameTime = level.getGameTime();
        Iterator<Map.Entry<UUID, Trail>> it = trails.entrySet().iterator();
        while (it.hasNext()) {
            Trail trail = it.next().getValue();
            Entity e = level.getEntity(trail.id);
            if (!(e instanceof Projectile proj) || !proj.isAlive() || proj.isRemoved()) {
                clearRecallingFlag(trail);
                it.remove();
                continue;
            }
            if (trail.recalling) {
                boolean done = stepRecall(level, proj, trail, gameTime);
                if (done) {
                    clearRecallingFlag(trail);
                    it.remove();
                }
                continue;
            }
            // Don't bloat idle counter while frozen inside Stasis; just wait cleanly
            ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
            boolean frozen = mgr != null && (mgr.isEntityInLocalStasis(trail.id)
                    || mgr.getPhaseShiftPhysics().isLockedInStasis(trail.id));
            if (frozen) continue;

            double speed = proj.getDeltaMovement().length();
            boolean moved = trail.push(proj.getX(), proj.getY(), proj.getZ(), speed);
            if (!moved && trail.idleTicks >= IDLE_PRUNE_TICKS) {
                it.remove();
            }
        }
    }

    /** Finds the best tracked projectile in the player's look cone and begins reverse playback. */
    public static boolean tryRecall(ServerPlayer player) {
        ServerLevel level = player.level();
        Map<UUID, Trail> trails = BY_LEVEL.get(level);
        if (trails == null || trails.isEmpty()) return false;

        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle().normalize();

        Trail bestTrail = null;
        Projectile bestProj = null;
        double bestScore = Double.MAX_VALUE;

        for (Trail trail : trails.values()) {
            if (trail.recalling || trail.count < 3) continue;
            Entity e = level.getEntity(trail.id);
            if (!(e instanceof Projectile proj) || !proj.isAlive() || proj.isRemoved()) continue;
            if (proj instanceof FishingHook || proj instanceof ThrownEnderpearl) continue;
            if (proj.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) continue;
            if (proj.getOwner() instanceof Player owner && owner != player && !player.canHarmPlayer(owner)) continue;

            Vec3 to = proj.position().subtract(eye);
            double distSq = to.lengthSqr();
            if (distSq > RECALL_RANGE_SQ || distSq < 0.01) continue;
            double dist = Math.sqrt(distSq);
            double dot = (to.x * look.x + to.y * look.y + to.z * look.z) / dist;
            if (dot < LOOK_CONE_COS) continue;

            // Reject projectiles behind solid walls
            BlockHitResult clip = level.clip(new ClipContext(eye, proj.position(),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
            if (clip.getType() != HitResult.Type.MISS
                    && clip.getLocation().distanceToSqr(proj.position()) > 1.0) {
                continue;
            }

            // Favor closer + better-centered targets
            double score = dist * (1.2 - dot);
            if (score < bestScore) {
                bestScore = score;
                bestTrail = trail;
                bestProj = proj;
            }
        }

        if (bestTrail == null || bestProj == null) return false;
        startRecall(level, bestProj, bestTrail, player);
        return true;
    }

    /** Public helper for GameTests and RecallRodItem to begin recalling a specific tracked projectile. */
    public static boolean startRecallFor(ServerLevel level, Projectile proj, ServerPlayer recaller) {
        Map<UUID, Trail> trails = BY_LEVEL.get(level);
        if (trails == null) return false;
        Trail trail = trails.get(proj.getUUID());
        if (trail == null || trail.recalling || trail.count < 2) return false;
        startRecall(level, proj, trail, recaller);
        return true;
    }

    private static void startRecall(ServerLevel level, Projectile proj, Trail trail, ServerPlayer recaller) {
        ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
        if (mgr != null) {
            if (mgr.isEntityInLocalStasis(trail.id)) {
                mgr.releaseLocalEntityStasis(trail.id);
            }
            trail.originalNoGravity = mgr.getPhaseShiftPhysics().getOriginalNoGravity(proj);
            mgr.getPhaseShiftPhysics().releaseControlToRewind(trail.id);
        } else {
            trail.originalNoGravity = proj.isNoGravity();
        }
        if (proj instanceof AbstractArrow arrow) {
            ((AbstractArrowAccessor) arrow).chronofield$setInGround(false);
        }
        // Never reassign ownership of Tridents/EnderPearls/FishingHooks (prevents Trident theft & pearl hijacking!)
        if (!(proj instanceof ThrownTrident) && !(proj instanceof ThrownEnderpearl) && !(proj instanceof FishingHook)) {
            proj.setOwner(recaller);
        }
        ((ProjectileAccessor) proj).chronofield$setLastDeflectedBy(null);
        proj.setNoGravity(true);
        proj.setDeltaMovement(Vec3.ZERO);
        proj.needsSync = true;
        proj.syncVelocity = true;

        trail.recalling = true;
        trail.recallStepsDone = 0;
        trail.recallerId = recaller.getUUID();
        RECALLING_IDS.put(trail.id, Boolean.TRUE);
        anyRecalling = true;

        level.sendParticles(ParticleTypes.REVERSE_PORTAL, proj.getX(), proj.getY(), proj.getZ(),
                10, 0.2, 0.2, 0.2, 0.04);
        level.playSound(null, proj.getX(), proj.getY(), proj.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.9f, 0.55f);
    }

    /** Steps a recalling projectile back by one recorded frame. Returns true when recall finishes. */
    private static boolean stepRecall(ServerLevel level, Projectile proj, Trail trail, long gameTime) {
        Vec3 from = proj.position();
        if (!trail.popLatest(SCRATCH_XYZ)) {
            finishRecallRelease(proj, trail);
            return true;
        }
        Vec3 to = new Vec3(SCRATCH_XYZ[0], SCRATCH_XYZ[1], SCRATCH_XYZ[2]);
        Vec3 step = to.subtract(from);
        if (step.lengthSqr() < MIN_MOVE_SQ) {
            if (!trail.popLatest(SCRATCH_XYZ)) {
                finishRecallRelease(proj, trail);
                return true;
            }
            to = new Vec3(SCRATCH_XYZ[0], SCRATCH_XYZ[1], SCRATCH_XYZ[2]);
            step = to.subtract(from);
        }

        trail.recallStepsDone++;
        Vec3 dir = step.lengthSqr() > 1.0E-6 ? step.normalize() : Vec3.ZERO;
        if (step.lengthSqr() > 1.0E-6) {
            trail.lastStepX = dir.x;
            trail.lastStepY = dir.y;
            trail.lastStepZ = dir.z;
        }

        double hitSpeed = Math.max(1.6, trail.lastSpeed);
        ServerPlayer recaller = trail.recallerId != null ? level.getServer().getPlayerList().getPlayer(trail.recallerId) : null;

        // 1. Check entity hits along reverse path (explicitly INCLUDING original shooter!)
        if (step.lengthSqr() > 1.0E-6) {
            AABB sweep = new AABB(from, to).inflate(0.35);
            EntityHitResult entityHit = ProjectileUtil.getEntityHitResult(
                    level, proj, from, to, sweep,
                    target -> isValidRecallTarget(proj, target, recaller, trail.recallStepsDone)
            );
            if (entityHit != null) {
                Vec3 hitPos = entityHit.getLocation();
                proj.setPos(hitPos);
                proj.setOldPosAndRot();
                proj.setNoGravity(trail.originalNoGravity);
                proj.setDeltaMovement(dir.scale(hitSpeed));
                orientAlong(proj, dir);
                proj.needsSync = true;
                proj.syncVelocity = true;
                ((ProjectileAccessor) proj).chronofield$invokeOnHit(entityHit);
                level.sendParticles(ParticleTypes.CRIT, hitPos.x, hitPos.y, hitPos.z, 8, 0.15, 0.15, 0.15, 0.1);
                return true;
            }
        }

        // 2. Check block hits after first 2 ticks so wall-pulled arrows don't immediately re-stick
        if (trail.recallStepsDone > 2 && step.lengthSqr() > 1.0E-6) {
            BlockHitResult blockHit = level.clip(new ClipContext(
                    from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, proj));
            if (blockHit.getType() == HitResult.Type.BLOCK) {
                Vec3 hitPos = blockHit.getLocation();
                proj.setPos(hitPos);
                proj.setOldPosAndRot();
                proj.setNoGravity(trail.originalNoGravity);
                proj.setDeltaMovement(dir.scale(hitSpeed));
                orientAlong(proj, dir);
                proj.needsSync = true;
                proj.syncVelocity = true;
                ((ProjectileAccessor) proj).chronofield$invokeOnHit(blockHit);
                return true;
            }
        }

        // 3. Move along reverse trajectory
        proj.setPos(to);
        if (dir.lengthSqr() > 1.0E-6) {
            orientAlong(proj, dir);
        }
        proj.setDeltaMovement(Vec3.ZERO);
        proj.needsSync = true;
        proj.syncVelocity = true;

        if ((gameTime & 1L) == 0L) {
            level.sendParticles(ParticleTypes.REVERSE_PORTAL, to.x, to.y, to.z, 1, 0.04, 0.04, 0.04, 0.0);
        }

        if (trail.count <= 0) {
            finishRecallRelease(proj, trail);
            return true;
        }
        return false;
    }

    private static boolean isValidRecallTarget(Projectile proj, Entity target, @Nullable ServerPlayer recaller, int stepsDone) {
        if (!(target instanceof LivingEntity living) || !living.isAlive() || target.isSpectator()) return false;
        if (target instanceof Player p && p.isCreative()) return false;
        if (target.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return false;
        if (ModEnchantments.hasTemporalProtection(target)) return false;
        if (!((ProjectileAccessor) proj).chronofield$invokeCanHitEntity(target)) return false;
        if (recaller != null && target == recaller && stepsDone <= 3) return false;
        if (target instanceof Player other && (recaller == null || !recaller.canHarmPlayer(other))) return false;
        return true;
    }

    private static void finishRecallRelease(Projectile proj, Trail trail) {
        proj.setNoGravity(trail.originalNoGravity);
        double speed = Math.max(1.5, trail.lastSpeed);
        Vec3 out = new Vec3(trail.lastStepX, trail.lastStepY, trail.lastStepZ).scale(speed);
        proj.setDeltaMovement(out);
        proj.needsSync = true;
        proj.syncVelocity = true;
    }

    private static void orientAlong(Entity entity, Vec3 dir) {
        double horiz = Math.sqrt(dir.x * dir.x + dir.z * dir.z);
        float yRot = (float) (Math.atan2(dir.x, dir.z) * (180.0 / Math.PI));
        float xRot = (float) (Math.atan2(dir.y, horiz) * (180.0 / Math.PI));
        entity.setYRot(yRot);
        entity.setXRot(xRot);
        entity.yRotO = yRot;
        entity.xRotO = xRot;
    }

    public static void onEntityUnload(ServerLevel level, Projectile proj) {
        Map<UUID, Trail> trails = BY_LEVEL.get(level);
        if (trails == null) return;
        Trail trail = trails.remove(proj.getUUID());
        if (trail != null && trail.recalling) {
            proj.setNoGravity(trail.originalNoGravity);
            clearRecallingFlag(trail);
        }
    }

    private static void clearRecallingFlag(Trail trail) {
        if (trail.recalling) {
            trail.recalling = false;
            RECALLING_IDS.remove(trail.id);
            anyRecalling = !RECALLING_IDS.isEmpty();
        }
    }

    public static void clearLevel(ServerLevel level) {
        Map<UUID, Trail> removed = BY_LEVEL.remove(level);
        if (removed != null) {
            for (Trail t : removed.values()) {
                clearRecallingFlag(t);
            }
        }
    }

    public static void clearAll() {
        BY_LEVEL.clear();
        RECALLING_IDS.clear();
        anyRecalling = false;
    }
}
