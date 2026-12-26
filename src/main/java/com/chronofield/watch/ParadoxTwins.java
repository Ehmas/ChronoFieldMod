package com.chronofield.watch;

import com.chronofield.feature.ParadoxEchoes;
import com.chronofield.feature.TimeDebts;
import com.chronofield.loop.EchoFrame;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.mixin.LivingEntityAccessor;
import com.chronofield.registry.ModAdvancements;
import com.chronofield.registry.ModRegistry;
import com.chronofield.feature.EchoVials;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ArrowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Paradox twins: the Paradox Mirror calls up the player as they were {@link #TWIN_TICKS} ticks ago. The twin
 * walks the path the player walked since then and strikes and shoots again what the player struck and shot,
 * at the same moments, with the same weapons; then it is gone.
 * <p>
 * The path comes from the Pocket Watch history every player already keeps. The strikes and shots of the last
 * {@link #TWIN_TICKS} ticks are kept here, a few per player, as they happen.
 */
public final class ParadoxTwins {
    public static final int TWIN_TICKS = 100;
    /** Most strikes and shots kept per player: more than anyone makes in five seconds. */
    private static final int MAX_ACTS = 64;
    /** How far from the twin a creature it strikes may stand. */
    private static final double STRIKE_REACH = 6.0;
    private static final int SWING_TICKS = 6;
    private static final double EYE_HEIGHT = 1.62;
    /** Set on the arrows a twin shoots, so they are not taken for the player's own. */
    public static final String TWIN_ARROW_TAG = "chronofield_twin_arrow";

    private sealed interface Act permits Strike, Shot {
        long sequence();
    }

    private record Strike(long sequence, UUID victim, float damage, ItemStack weapon) implements Act {
    }

    private record Shot(long sequence, Vec3 fromEye, Vec3 velocity, ItemStack ammo, ItemStack weapon,
                        boolean crit, int fireTicks) implements Act {
    }

    private static final class Twin {
        final ResourceKey<Level> dimension;
        final EchoPhantomEntity entity;
        final PocketWatchRewinder.Recent path;
        final List<Act> acts;
        int frame;
        int nextAct;
        int swingTicks;

        Twin(ResourceKey<Level> dimension, EchoPhantomEntity entity, PocketWatchRewinder.Recent path, List<Act> acts) {
            this.dimension = dimension;
            this.entity = entity;
            this.path = path;
            this.acts = acts;
        }
    }

    public enum Result { SUMMONED, ALREADY_ACTIVE, NO_HISTORY }

    private static final Map<UUID, Deque<Act>> ACTS = new HashMap<>();
    private static final Map<UUID, Twin> TWINS = new HashMap<>();

    private ParadoxTwins() {}

    // ---- Recording ----

    /** After a creature took damage: keeps the player's own melee hits. */
    public static void onDamaged(LivingEntity victim, DamageSource source, float damage, boolean blocked) {
        if (blocked || damage <= 0.0f || ParadoxEchoes.isEchoing() || TimeDebts.isLanding()
                || EchoVials.isExecutingCloneAction()) return;
        if (!(source.getDirectEntity() instanceof ServerPlayer player) || source.getEntity() != player || victim == player) return;
        record(player, sequence -> new Strike(sequence, victim.getUUID(), damage, player.getMainHandItem().copy()));
    }

    /** A player just shot this arrow. */
    public static void onArrowShot(ServerPlayer player, AbstractArrow arrow) {
        ItemStack ammo = arrow.getPickupItemStackOrigin();
        if (!(ammo.getItem() instanceof ArrowItem)) return;
        ItemStack weapon = arrow.getWeaponItem();
        record(player, sequence -> new Shot(sequence, arrow.position().subtract(player.getEyePosition()),
                arrow.getDeltaMovement(), ammo.copy(), weapon == null ? ItemStack.EMPTY : weapon.copy(),
                arrow.isCritArrow(), arrow.getRemainingFireTicks()));
    }

    private static void record(ServerPlayer player, java.util.function.LongFunction<Act> act) {
        long sequence = PocketWatchRewinder.nextSequence(player);
        if (sequence < 0) return;
        Deque<Act> acts = ACTS.computeIfAbsent(player.getUUID(), id -> new ArrayDeque<>());
        while (!acts.isEmpty() && (acts.peekFirst().sequence() < sequence - TWIN_TICKS || acts.size() >= MAX_ACTS)) {
            acts.removeFirst();
        }
        acts.addLast(act.apply(sequence));
    }

    /** The history from {@code sequence} on was rewound or started over: what was kept there never happened. */
    static void forgetActsFrom(UUID playerId, long sequence) {
        Deque<Act> acts = ACTS.get(playerId);
        if (acts == null) return;
        while (!acts.isEmpty() && acts.peekLast().sequence() >= sequence) acts.removeLast();
        if (acts.isEmpty()) ACTS.remove(playerId);
    }

    // ---- The twin ----

    public static Result summon(ServerPlayer player) {
        if (TWINS.containsKey(player.getUUID())) return Result.ALREADY_ACTIVE;
        PocketWatchRewinder.Recent path = PocketWatchRewinder.recent(player, TWIN_TICKS);
        if (path == null) return Result.NO_HISTORY;
        ServerLevel level = player.level();
        EchoPhantomEntity twin = ModRegistry.ECHO_PHANTOM_ENTITY.create(level, EntitySpawnReason.EVENT);
        if (twin == null) return Result.NO_HISTORY;

        List<Act> acts = new ArrayList<>();
        Deque<Act> kept = ACTS.get(player.getUUID());
        if (kept != null) {
            long end = path.start() + path.length();
            for (Act act : kept) {
                if (act.sequence() >= path.start() && act.sequence() < end) acts.add(act);
            }
        }
        if (!level.isLoaded(net.minecraft.core.BlockPos.containing(path.x()[0], path.y()[0], path.z()[0]))) {
            return Result.NO_HISTORY;
        }
        twin.setParadoxTwin(true);
        twin.setSourcePlayerName(player.getGameProfile().name());
        twin.setWeapon(firstWeapon(acts, player));
        twin.absSnapTo(path.x()[0], path.y()[0], path.z()[0], path.yRot()[0], path.xRot()[0]);
        if (!level.addFreshEntity(twin)) {
            return Result.NO_HISTORY;
        }
        TWINS.put(player.getUUID(), new Twin(level.dimension(), twin, path, acts));

        level.sendParticles(ParticleTypes.REVERSE_PORTAL, twin.getX(), twin.getY() + 1.0, twin.getZ(), 24, 0.3, 0.6, 0.3, 0.05);
        level.playSound(null, twin.getX(), twin.getY(), twin.getZ(), SoundEvents.ILLUSIONER_MIRROR_MOVE, SoundSource.PLAYERS, 1.0f, 0.8f);
        return Result.SUMMONED;
    }

    private static ItemStack firstWeapon(List<Act> acts, ServerPlayer player) {
        for (Act act : acts) {
            if (act instanceof Strike strike) return strike.weapon();
            if (act instanceof Shot shot) return shot.weapon();
        }
        return player.getMainHandItem().copy();
    }

    public static void tick(MinecraftServer server) {
        if (TWINS.isEmpty()) return;
        Iterator<Map.Entry<UUID, Twin>> it = TWINS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Twin> entry = it.next();
            Twin twin = entry.getValue();
            ServerPlayer owner = server.getPlayerList().getPlayer(entry.getKey());
            ServerLevel level = server.getLevel(twin.dimension);
            if (owner == null || !owner.isAlive() || owner.isSpectator() || level == null || owner.level() != level || twin.entity.isRemoved()) {
                twin.entity.discard();
                it.remove();
                continue;
            }
            if (twin.frame >= twin.path.length()) {
                fade(level, twin.entity);
                it.remove();
                continue;
            }
            step(level, owner, twin);
        }
    }

    private static void step(ServerLevel level, ServerPlayer owner, Twin twin) {
        PocketWatchRewinder.Recent path = twin.path;
        int i = twin.frame;
        long sequence = path.start() + i;
        int first = twin.nextAct;
        while (twin.nextAct < twin.acts.size() && twin.acts.get(twin.nextAct).sequence() <= sequence) {
            Act act = twin.acts.get(twin.nextAct++);
            twin.entity.setWeapon(act instanceof Strike strike ? strike.weapon() : ((Shot) act).weapon());
            twin.swingTicks = SWING_TICKS;
        }
        twin.entity.applyEchoFrame(level, new EchoFrame(path.x()[i], path.y()[i], path.z()[i], path.yRot()[i], path.xRot()[i],
                        false, false, twin.swingTicks > 0, null, twin.entity.getWeaponItem().getItem()),
                (i + 1) / (float) path.length());
        if (twin.swingTicks > 0) twin.swingTicks--;
        // The acts of this tick happen from where the twin now stands
        for (int a = first; a < twin.nextAct; a++) {
            Act act = twin.acts.get(a);
            if (act instanceof Strike strike) strike(level, owner, twin.entity, strike);
            else shoot(level, owner, twin.entity, (Shot) act);
        }
        twin.frame++;
    }

    private static void strike(ServerLevel level, ServerPlayer owner, EchoPhantomEntity twin, Strike strike) {
        if (!(level.getEntity(strike.victim()) instanceof LivingEntity victim) || !victim.isAlive()) return;
        if (victim instanceof Player p && (p.isCreative() || p.isSpectator() || !owner.canHarmPlayer(p))) return;
        Vec3 eye = twin.position().add(0.0, EYE_HEIGHT, 0.0);
        if (victim.getBoundingBox().distanceToSqr(eye) > STRIKE_REACH * STRIKE_REACH) return;

        DamageSource source = new DamageSource(level.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE)
                .getOrThrow(DamageTypes.PLAYER_ATTACK), twin, owner);
        // The twin's blow is its own: it neither waits for the player's last one nor holds up the next
        int invulnerable = victim.getInvulnerableTime();
        LivingEntityAccessor access = (LivingEntityAccessor) victim;
        float lastHurt = access.chronofield$getLastHurt();
        victim.setInvulnerableTime(0);
        boolean hurt = victim.hurtServer(level, source, strike.damage());
        if (victim.isAlive()) {
            victim.setInvulnerableTime(invulnerable);
            access.chronofield$setLastHurt(lastHurt);
        }
        if (!hurt) return;
        level.sendParticles(ParticleTypes.ENCHANTED_HIT, victim.getX(), victim.getY() + victim.getBbHeight() * 0.5,
                victim.getZ(), 8, 0.3, 0.4, 0.3, 0.1);
        level.playSound(null, victim.getX(), victim.getY(), victim.getZ(), SoundEvents.PLAYER_ATTACK_STRONG,
                SoundSource.PLAYERS, 0.8f, 0.7f);
        ModAdvancements.award(owner, ModAdvancements.PARADOX_TWIN);
    }

    private static void shoot(ServerLevel level, ServerPlayer owner, EchoPhantomEntity twin, Shot shot) {
        if (!(shot.ammo().getItem() instanceof ArrowItem arrowItem)) return;
        AbstractArrow arrow = arrowItem.createArrow(level, shot.ammo().copy(), owner,
                shot.weapon().isEmpty() ? null : shot.weapon().copy());
        Vec3 from = twin.position().add(0.0, EYE_HEIGHT, 0.0).add(shot.fromEye());
        arrow.setPos(from.x, from.y, from.z);
        arrow.setDeltaMovement(shot.velocity());
        arrow.setYRot(twin.getYRot());
        arrow.setXRot(twin.getXRot());
        arrow.setCritArrow(shot.crit());
        if (shot.fireTicks() > 0) arrow.setRemainingFireTicks(shot.fireTicks());
        // The arrow was paid for once already
        arrow.pickup = AbstractArrow.Pickup.CREATIVE_ONLY;
        arrow.addTag(TWIN_ARROW_TAG);
        level.addFreshEntity(arrow);
        level.playSound(null, from.x, from.y, from.z, SoundEvents.ARROW_SHOOT, SoundSource.PLAYERS, 0.8f, 0.7f);
    }

    private static void fade(ServerLevel level, EchoPhantomEntity twin) {
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, twin.getX(), twin.getY() + 1.0, twin.getZ(), 20, 0.3, 0.6, 0.3, 0.03);
        level.playSound(null, twin.getX(), twin.getY(), twin.getZ(), SoundEvents.ILLUSIONER_MIRROR_MOVE, SoundSource.PLAYERS, 0.6f, 1.4f);
        twin.discard();
    }

    public static boolean hasTwin(UUID playerId) {
        return TWINS.containsKey(playerId);
    }

    public static void forget(UUID playerId) {
        ACTS.remove(playerId);
        Twin twin = TWINS.remove(playerId);
        if (twin != null) twin.entity.discard();
    }

    public static void clearAll() {
        ACTS.clear();
        TWINS.clear();
    }
}
