package com.chronofield.feature;

import com.chronofield.registry.ModEnchantments;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Rewind Arrow: a creature it hits is put back {@link #REWIND_TICKS} later to where it stood and how
 * healthy it was the moment before the arrow struck. Nothing is recorded in between: the hit itself
 * is the save point, so only marked creatures cost anything.
 */
public final class RewindMarks {
    public static final int REWIND_TICKS = 100;
    private static final int MAX_MARKS = 128;

    /** The state a creature goes back to. */
    public record Snapshot(Vec3 pos, float yRot, float xRot, float health) {
        public static Snapshot of(LivingEntity entity) {
            return new Snapshot(entity.position(), entity.getYRot(), entity.getXRot(), entity.getHealth());
        }
    }

    private record Mark(ResourceKey<Level> dimension, Snapshot snapshot, long dueTick) {
    }

    /** By creature, in the order they are due. A creature hit again keeps its first mark. */
    private static final Map<UUID, Mark> MARKS = new LinkedHashMap<>();

    private RewindMarks() {}

    public static void mark(ServerLevel level, LivingEntity entity, Snapshot snapshot) {
        if (ModEnchantments.hasTemporalProtection(entity)) return;
        if (MARKS.size() >= MAX_MARKS || MARKS.containsKey(entity.getUUID())) return;
        MARKS.put(entity.getUUID(), new Mark(level.dimension(), snapshot, level.getServer().getTickCount() + REWIND_TICKS));
        level.playSound(null, entity.getX(), entity.getY(), entity.getZ(), SoundEvents.AMETHYST_BLOCK_RESONATE,
                SoundSource.PLAYERS, 0.8f, 1.4f);
    }

    public static boolean isMarked(UUID entityId) {
        return MARKS.containsKey(entityId);
    }

    public static void tick(MinecraftServer server) {
        if (MARKS.isEmpty()) return;
        long now = server.getTickCount();
        boolean showPoints = now % 10L == 0L;
        Iterator<Map.Entry<UUID, Mark>> it = MARKS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Mark> entry = it.next();
            Mark mark = entry.getValue();
            ServerLevel level = server.getLevel(mark.dimension());
            if (mark.dueTick() > now) {
                // Shows where the creature will go back to
                if (showPoints && level != null) {
                    Vec3 p = mark.snapshot().pos();
                    level.sendParticles(ParticleTypes.REVERSE_PORTAL, p.x, p.y + 0.5, p.z, 3, 0.2, 0.4, 0.2, 0.0);
                }
                continue;
            }
            it.remove();
            if (level != null && level.getEntity(entry.getKey()) instanceof LivingEntity entity && entity.isAlive()
                    && !ModEnchantments.hasTemporalProtection(entity)) {
                rewind(level, entity, mark.snapshot());
            }
        }
    }

    private static void rewind(ServerLevel level, LivingEntity entity, Snapshot snapshot) {
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, entity.getX(), entity.getY() + entity.getBbHeight() * 0.5,
                entity.getZ(), 20, 0.3, 0.5, 0.3, 0.05);
        Vec3 p = snapshot.pos();
        entity.stopRiding();
        entity.teleportTo(p.x, p.y, p.z);
        entity.setYRot(snapshot.yRot());
        entity.setYHeadRot(snapshot.yRot());
        entity.setXRot(snapshot.xRot());
        entity.setDeltaMovement(Vec3.ZERO);
        entity.resetFallDistance();
        if (snapshot.health() > 0.0f) {
            entity.setHealth(Math.min(snapshot.health(), entity.getMaxHealth()));
        }
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, p.x, p.y + entity.getBbHeight() * 0.5, p.z, 20, 0.3, 0.5, 0.3, 0.05);
        level.playSound(null, p.x, p.y, p.z, SoundEvents.CHORUS_FRUIT_TELEPORT, SoundSource.NEUTRAL, 0.8f, 0.7f);
    }

    public static void clearAll() {
        MARKS.clear();
    }
}
