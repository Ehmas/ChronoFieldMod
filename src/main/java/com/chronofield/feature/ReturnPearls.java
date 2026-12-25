package com.chronofield.feature;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.entity.ReturnPearlEntity;
import com.chronofield.registry.ModRegistry;
import com.chronofield.watch.PocketWatchRewinder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Return Pearl runs, at most one per player: the pearl flies, teleports its thrower where it lands, and a
 * countdown later pulls them back to where they threw it. The run does not depend on the item afterwards.
 */
public final class ReturnPearls {
    private static final class Run {
        final ServerPlayer player; // a respawned player is a new instance, which ends the run
        final ResourceKey<Level> dimension;
        final Vec3 origin;
        final float yRot;
        final float xRot;
        /** Null once it has landed and the player is away. */
        @Nullable ReturnPearlEntity pearl;
        int ticksLeft = ChronoFieldConfig.get().returnPearlDelayTicks;

        Run(ServerPlayer player, ReturnPearlEntity pearl) {
            this.player = player;
            this.dimension = player.level().dimension();
            this.origin = player.position();
            this.yRot = player.getYRot();
            this.xRot = player.getXRot();
            this.pearl = pearl;
        }
    }

    private static final Map<UUID, Run> RUNS = new HashMap<>();
    private static final int[][] RETURN_OFFSETS = {
            {0, 0, 0}, {0, 1, 0}, {0, 2, 0}, {0, 3, 0},
            {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {1, 0, 1}, {1, 0, -1}, {-1, 0, 1}, {-1, 0, -1}
    };

    private ReturnPearls() {}

    /** Use throws when idle; sneak + use cancels the running one. */
    public static void use(ServerPlayer player, InteractionHand hand) {
        Run run = RUNS.get(player.getUUID());
        if (!player.isShiftKeyDown()) {
            if (run == null) throwPearl(player, hand);
            else showCountdown(run);
        } else if (run == null) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.return_pearl_idle"));
        } else {
            RUNS.remove(player.getUUID());
            boolean away = run.pearl == null;
            finish(run, ChronoFieldConfig.get().returnPearlCooldownTicks * (away ? 2 : 1));
            player.sendOverlayMessage(Component.translatable(away
                    ? "message.chronofield.return_pearl_stay" : "message.chronofield.return_pearl_recalled"));
        }
    }

    private static void throwPearl(ServerPlayer player, InteractionHand hand) {
        ServerLevel level = player.level();
        ItemStack stack = player.getItemInHand(hand);
        ReturnPearlEntity pearl = new ReturnPearlEntity(level, player, stack.copyWithCount(1));
        pearl.shootFromRotation(player, player.getXRot(), player.getYRot(), 0.0f, 1.5f, 1.0f);
        level.addFreshEntity(pearl);
        RUNS.put(player.getUUID(), new Run(player, pearl));
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.ENDER_PEARL_THROW, SoundSource.PLAYERS, 0.6f, 1.3f);
        player.awardStat(Stats.ITEM_USED.get(stack.getItem()));
        stack.hurtAndBreak(1, player, hand);
    }

    /** The pearl hit something: its thrower, and nobody else, goes there. */
    public static void land(ReturnPearlEntity pearl) {
        Iterator<Run> it = RUNS.values().iterator();
        while (it.hasNext()) {
            Run run = it.next();
            if (run.pearl != pearl) continue;
            run.pearl = null;
            ServerPlayer player = run.player;
            if (!player.isAlive() || player.isRemoved() || player.isSleeping() || player.level() != pearl.level()) {
                it.remove();
                finish(run, ChronoFieldConfig.get().returnPearlCooldownTicks);
                return;
            }
            teleport(player, pearl.oldPosition(), 0.0f, 0.0f, Relative.ROTATION);
            player.hurtServer(player.level(), player.damageSources().enderPearl(), 2.0f);
            return;
        }
    }

    public static void tick() {
        if (RUNS.isEmpty()) return;
        RUNS.values().removeIf(ReturnPearls::advance);
    }

    /** @return true when the run is over */
    private static boolean advance(Run run) {
        ServerPlayer player = run.player;
        ServerLevel level = player.level();
        int cooldown = ChronoFieldConfig.get().returnPearlCooldownTicks;
        if (player.isRemoved() || !player.isAlive() || player.isSpectator() || level.dimension() != run.dimension) {
            finish(run, cooldown);
            return true;
        }
        if (run.pearl != null) {
            // Unloaded, fallen out of the world, or somewhere it will never move again
            if (!run.pearl.isRemoved() && level.isPositionEntityTicking(run.pearl.blockPosition())) return false;
            finish(run, cooldown);
            return true;
        }
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (PocketWatchRewinder.isRewinding(player.getUUID()) || manager != null
                && (manager.isStasisFrozen(player.getUUID()) || manager.isEntityInLocalStasis(player.getUUID()))) {
            return false;
        }
        if (--run.ticksLeft > 0) {
            if (run.ticksLeft % 20 == 0) {
                showCountdown(run);
                level.playSound(null, player.getX(), player.getY(), player.getZ(),
                        SoundEvents.NOTE_BLOCK_HAT.value(), SoundSource.PLAYERS, 0.6f, 1.4f);
            }
            if (run.ticksLeft % 5 == 0) {
                level.sendParticles(ParticleTypes.END_ROD, run.origin.x, run.origin.y + 1.0, run.origin.z,
                        3, 0.05, 0.7, 0.05, 0.0);
            }
            return false;
        }
        returnPlayer(run);
        finish(run, cooldown);
        return true;
    }

    private static void returnPlayer(Run run) {
        ServerPlayer player = run.player;
        ServerLevel level = player.level();
        // Unloaded chunks collide with nothing: load what the search looks at first
        for (int x = (int) Math.floor(run.origin.x - 2.0) >> 4; x <= (int) Math.floor(run.origin.x + 2.0) >> 4; x++) {
            for (int z = (int) Math.floor(run.origin.z - 2.0) >> 4; z <= (int) Math.floor(run.origin.z + 2.0) >> 4; z++) {
                level.getChunk(x, z);
            }
        }
        Vec3 spot = returnSpot(run.origin, pos -> PocketWatchRewinder.fits(level, player, pos));
        if (spot == null) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.return_pearl_blocked"));
            return;
        }
        if (player.isSleeping()) player.stopSleeping();
        teleport(player, spot, run.yRot, run.xRot, Set.of());
    }

    /** The throw point if it still fits, else up to 3 blocks above it, else one of the 8 blocks around it. */
    @Nullable
    public static Vec3 returnSpot(Vec3 origin, Predicate<Vec3> fits) {
        for (int[] offset : RETURN_OFFSETS) {
            Vec3 spot = origin.add(offset[0], offset[1], offset[2]);
            if (fits.test(spot)) return spot;
        }
        return null;
    }

    private static void teleport(ServerPlayer player, Vec3 pos, float yRot, float xRot, Set<Relative> relatives) {
        ServerLevel level = player.level();
        player.stopFallFlying();
        // Leaves any vehicle and goes through the connection, so the client does not rubber-band
        player.teleport(new TeleportTransition(level, pos, Vec3.ZERO, yRot, xRot, relatives, TeleportTransition.DO_NOTHING));
        player.resetFallDistance();
        player.resetCurrentImpulseContext();
        ChronoFieldManager manager = ChronoFieldManager.getIfPresent(level);
        if (manager != null) manager.releaseStasisPlayer(player.getUUID());
        level.playSound(null, pos.x, pos.y, pos.z, SoundEvents.ENDERMAN_TELEPORT, SoundSource.PLAYERS, 0.7f, 1.2f);
        level.sendParticles(ParticleTypes.PORTAL, pos.x, pos.y + 1.0, pos.z, 24, 0.3, 0.6, 0.3, 0.1);
    }

    private static void showCountdown(Run run) {
        run.player.sendOverlayMessage(Component.translatable("message.chronofield.return_pearl_countdown",
                (run.ticksLeft + 19) / 20));
    }

    /** The caller removes the run. The cooldown starts only now, as it would block the cancelling click. */
    private static void finish(Run run, int cooldown) {
        if (run.pearl != null) run.pearl.discard();
        if (cooldown > 0 && !run.player.isCreative()) {
            run.player.getCooldowns().addCooldown(new ItemStack(ModRegistry.RETURN_PEARL_ITEM), cooldown);
        }
    }

    /** Ends the run of a player who left, changed dimension or died, without teleporting them. */
    public static void stop(UUID playerId) {
        Run run = RUNS.remove(playerId);
        if (run != null) finish(run, ChronoFieldConfig.get().returnPearlCooldownTicks);
    }

    public static void clearAll() {
        RUNS.clear();
    }
}
