package com.chronofield.core;

import com.chronofield.registry.ModAdvancements;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ExplosionParticleInfo;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Explosions that reach a Stasis field wait there until time runs again in it.
 * <ul>
 *   <li>Centre inside Stasis: the whole explosion waits.</li>
 *   <li>Centre outside: everything outside goes off now, and the part inside the field waits.</li>
 * </ul>
 * When the field stops holding time (switched off, another mode, broken, expired), the explosion
 * resumes in full, or only inside that field for the second case. Held explosions live in memory:
 * a server restart drops them.
 */
public final class FrozenExplosions {
    public static final int MAX_PER_FIELD = 64;

    /** What ServerLevel#explode was called with, minus the source entity: it may be gone when the explosion resumes. */
    public record Call(Vec3 center, float radius, boolean fire, Level.ExplosionInteraction interaction,
                       @Nullable ParticleOptions smallParticles, @Nullable ParticleOptions largeParticles,
                       WeightedList<ExplosionParticleInfo> blockParticles, @Nullable Holder<SoundEvent> sound) {
    }

    /** One explosion in progress, kept on its ServerExplosion while it runs. */
    public static final class Context {
        private final Call call;
        /** Set while a partly frozen explosion resumes: it may only touch this field. */
        @Nullable
        private final ChronoField mask;
        private final List<ChronoField> frozenBy = new ArrayList<>(1);

        private Context(Call call, @Nullable ChronoField mask) {
            this.call = call;
            this.mask = mask;
        }
    }

    private record Held(Call call, @Nullable ChronoField mask) {
    }

    /** Handed from ServerLevel#explode to the ServerExplosion it builds next. Server thread only. */
    @Nullable
    private static Context nextContext;
    /** The field a resuming explosion is limited to, until that explosion starts. */
    @Nullable
    private static ChronoField replayMask;

    public static boolean hasReplayMask() {
        return replayMask != null;
    }

    private final Map<ChronoField, List<Held>> held = new IdentityHashMap<>();

    /**
     * Called at the start of ServerLevel#explode.
     *
     * @return true if the whole explosion is held, and must not go off now
     */
    public static boolean onExplode(ServerLevel level, Call call) {
        nextContext = null;
        ChronoField mask = replayMask;
        replayMask = null; // an explosion this one sets off is a new one
        if (mask != null) {
            nextContext = new Context(call, mask);
            return false;
        }
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasOperationalStasis()) return false;
        Vec3 c = call.center();
        ChronoField field = frozenFieldAt(manager, c.x, c.y, c.z, null);
        if (field != null && manager.getFrozenExplosions().hold(field, call, null)) {
            level.sendParticles(ParticleTypes.EXPLOSION, c.x, c.y, c.z, 1, 0.0, 0.0, 0.0, 0.0);
            ModAdvancements.awardNear(level, c, ModAdvancements.FROZEN_EXPLOSION);
            return true;
        }
        nextContext = new Context(call, null);
        return false;
    }

    /** Called when the ServerExplosion that ServerLevel#explode builds is created. */
    @Nullable
    public static Context takeContext() {
        Context context = nextContext;
        nextContext = null;
        return context;
    }

    /** Takes out the blocks the explosion may not break now. */
    public static void filterBlocks(ServerLevel level, @Nullable Context context, List<BlockPos> blocks) {
        if (context == null || blocks.isEmpty()) return;
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        blocks.removeIf(pos -> excluded(manager, context, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, null));
    }

    /** Takes out the entities the explosion may not hurt or push now. */
    public static List<Entity> filterEntities(ServerLevel level, @Nullable Context context, List<Entity> entities) {
        if (context == null || entities.isEmpty()) return entities;
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        List<Entity> kept = new ArrayList<>(entities.size());
        for (Entity e : entities) {
            if (!excluded(manager, context, e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ(), e)) kept.add(e);
        }
        return kept;
    }

    /** Called when the explosion is over: the fields that held part of it keep that part. */
    public static void afterExplode(ServerLevel level, @Nullable Context context) {
        if (context == null || context.frozenBy.isEmpty()) return;
        FrozenExplosions frozen = ChronoFieldManager.get(level).getFrozenExplosions();
        for (ChronoField field : context.frozenBy) {
            frozen.hold(field, context.call, field);
        }
        ModAdvancements.awardNear(level, context.call.center(), ModAdvancements.FROZEN_EXPLOSION);
    }

    private static boolean excluded(ChronoFieldManager manager, Context context, double x, double y, double z,
                                    @Nullable Entity entity) {
        if (context.mask != null) {
            // Resuming: only the field's own affected part is left to blow, and it must not be held twice
            if (!context.mask.contains(x, y, z) || frozenFieldAt(manager, x, y, z, entity) != null) {
                return true;
            }
            if (entity == null) {
                return !context.mask.affectsBlocks();
            }
            if (!context.mask.affectsEntity(entity)) return true;
            if (entity instanceof Player p && context.mask.isPlayerExempt(p)) return true;
            return context.mask.getMode() != TimeMode.ANOMALY && ModEnchantments.hasTemporalProtection(entity);
        }
        ChronoField field = frozenFieldAt(manager, x, y, z, entity);
        if (field == null) return false;
        if (context.frozenBy.contains(field)) return true;
        if (!manager.getFrozenExplosions().hasRoom(field)) return false;
        context.frozenBy.add(field);
        return true;
    }

    @Nullable
    private static ChronoField frozenFieldAt(ChronoFieldManager manager, double x, double y, double z, @Nullable Entity entity) {
        if (!manager.hasOperationalStasis()) return null;
        ChronoFieldManager.ResolvedFieldState state = manager.resolveAt(x, y, z, entity);
        return state.effectiveMode() == TimeMode.STASIS
                && state.primaryField() != null && state.primaryField().isEffectivelyStasis()
                ? state.primaryField() : null;
    }

    private boolean hasRoom(ChronoField field) {
        List<Held> list = held.get(field);
        return list == null || list.size() < MAX_PER_FIELD;
    }

    private boolean hold(ChronoField field, Call call, @Nullable ChronoField mask) {
        if (!hasRoom(field)) return false;
        held.computeIfAbsent(field, f -> new ArrayList<>(2)).add(new Held(call, mask));
        return true;
    }

    public int heldCount() {
        int count = 0;
        for (List<Held> list : held.values()) count += list.size();
        return count;
    }

    /** Lets go of the explosions whose field no longer holds time. Runs once per tick. */
    void tick(ChronoFieldManager manager, ServerLevel level) {
        if (held.isEmpty()) return;
        boolean flicker = level.getGameTime() % 20L == 0L;
        List<Held> due = null;
        Iterator<Map.Entry<ChronoField, List<Held>>> it = held.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<ChronoField, List<Held>> entry = it.next();
            ChronoField field = entry.getKey();
            boolean registered = manager.getField(field.getId()) == field;
            if (registered && field.isOperational() && field.getMode() == TimeMode.REWIND) {
                // Rewinding plays past the explosion: discard held blasts from the undone timeline
                it.remove();
                continue;
            }
            if (registered && (field.isPausedUnloadedChunk() || (field.isOperational() && field.isEffectivelyStasis()))) {
                if (flicker) {
                    for (Held h : entry.getValue()) {
                        if (h.mask() != null) continue;
                        Vec3 c = h.call().center();
                        level.sendParticles(ParticleTypes.EXPLOSION, c.x, c.y, c.z, 1, 0.0, 0.0, 0.0, 0.0);
                    }
                }
                continue;
            }
            List<Held> list = entry.getValue();
            it.remove();
            if (due == null) due = new ArrayList<>();
            due.addAll(list);
        }
        if (due == null) return;
        // Resumed explosions may be caught by another field, which adds to the map: run them after the loop
        for (Held h : due) {
            Call c = h.call();
            if (!level.hasChunkAt(BlockPos.containing(c.center()))) continue;
            replayMask = h.mask();
            try {
                level.explode(null, null, null, c.center().x, c.center().y, c.center().z, c.radius(), c.fire(),
                        c.interaction(), c.smallParticles(), c.largeParticles(), c.blockParticles(), c.sound());
            } finally {
                replayMask = null;
                nextContext = null;
            }
        }
    }

    public static void resetContext() {
        nextContext = null;
        replayMask = null;
    }

    void clear() {
        held.clear();
        nextContext = null;
        replayMask = null;
    }
}
