package com.chronofield.feature;

import com.chronofield.core.ChronoFieldTags;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.watch.PocketWatchRewinder;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Fast-Forward Arrow entity effect: for a short duration (3 seconds), advances active
 * status effects (Poison, Wither, Regeneration, buffs, etc.) and burning ticks at 4x speed
 * on the struck entity only — never ages blocks.
 */
public final class FastForwardEffects {
    private static final int MAX_TRACKED = 128;
    private static final int EXTRA_TICKS_PER_SERVER_TICK = 3; // 1 vanilla + 3 extra = 4x speed
    private static final DustParticleOptions AMBER_DUST = new DustParticleOptions(0xFFAA22, 0.9f);

    private static final class Entry {
        final ResourceKey<Level> dimension;
        int remainingTicks;

        Entry(ResourceKey<Level> dimension, int remainingTicks) {
            this.dimension = dimension;
            this.remainingTicks = remainingTicks;
        }
    }

    private static final Map<UUID, Entry> ACTIVE = new LinkedHashMap<>();

    private FastForwardEffects() {}

    public static void apply(ServerLevel level, LivingEntity target, int durationTicks) {
        if (!target.isAlive() || durationTicks <= 0) return;
        if (target.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return;
        if (ModEnchantments.hasTemporalProtection(target)) return;
        if (target instanceof ServerPlayer sp && sp.isSpectator()) return;

        UUID id = target.getUUID();
        Entry existing = ACTIVE.get(id);
        if (existing == null) {
            if (ACTIVE.size() >= MAX_TRACKED) return;
            ACTIVE.put(id, new Entry(level.dimension(), durationTicks));
        } else {
            existing.remainingTicks = Math.max(existing.remainingTicks, durationTicks);
        }

        level.sendParticles(AMBER_DUST, target.getX(), target.getY() + target.getBbHeight() * 0.5,
                target.getZ(), 14, 0.3, 0.5, 0.3, 0.05);
        level.playSound(null, target.getX(), target.getY(), target.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.9f, 1.8f);
    }

    public static boolean isActive(UUID entityId) {
        return ACTIVE.containsKey(entityId);
    }

    public static void tick(MinecraftServer server) {
        if (ACTIVE.isEmpty()) return;
        boolean spawnParticle = (server.getTickCount() & 3) == 0;
        Iterator<Map.Entry<UUID, Entry>> it = ACTIVE.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Entry> mapEntry = it.next();
            UUID id = mapEntry.getKey();
            Entry entry = mapEntry.getValue();
            ServerLevel level = server.getLevel(entry.dimension);
            if (level == null) {
                it.remove();
                continue;
            }
            LivingEntity target = resolveEntity(server, level, id);
            if (target == null || target.isRemoved() || !target.isAlive()
                    || target.level().dimension() != entry.dimension
                    || ModEnchantments.hasTemporalProtection(target)
                    || (target instanceof ServerPlayer sp && (sp.isSpectator() || PocketWatchRewinder.isProtected(sp.getUUID())))) {
                it.remove();
                continue;
            }

            // Fast-forward active status effects by 3 extra ticks (4x total rate)
            if (!target.getActiveEffects().isEmpty()) {
                List<MobEffectInstance> snapshot = new ArrayList<>(target.getActiveEffects());
                for (MobEffectInstance effect : snapshot) {
                    if (effect.isInfiniteDuration()) continue;
                    for (int step = 0; step < EXTRA_TICKS_PER_SERVER_TICK; step++) {
                        if (!target.isAlive() || target.getEffect(effect.getEffect()) != effect) break;
                        boolean aliveEffect = effect.tickServer(level, target, () -> {});
                        if (!aliveEffect) {
                            target.removeEffect(effect.getEffect());
                            break;
                        }
                    }
                    if (!target.isAlive()) break;
                }
            }

            // Fast-forward burning duration by 3 extra ticks (4x total rate)
            if (target.isAlive()) {
                int fire = target.getRemainingFireTicks();
                if (fire > 0) {
                    int nextFire = Math.max(0, fire - EXTRA_TICKS_PER_SERVER_TICK);
                    target.setRemainingFireTicks(nextFire);
                    if (fire >= 20 && (entry.remainingTicks % 7) == 0
                            && !(target instanceof ServerPlayer sp && sp.isCreative())) {
                        target.hurtServer(level, level.damageSources().onFire(), 1.0f);
                    }
                }
            }

            if (spawnParticle && target.isAlive()) {
                level.sendParticles(AMBER_DUST, target.getX(), target.getY() + target.getBbHeight() * 0.5,
                        target.getZ(), 2, 0.25, 0.4, 0.25, 0.02);
            }

            entry.remainingTicks--;
            if (entry.remainingTicks <= 0 || !target.isAlive()) {
                it.remove();
            }
        }
    }

    private static LivingEntity resolveEntity(MinecraftServer server, ServerLevel level, UUID id) {
        ServerPlayer player = server.getPlayerList().getPlayer(id);
        if (player != null) return player;
        return level.getEntity(id) instanceof LivingEntity living ? living : null;
    }

    public static void forget(UUID entityId) {
        ACTIVE.remove(entityId);
    }

    public static void clearAll() {
        ACTIVE.clear();
    }
}
