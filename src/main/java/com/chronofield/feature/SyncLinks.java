package com.chronofield.feature;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Sync Arrow links: two living things share their flow of time. Whenever one runs at normal speed and
 * the other does not, the first borrows the other's time. Borrowed time is never counted as anyone's
 * own, so it cannot feed back and keep itself alive.
 */
public final class SyncLinks {
    public static final int MARK_TICKS = 200;
    public static final int LINK_TICKS = 160;
    private static final int MAX_LINKS = 128;
    private static final int THREAD_PARTICLES = 12;
    private static final double THREAD_MAX_DISTANCE_SQR = 64.0 * 64.0;
    private static final DustParticleOptions THREAD_DUST = new DustParticleOptions(0x55FFDD, 0.7f);

    private record Mark(LivingEntity target, int expiresAt) {}

    private static final class Link {
        final ServerLevel level;
        final LivingEntity first;
        final LivingEntity second;
        int remaining = LINK_TICKS;

        Link(ServerLevel level, LivingEntity first, LivingEntity second) {
            this.level = level;
            this.first = first;
            this.second = second;
        }

        boolean has(LivingEntity entity) {
            return first.getUUID().equals(entity.getUUID()) || second.getUUID().equals(entity.getUUID());
        }
    }

    // Keyed by the shooter's UUID, or by the dimension for arrows without an owner (dispensers)
    private static final Map<Object, Mark> MARKS = new HashMap<>();
    private static final List<Link> LINKS = new ArrayList<>();

    private SyncLinks() {}

    public static void hit(ServerLevel level, @Nullable Entity shooter, LivingEntity target) {
        if (target == shooter || !canLink(target) || isLinked(target)) return;
        Object key = shooter != null ? shooter.getUUID() : level.dimension();
        int now = level.getServer().getTickCount();
        Mark mark = MARKS.get(key);
        LivingEntity other = mark != null && mark.expiresAt > now ? mark.target : null;

        if (other == null || other.getUUID().equals(target.getUUID())
                || other.level() != level || !canLink(other) || isLinked(other)) {
            MARKS.put(key, new Mark(target, now + MARK_TICKS));
            if (shooter instanceof ServerPlayer player) {
                player.sendOverlayMessage(Component.translatable("message.chronofield.sync_marked", target.getName()));
            }
            return;
        }
        if (LINKS.size() >= MAX_LINKS) return;
        MARKS.remove(key);
        LINKS.add(new Link(level, other, target));

        Component message = Component.translatable("message.chronofield.sync_linked", other.getName(), target.getName());
        for (Entity notified : new Entity[] {shooter, other, target}) {
            if (notified == null || notified.level() != level) continue;
            if (notified instanceof ServerPlayer player) player.sendOverlayMessage(message);
            level.playSound(null, notified.getX(), notified.getY(), notified.getZ(),
                    SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.9f, 1.3f);
        }
    }

    /** The time a linked entity borrows, or NaN to leave it on its own. */
    public static double borrowedScale(double own, double partner) {
        return !Double.isNaN(own) && !isAbnormal(own) && isAbnormal(partner) ? partner : Double.NaN;
    }

    private static boolean isAbnormal(double scale) {
        return Math.abs(scale - 1.0) > 0.01;
    }

    private static boolean canLink(LivingEntity entity) {
        return entity.isAlive() && !entity.isSpectator()
                && !entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                && !ModEnchantments.hasTemporalProtection(entity);
    }

    private static boolean isLinked(LivingEntity entity) {
        for (Link link : LINKS) {
            if (link.has(entity)) return true;
        }
        return false;
    }

    public static void tick(MinecraftServer server) {
        if (!MARKS.isEmpty()) {
            int now = server.getTickCount();
            MARKS.values().removeIf(mark -> mark.expiresAt <= now);
        }
        for (int i = LINKS.size() - 1; i >= 0; i--) {
            Link link = LINKS.get(i);
            ChronoFieldManager manager = ChronoFieldManager.getIfPresent(link.level);
            if (manager == null) {
                LINKS.remove(i);
                continue;
            }
            // Leaving (unload, disconnect, another dimension) removes the entity or moves it out of the level
            if (--link.remaining <= 0 || !canLink(link.first) || !canLink(link.second)
                    || link.first.level() != link.level || link.second.level() != link.level) {
                manager.clearLinkedTime(link.first);
                manager.clearLinkedTime(link.second);
                LINKS.remove(i);
                continue;
            }
            double first = manager.ownTimeScale(link.first);
            double second = manager.ownTimeScale(link.second);
            follow(manager, link.first, borrowedScale(first, second), link.remaining);
            follow(manager, link.second, borrowedScale(second, first), link.remaining);
            if (server.getTickCount() % 4 == 0) drawThread(link);
        }
    }

    private static void follow(ChronoFieldManager manager, LivingEntity entity, double scale, int remaining) {
        if (Double.isNaN(scale)) {
            manager.clearLinkedTime(entity);
        } else {
            manager.setLinkedTime(entity, scale, remaining);
        }
    }

    private static void drawThread(Link link) {
        Vec3 from = link.first.position().add(0.0, link.first.getBbHeight() * 0.5, 0.0);
        Vec3 to = link.second.position().add(0.0, link.second.getBbHeight() * 0.5, 0.0);
        double distanceSqr = from.distanceToSqr(to);
        if (distanceSqr > THREAD_MAX_DISTANCE_SQR) return;
        int points = Math.min(THREAD_PARTICLES, 1 + (int) (Math.sqrt(distanceSqr) * 2.0));
        for (int i = 1; i <= points; i++) {
            Vec3 at = from.lerp(to, i / (points + 1.0));
            link.level.sendParticles(THREAD_DUST, at.x, at.y, at.z, 1, 0.0, 0.0, 0.0, 0.0);
        }
    }

    public static void forget(UUID playerId) {
        MARKS.remove(playerId);
        MARKS.values().removeIf(mark -> mark.target.getUUID().equals(playerId));
        for (int i = LINKS.size() - 1; i >= 0; i--) {
            Link link = LINKS.get(i);
            if (link.first.getUUID().equals(playerId) || link.second.getUUID().equals(playerId)) {
                ChronoFieldManager manager = ChronoFieldManager.getIfPresent(link.level);
                if (manager != null) {
                    manager.clearLinkedTime(link.first);
                    manager.clearLinkedTime(link.second);
                }
                LINKS.remove(i);
            }
        }
    }

    public static void clearLevel(ServerLevel level) {
        MARKS.entrySet().removeIf(entry -> entry.getKey().equals(level.dimension())
                || entry.getValue().target.level() == level);
        for (int i = LINKS.size() - 1; i >= 0; i--) {
            Link link = LINKS.get(i);
            if (link.level == level) {
                ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
                if (manager != null) {
                    manager.clearLinkedTime(link.first);
                    manager.clearLinkedTime(link.second);
                }
                LINKS.remove(i);
            }
        }
    }

    public static void clearAll() {
        MARKS.clear();
        LINKS.clear();
    }
}
