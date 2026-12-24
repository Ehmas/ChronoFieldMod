package com.chronofield.feature;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.TimeMode;
import com.chronofield.registry.ModAdvancements;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRules;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Time Debt: a hit from an enchanted weapon on a creature that time holds still does not land now. It is
 * kept, and every kept hit lands at once, as one blow, when time runs for the creature again. Rewinding the
 * creature takes it back to before the hits, and they are gone.
 */
public final class TimeDebts {
    public static final int MAX_HITS = 16;
    private static final int MAX_DEBTORS = 128;
    public static final int VOLLEY_HITS = 5;

    private static final class Debt {
        final ResourceKey<Level> dimension;
        UUID attacker;
        DamageSource source;
        float damage;
        int hits;
        /** Sum of the horizontal directions from the creature back to each attacker. */
        double towardX;
        double towardZ;

        Debt(ResourceKey<Level> dimension) {
            this.dimension = dimension;
        }
    }

    private static final Map<UUID, Debt> DEBTS = new LinkedHashMap<>();
    /** Set while a debt lands, so the landing blow is not kept again. */
    private static boolean landing;

    private TimeDebts() {}

    /** From ALLOW_DAMAGE: false keeps the hit for later instead of letting it land. */
    public static boolean allowDamage(LivingEntity victim, DamageSource source, float amount) {
        if (landing || ParadoxEchoes.isEchoing() || EchoVials.isExecutingCloneAction()
                || amount <= 0.0f || !(victim.level() instanceof ServerLevel level)) return true;
        if (!(source.getEntity() instanceof ServerPlayer attacker) || attacker == victim) return true;
        if (victim.isInvulnerableTo(level, source)) return true;
        if (victim.getInvulnerableTime() > 10) return true;
        if (victim.isBlocking()) return true;
        if (victim instanceof Player p && (p.isCreative() || p.isSpectator() || !attacker.canHarmPlayer(p))) return true;
        if (!ModEnchantments.has(source.getWeaponItem(), ModEnchantments.TIME_DEBT) || !isHeld(level, victim)) return true;

        Debt debt = DEBTS.get(victim.getUUID());
        if (debt == null) {
            if (DEBTS.size() >= MAX_DEBTORS) return true;
            debt = new Debt(level.dimension());
            DEBTS.put(victim.getUUID(), debt);
        }
        if (debt.hits >= MAX_HITS) {
            attacker.sendOverlayMessage(Component.translatable("message.chronofield.time_debt_full", MAX_HITS));
            return false;
        }
        debt.attacker = attacker.getUUID();
        debt.source = source;
        debt.damage += amount;
        debt.hits++;
        double dx = attacker.getX() - victim.getX();
        double dz = attacker.getZ() - victim.getZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length > 1.0E-4) {
            debt.towardX += dx / length;
            debt.towardZ += dz / length;
        }

        double y = victim.getY() + victim.getBbHeight() * 0.5;
        level.sendParticles(ParticleTypes.ENCHANTED_HIT, victim.getX(), y, victim.getZ(), 4 + debt.hits, 0.3, 0.4, 0.3, 0.0);
        level.playSound(null, victim.getX(), y, victim.getZ(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS,
                0.8f, 0.6f + 0.08f * debt.hits);
        attacker.sendOverlayMessage(Component.translatable("message.chronofield.time_debt",
                debt.hits, MAX_HITS, String.format(Locale.ROOT, "%.1f", debt.damage)));
        return false;
    }

    /** Whether time holds this creature still, so that a Time Debt hit is kept. */
    public static boolean isHeld(ServerLevel level, LivingEntity entity) {
        if (entity.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) return false;
        if (ModEnchantments.hasTemporalProtection(entity)) return false;
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyActiveEffect()) return false;
        if (manager.isEntityInLocalStasis(entity.getUUID())) return true;
        ChronoFieldManager.ResolvedFieldState resolved = manager.resolveAt(
                entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ(), entity);
        return resolved.primaryField() != null && resolved.effectiveScale() <= 0.0
                && resolved.effectiveMode() != TimeMode.REWIND;
    }

    private static boolean isRewound(ServerLevel level, LivingEntity entity) {
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager == null || !manager.hasAnyFields()) return false;
        return manager.resolveAt(entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ(), entity)
                .effectiveMode() == TimeMode.REWIND;
    }

    public static void tick(MinecraftServer server) {
        if (DEBTS.isEmpty()) return;
        Iterator<Map.Entry<UUID, Debt>> it = DEBTS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Debt> entry = it.next();
            Debt debt = entry.getValue();
            ServerLevel level = server.getLevel(debt.dimension);
            if (level == null || !(level.getEntity(entry.getKey()) instanceof LivingEntity victim) || !victim.isAlive()
                    || (victim instanceof Player p && (p.isCreative() || p.isSpectator()))) {
                it.remove();
                continue;
            }
            if (isRewound(level, victim)) {
                it.remove();
                // Played back to before the hits: they never happened
                level.sendParticles(ParticleTypes.REVERSE_PORTAL, victim.getX(), victim.getY() + victim.getBbHeight() * 0.5,
                        victim.getZ(), 12, 0.3, 0.4, 0.3, 0.02);
                continue;
            }
            if (isHeld(level, victim)) continue;
            it.remove();
            land(level, victim, debt);
        }
    }

    private static void land(ServerLevel level, LivingEntity victim, Debt debt) {
        ServerPlayer attacker = level.getServer().getPlayerList().getPlayer(debt.attacker);
        if (victim instanceof Player vp) {
            if (attacker != null && !attacker.canHarmPlayer(vp)) return;
            if (attacker == null && !level.getGameRules().get(GameRules.PVP)) return;
        }
        // Keep physical mitigation (armor/shields) even if the attacker left the dimension or server
        DamageSource source = attacker != null && attacker.level() == level
                ? debt.source
                : new DamageSource(level.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE).getOrThrow(DamageTypes.MOB_ATTACK));
        landing = true;
        try {
            victim.setInvulnerableTime(0);
            victim.hurtServer(level, source, debt.damage);
        } finally {
            landing = false;
        }
        double toward = Math.sqrt(debt.towardX * debt.towardX + debt.towardZ * debt.towardZ);
        if (toward > 1.0E-4 && victim.isAlive()) {
            victim.knockback(Math.min(2.5, 0.3 + 0.15 * debt.hits), debt.towardX / toward, debt.towardZ / toward,
                    source, debt.damage);
        }

        double y = victim.getY() + victim.getBbHeight() * 0.5;
        level.sendParticles(ParticleTypes.CRIT, victim.getX(), y, victim.getZ(), 10 + 3 * debt.hits, 0.35, 0.45, 0.35, 0.35);
        level.sendParticles(ParticleTypes.SONIC_BOOM, victim.getX(), y, victim.getZ(), 1, 0.0, 0.0, 0.0, 0.0);
        level.playSound(null, victim.getX(), y, victim.getZ(), SoundEvents.PLAYER_ATTACK_CRIT, SoundSource.PLAYERS,
                1.0f, 0.7f);
        level.playSound(null, victim.getX(), y, victim.getZ(), SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.PLAYERS,
                1.0f, 0.5f);
        if (attacker != null && debt.hits >= VOLLEY_HITS) ModAdvancements.award(attacker, ModAdvancements.TIME_DEBT);
    }

    /** Whether a kept blow is landing right now: Paradox must not echo it. */
    public static boolean isLanding() {
        return landing;
    }

    /** How many hits the creature carries, for the tests. */
    public static int hitsOn(UUID victim) {
        Debt debt = DEBTS.get(victim);
        return debt == null ? 0 : debt.hits;
    }

    public static void forget(UUID entityId) {
        DEBTS.remove(entityId);
    }

    public static void clearAll() {
        DEBTS.clear();
    }
}
