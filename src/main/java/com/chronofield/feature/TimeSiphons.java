package com.chronofield.feature;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Time Siphon weapon enchantment:
 * Striking a target slows the victim and any projectiles owned by it (0.35x for 2s)
 * while briefly accelerating the attacker (1.45x for 2s). Blocked by Temporal Ward / Immunity.
 */
public final class TimeSiphons {
    public static final int DURATION_TICKS = 40;
    public static final double VICTIM_SCALE = 0.35;
    public static final double ATTACKER_SCALE = 1.45;
    private static final double PROJECTILE_SCAN_RADIUS = 12.0;

    private static final Map<UUID, Long> SIPHONED_SHOOTERS = new HashMap<>();

    private TimeSiphons() {}

    public static void onDamaged(LivingEntity victim, DamageSource source, float damage, boolean blocked) {
        if (EchoVials.isExecutingCloneAction() || blocked || damage <= 0.0f
                || !victim.isAlive() || !(victim.level() instanceof ServerLevel level)) return;
        if (!(source.getEntity() instanceof ServerPlayer attacker) || attacker == victim) return;
        if (!ModEnchantments.has(source.getWeaponItem(), ModEnchantments.TIME_SIPHON)) return;
        if (victim.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES) || ModEnchantments.hasTemporalProtection(victim)) {
            return;
        }

        ChronoFieldManager manager = ChronoFieldManager.get(level);
        manager.applyEntityDilation(victim, VICTIM_SCALE, DURATION_TICKS);

        long now = level.getServer().getTickCount();
        long expiresAt = now + DURATION_TICKS;
        SIPHONED_SHOOTERS.put(victim.getUUID(), expiresAt);
        pruneExpired(now);

        // Slow existing in-flight projectiles owned by the siphoned target
        List<Projectile> projectiles = level.getEntitiesOfClass(Projectile.class,
                victim.getBoundingBox().inflate(PROJECTILE_SCAN_RADIUS),
                p -> !p.isRemoved()
                        && p.getOwner() == victim
                        && !p.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES));
        for (Projectile p : projectiles) {
            manager.applyEntityDilation(p, VICTIM_SCALE, DURATION_TICKS);
        }

        // Accelerate attacker with stolen time (only if still alive and in the same dimension)
        if (attacker.isAlive() && !attacker.isSpectator() && attacker.level() == level) {
            manager.applyEntityDilation(attacker, ATTACKER_SCALE, DURATION_TICKS);
        }

        level.sendParticles(ParticleTypes.END_ROD, victim.getX(), victim.getY() + victim.getBbHeight() * 0.5,
                victim.getZ(), 10, 0.3, 0.4, 0.3, 0.02);
        level.sendParticles(ParticleTypes.ELECTRIC_SPARK, attacker.getX(), attacker.getY() + attacker.getBbHeight() * 0.5,
                attacker.getZ(), 10, 0.3, 0.4, 0.3, 0.06);
        level.playSound(null, victim.getX(), victim.getY(), victim.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.7f, 0.7f);
    }

    public static void onProjectileSpawned(ServerLevel level, Projectile projectile) {
        if (SIPHONED_SHOOTERS.isEmpty() || projectile.isRemoved()) return;
        Entity owner = projectile.getOwner();
        if (owner == null || projectile.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return;
        long now = level.getServer().getTickCount();
        Long expires = SIPHONED_SHOOTERS.get(owner.getUUID());
        if (expires == null) return;
        if (expires <= now) {
            SIPHONED_SHOOTERS.remove(owner.getUUID());
            return;
        }
        int remaining = (int) Math.max(1L, Math.min(DURATION_TICKS, expires - now));
        ChronoFieldManager.get(level).applyEntityDilation(projectile, VICTIM_SCALE, remaining);
    }

    private static void pruneExpired(long now) {
        if (SIPHONED_SHOOTERS.size() < 32) return;
        Iterator<Map.Entry<UUID, Long>> it = SIPHONED_SHOOTERS.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue() <= now) {
                it.remove();
            }
        }
    }

    public static void forget(UUID playerId) {
        SIPHONED_SHOOTERS.remove(playerId);
    }

    public static void clearAll() {
        SIPHONED_SHOOTERS.clear();
    }
}
