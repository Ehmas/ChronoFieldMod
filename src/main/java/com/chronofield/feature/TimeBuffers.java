package com.chronofield.feature;

import com.chronofield.mixin.LivingEntityAccessor;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import com.chronofield.watch.PocketWatchRewinder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Time Buffer (chestplate enchantment): splits sudden high incoming damage so 50% lands immediately
 * and the post-mitigation other 50% drains smoothly over 4 seconds (80 ticks, every 10 ticks).
 * Eating/healing or rewinding with Pocket Watch / Time Lock clears the buffered damage in time.
 */
public final class TimeBuffers {
    public static final int DURATION_TICKS = 80;
    public static final int DRAIN_INTERVAL_TICKS = 10;
    public static final float MIN_SPLIT_DAMAGE = 2.0f;
    public static final float MAX_PENDING_DAMAGE = 60.0f;
    private static final float MIN_SLICE = 0.01f;
    private static final ResourceKey<DamageType> TEMPORAL_DRAIN_TYPE =
            ResourceKey.create(Registries.DAMAGE_TYPE, ModRegistry.id("temporal_drain"));

    private static final class BufferEntry {
        float pendingDamage;
        int ticksRemaining;
        int nextDrainCountdown;
        int actionBarCooldown;

        BufferEntry(float initialDamage) {
            this.pendingDamage = Math.min(MAX_PENDING_DAMAGE, initialDamage);
            this.ticksRemaining = DURATION_TICKS;
            this.nextDrainCountdown = DRAIN_INTERVAL_TICKS;
            this.actionBarCooldown = 0;
        }
    }

    private static final Map<UUID, BufferEntry> BUFFERS = new LinkedHashMap<>();
    private static boolean splitting = false;
    private static boolean draining = false;

    private TimeBuffers() {}

    /** Pure helper: splits incoming damage in half for immediate + buffered delivery. */
    public static float computeBufferedAddition(float currentPending, float actualFirstHalf) {
        if (!Float.isFinite(actualFirstHalf) || actualFirstHalf <= 0.0f) return currentPending;
        return Math.min(MAX_PENDING_DAMAGE, Math.max(0.0f, currentPending) + actualFirstHalf);
    }

    /** Pure helper: computes the next drain pulse slice given remaining damage and ticks. */
    public static float computeDrainSlice(float pendingDamage, int ticksRemaining) {
        if (pendingDamage <= 0.0f) return 0.0f;
        if (ticksRemaining <= 0) return pendingDamage;
        int pulsesLeft = Math.max(1, (ticksRemaining + DRAIN_INTERVAL_TICKS - 1) / DRAIN_INTERVAL_TICKS);
        return pendingDamage / pulsesLeft;
    }

    public static boolean isSplittingOrDraining() {
        return splitting || draining;
    }

    public static float getPendingDamage(UUID playerId) {
        BufferEntry entry = BUFFERS.get(playerId);
        return entry == null ? 0.0f : entry.pendingDamage;
    }

    public static int getTicksRemaining(UUID playerId) {
        BufferEntry entry = BUFFERS.get(playerId);
        return entry == null ? 0 : entry.ticksRemaining;
    }

    /**
     * From ServerLivingEntityEvents.ALLOW_DAMAGE:
     * cancels the original full hit, delivers 50% immediately through full armor/enchantment/block
     * mitigation, and defers an equal post-mitigation amount across 4 seconds.
     */
    public static boolean allowDamage(LivingEntity entity, DamageSource source, float amount) {
        if (splitting || draining || ParadoxEchoes.isEchoing() || !(entity instanceof ServerPlayer player)) {
            return true;
        }
        if (!Float.isFinite(amount) || amount < MIN_SPLIT_DAMAGE) return true;
        if (player.isCreative() || player.isSpectator() || player.isDeadOrDying()) return true;
        if (PocketWatchRewinder.isProtected(player.getUUID())) return true;
        if (source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)
                || source.is(DamageTypes.STARVE)
                || source.is(DamageTypes.GENERIC_KILL)) {
            return true;
        }
        if (!ModEnchantments.has(player.getItemBySlot(EquipmentSlot.CHEST), ModEnchantments.TIME_BUFFER)) {
            return true;
        }

        // Let Time Debt / non-applicable hits stay clean; only intercept real damage
        ServerLevel level = player.level();
        if (player.isInvulnerableTo(level, source)) return true;
        // During active vanilla i-frames, do not halve a hit that would otherwise land its excess over lastHurt
        if (player.getInvulnerableTime() > 10
                && amount * 0.5f <= ((LivingEntityAccessor) player).chronofield$getLastHurt()) {
            return true;
        }

        float hpBefore = player.getHealth() + player.getAbsorptionAmount();
        boolean hurt;
        splitting = true;
        try {
            hurt = player.hurtServer(level, source, amount * 0.5f);
        } finally {
            splitting = false;
        }
        if (!hurt) {
            // Half hit was cancelled (e.g. shield block, i-frames, or another listener): no buffer added
            return false;
        }
        if (!player.isAlive() || PocketWatchRewinder.isProtected(player.getUUID())) {
            BUFFERS.remove(player.getUUID());
            return false;
        }

        float hpAfter = player.getHealth() + player.getAbsorptionAmount();
        float actualHalf = Math.max(0.0f, hpBefore - hpAfter);
        if (actualHalf > 0.05f) {
            UUID id = player.getUUID();
            BufferEntry entry = BUFFERS.get(id);
            if (entry == null) {
                entry = new BufferEntry(actualHalf);
                BUFFERS.put(id, entry);
            } else {
                entry.pendingDamage = computeBufferedAddition(entry.pendingDamage, actualHalf);
                entry.ticksRemaining = DURATION_TICKS;
                entry.nextDrainCountdown = DRAIN_INTERVAL_TICKS;
            }
            level.sendParticles(ParticleTypes.ENCHANTED_HIT, player.getX(), player.getY() + 1.0, player.getZ(),
                    6, 0.25, 0.45, 0.25, 0.02);
            sendBufferHud(player, entry);
        }
        return false;
    }

    public static void tick(MinecraftServer server) {
        if (BUFFERS.isEmpty()) return;
        for (UUID id : List.copyOf(BUFFERS.keySet())) {
            BufferEntry entry = BUFFERS.get(id);
            if (entry == null) continue;
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null || !player.isAlive() || player.isCreative() || player.isSpectator()
                    || entry.pendingDamage <= MIN_SLICE) {
                BUFFERS.remove(id);
                continue;
            }
            if (PocketWatchRewinder.isRewinding(id)) {
                BUFFERS.remove(id);
                continue;
            }

            entry.ticksRemaining--;
            entry.nextDrainCountdown--;
            if (entry.actionBarCooldown > 0) entry.actionBarCooldown--;

            if (entry.nextDrainCountdown <= 0 || entry.ticksRemaining <= 0) {
                float slice = computeDrainSlice(entry.pendingDamage, entry.ticksRemaining);
                entry.pendingDamage = Math.max(0.0f, entry.pendingDamage - slice);
                entry.nextDrainCountdown = DRAIN_INTERVAL_TICKS;

                if (slice > MIN_SLICE) {
                    applyDrainSlice(player, slice);
                    // Death Insurance / Pocket Watch may have cleansed this entry re-entrantly
                    if (!player.isAlive() || BUFFERS.get(id) != entry || PocketWatchRewinder.isRewinding(id)) {
                        if (BUFFERS.get(id) == entry) BUFFERS.remove(id);
                        continue;
                    }
                }
            }

            if (entry.pendingDamage <= MIN_SLICE || entry.ticksRemaining <= 0) {
                BUFFERS.remove(id);
                continue;
            }

            if (entry.actionBarCooldown <= 0) {
                sendBufferHud(player, entry);
                entry.actionBarCooldown = 5;
            }
        }
    }

    private static void applyDrainSlice(ServerPlayer player, float slice) {
        ServerLevel level = player.level();
        LivingEntityAccessor acc = (LivingEntityAccessor) player;
        int savedInvuln = player.getInvulnerableTime();
        float savedLastHurt = acc.chronofield$getLastHurt();
        DamageSource source = new DamageSource(
                level.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE).getOrThrow(TEMPORAL_DRAIN_TYPE));
        draining = true;
        try {
            player.setInvulnerableTime(0);
            player.hurtServer(level, source, slice);
        } finally {
            draining = false;
            player.setInvulnerableTime(savedInvuln);
            acc.chronofield$setLastHurt(savedLastHurt);
        }
    }

    private static void sendBufferHud(ServerPlayer player, BufferEntry entry) {
        String dmg = String.format(Locale.ROOT, "%.1f", entry.pendingDamage);
        String secs = String.format(Locale.ROOT, "%.1f", Math.max(0, entry.ticksRemaining) / 20.0);
        player.sendOverlayMessage(Component.translatable("message.chronofield.time_buffer_active", dmg, secs));
    }

    /** Wipes any pending buffered damage when the player rewinds via Pocket Watch or Time Lock. */
    public static boolean clearOnRewind(ServerPlayer player) {
        BufferEntry removed = BUFFERS.remove(player.getUUID());
        if (removed == null || removed.pendingDamage <= MIN_SLICE) return false;
        ServerLevel level = player.level();
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.8f, 1.4f);
        level.sendParticles(ParticleTypes.END_ROD, player.getX(), player.getY() + 1.0, player.getZ(),
                12, 0.3, 0.5, 0.3, 0.03);
        player.sendOverlayMessage(Component.translatable("message.chronofield.time_buffer_cleansed",
                String.format(Locale.ROOT, "%.1f", removed.pendingDamage)));
        return true;
    }

    public static void forget(UUID playerId) {
        BUFFERS.remove(playerId);
    }

    public static void clearAll() {
        BUFFERS.clear();
    }
}
