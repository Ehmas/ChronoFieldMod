package com.chronofield.feature;

import com.chronofield.core.ChronoFieldTags;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.registry.ModAdvancements;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Paradox: a hit from an enchanted weapon happens once more {@link #ECHO_DELAY_TICKS} later, with the
 * same damage. A mace smash shakes the ground again, and a Channeling trident that called lightning calls
 * it again. A creature carries one echo at a time, and each echo of a held weapon costs a point of durability.
 */
public final class ParadoxEchoes {
    public static final int ECHO_DELAY_TICKS = 20;
    private static final int MAX_PENDING = 256;
    private static final double SMASH_RADIUS = 3.5;

    private record Echo(ResourceKey<Level> dimension, UUID attacker, DamageSource source, float amount,
                        boolean smash, boolean heavySmash, boolean lightning, long dueTick) {
    }

    /** By victim, in the order they are due. */
    private static final Map<UUID, Echo> PENDING = new LinkedHashMap<>();
    /** Set while an echo lands, so the echo does not echo. */
    private static boolean echoing;

    private ParadoxEchoes() {}

    /** Called after a creature took damage. */
    public static void onDamaged(LivingEntity victim, DamageSource source, float damage, boolean blocked) {
        if (echoing || TimeDebts.isLanding() || EchoVials.isExecutingCloneAction()
                || blocked || damage <= 0.0f || !victim.isAlive()
                || !(victim.level() instanceof ServerLevel level)) return;
        if (source.getDirectEntity() instanceof EchoPhantomEntity) return;
        if (!(source.getEntity() instanceof ServerPlayer attacker) || attacker == victim) return;
        ItemStack weapon = source.getWeaponItem();
        if (!ModEnchantments.has(weapon, ModEnchantments.PARADOX)) return;
        if (victim.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES) || ModEnchantments.hasTemporalProtection(victim)) return;
        if (PENDING.size() >= MAX_PENDING || PENDING.containsKey(victim.getUUID())) return;

        // Deduct durability up front so hotbar-swapping cannot dodge durability cost
        if (source.getDirectEntity() == attacker && !attacker.isCreative() && weapon.isDamageableItem()) {
            weapon.hurtAndBreak(1, attacker, EquipmentSlot.MAINHAND);
        }

        boolean lightning = source.getDirectEntity() instanceof ThrownTrident
                && ModEnchantments.has(weapon, Enchantments.CHANNELING)
                && level.isThundering() && level.canSeeSky(victim.blockPosition());
        PENDING.put(victim.getUUID(), new Echo(level.dimension(), attacker.getUUID(), source, damage,
                source.is(DamageTypes.MACE_SMASH), attacker.fallDistance > 5.0, lightning,
                level.getServer().getTickCount() + ECHO_DELAY_TICKS));
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, victim.getX(), victim.getY() + victim.getBbHeight() * 0.5,
                victim.getZ(), 10, 0.3, 0.4, 0.3, 0.02);
    }

    public static void tick(MinecraftServer server) {
        if (PENDING.isEmpty()) return;
        long now = server.getTickCount();
        Iterator<Map.Entry<UUID, Echo>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Echo> entry = it.next();
            Echo echo = entry.getValue();
            if (echo.dueTick() > now) break;
            it.remove();
            ServerLevel level = server.getLevel(echo.dimension());
            ServerPlayer attacker = server.getPlayerList().getPlayer(echo.attacker());
            if (level == null || attacker == null || !attacker.isAlive() || attacker.isSpectator()
                    || attacker.level() != level
                    || !(level.getEntity(entry.getKey()) instanceof LivingEntity victim)
                    || !victim.isAlive()
                    || victim.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                    || ModEnchantments.hasTemporalProtection(victim)
                    || (victim instanceof Player vp && (vp.isCreative() || vp.isSpectator() || !attacker.canHarmPlayer(vp)))) {
                continue;
            }
            land(level, attacker, victim, echo);
        }
    }

    private static void land(ServerLevel level, ServerPlayer attacker, LivingEntity victim, Echo echo) {
        boolean hurt;
        echoing = true;
        try {
            // The echo is the same hit again: the time the first one granted the victim must not stop it
            victim.setInvulnerableTime(0);
            hurt = victim.hurtServer(level, echo.source(), echo.amount());
            if (hurt) {
                ModAdvancements.award(attacker, ModAdvancements.PARADOX);
                if (echo.smash()) smash(level, attacker, victim, echo.heavySmash());
                if (echo.lightning()) {
                    LightningBolt bolt = EntityTypes.LIGHTNING_BOLT.create(level, EntitySpawnReason.TRIGGERED);
                    if (bolt != null) {
                        bolt.snapTo(Vec3.atBottomCenterOf(victim.blockPosition()));
                        bolt.setCause(attacker);
                        level.addFreshEntity(bolt);
                        ModAdvancements.award(attacker, ModAdvancements.PARADOX_LIGHTNING);
                        level.playSound(null, victim.getX(), victim.getY(), victim.getZ(),
                                SoundEvents.TRIDENT_THUNDER, SoundSource.WEATHER, 5.0f, 1.0f);
                    }
                }
            }
        } finally {
            echoing = false;
        }
        if (!hurt) return;
        level.sendParticles(ParticleTypes.ENCHANTED_HIT, victim.getX(), victim.getY() + victim.getBbHeight() * 0.5,
                victim.getZ(), 14, 0.3, 0.4, 0.3, 0.1);
        level.playSound(null, victim.getX(), victim.getY(), victim.getZ(),
                SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.PLAYERS, 1.0f, 0.6f);
    }

    /** The ground shake of a mace smash, around the victim (as MaceItem does it). */
    private static void smash(ServerLevel level, ServerPlayer attacker, LivingEntity victim, boolean heavy) {
        level.levelEvent(2013, victim.getOnPos(), 750);
        level.playSound(null, victim.getX(), victim.getY(), victim.getZ(),
                heavy ? SoundEvents.MACE_SMASH_GROUND_HEAVY : SoundEvents.MACE_SMASH_GROUND, SoundSource.PLAYERS, 1.0f, 1.0f);
        for (LivingEntity nearby : level.getEntitiesOfClass(LivingEntity.class, victim.getBoundingBox().inflate(SMASH_RADIUS),
                e -> e != attacker && e != victim && !e.isSpectator() && !attacker.isAlliedTo(e)
                        && !e.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                        && !ModEnchantments.hasTemporalProtection(e)
                        && !(e instanceof Player p && (p.isCreative() || !attacker.canHarmPlayer(p)))
                        && !(e instanceof TamableAnimal pet && pet.isOwnedBy(attacker))
                        && victim.distanceToSqr(e) <= SMASH_RADIUS * SMASH_RADIUS)) {
            Vec3 direction = nearby.position().subtract(victim.position());
            double power = (SMASH_RADIUS - direction.length()) * 0.7 * (heavy ? 2.0 : 1.0)
                    * (1.0 - nearby.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE));
            if (power <= 0.0) continue;
            Vec3 push = direction.normalize().scale(power);
            nearby.push(push.x, 0.7, push.z);
            if (nearby instanceof ServerPlayer player) {
                player.connection.send(new ClientboundSetEntityMotionPacket(player));
            }
        }
    }

    /** Whether an echo is landing right now. */
    public static boolean isEchoing() {
        return echoing;
    }

    public static void forget(UUID playerId) {
        PENDING.remove(playerId);
    }

    public static void clearAll() {
        PENDING.clear();
    }
}
