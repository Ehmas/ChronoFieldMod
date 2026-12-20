package com.chronofield.block;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Tracks loaded Flux Relays per ServerLevel and performs fast BFS wireless discovery
 * (up to 3 hops) linking loaded Temporal Capacitors to Chrono Anchors.
 */
public class FluxRelayBlockEntity extends BlockEntity {
    private static final int MAX_HOPS = 3;
    private static final Map<ServerLevel, Set<BlockPos>> LOADED_RELAYS = new WeakHashMap<>();
    private static final Map<ServerLevel, Integer> NETWORK_VERSIONS = new WeakHashMap<>();

    private long lastTransferTick = -100L;

    public FluxRelayBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.FLUX_RELAY_BE, pos, state);
    }

    @Override
    public void setLevel(Level level) {
        super.setLevel(level);
        if (level instanceof ServerLevel sl) {
            if (LOADED_RELAYS.computeIfAbsent(sl, k -> new HashSet<>()).add(this.worldPosition.immutable())) {
                bumpNetworkVersion(sl);
            }
        }
    }

    @Override
    public void setRemoved() {
        if (this.level instanceof ServerLevel sl) {
            Set<BlockPos> set = LOADED_RELAYS.get(sl);
            if (set != null && set.remove(this.worldPosition)) {
                if (set.isEmpty()) LOADED_RELAYS.remove(sl);
                bumpNetworkVersion(sl);
            }
        }
        super.setRemoved();
    }

    private static void bumpNetworkVersion(ServerLevel level) {
        NETWORK_VERSIONS.merge(level, 1, Integer::sum);
    }

    public static int getNetworkVersion(ServerLevel level) {
        return NETWORK_VERSIONS.getOrDefault(level, 0);
    }

    public static void clearLevel(ServerLevel level) {
        LOADED_RELAYS.remove(level);
        NETWORK_VERSIONS.remove(level);
    }

    public static void clearAll() {
        LOADED_RELAYS.clear();
        NETWORK_VERSIONS.clear();
    }

    public static boolean hasAnyRelays(ServerLevel level) {
        Set<BlockPos> relays = LOADED_RELAYS.get(level);
        return relays != null && !relays.isEmpty();
    }

    public void markTransfer(long gameTime) {
        this.lastTransferTick = gameTime;
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, FluxRelayBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        boolean shouldBeActive = (serverLevel.getGameTime() - be.lastTransferTick) <= 25L;
        if (state.hasProperty(FluxRelayBlock.ACTIVE) && state.getValue(FluxRelayBlock.ACTIVE) != shouldBeActive) {
            serverLevel.setBlock(pos, state.setValue(FluxRelayBlock.ACTIVE, shouldBeActive), 3);
        }
    }

    public static void spawnTransferBeam(ServerLevel level, BlockPos fromPos, BlockPos toPos) {
        if (level.players().isEmpty()) return;
        Vec3 from = Vec3.atCenterOf(fromPos);
        Vec3 to = Vec3.atCenterOf(toPos);
        boolean anyNear = false;
        for (ServerPlayer player : level.players()) {
            if (player.position().distanceToSqr(from) <= 48.0 * 48.0
                    || player.position().distanceToSqr(to) <= 48.0 * 48.0) {
                anyNear = true;
                break;
            }
        }
        if (!anyNear) return;
        int steps = 6;
        for (int i = 1; i < steps; i++) {
            double t = (double) i / steps;
            double x = from.x + (to.x - from.x) * t;
            double y = from.y + (to.y - from.y) * t;
            double z = from.z + (to.z - from.z) * t;
            level.sendParticles(i % 2 == 0 ? ParticleTypes.END_ROD : ParticleTypes.ELECTRIC_SPARK,
                    x, y, z, 1, 0.02, 0.02, 0.02, 0.0);
        }
    }

    /**
     * Discovers all loaded Temporal Capacitors reachable from {@code anchorPos} through up to 3 Flux Relay hops.
     * Excludes capacitors already in {@code seenPositions} (e.g. directly adjacent to the Anchor).
     */
    public static int collectWirelessCapacitors(
            ServerLevel level,
            BlockPos anchorPos,
            Set<BlockPos> seenPositions,
            List<TemporalCapacitorBlockEntity> outCaps,
            @Nullable List<BlockPos> outRelayBeamSources
    ) {
        Set<BlockPos> allRelays = LOADED_RELAYS.get(level);
        if (allRelays == null || allRelays.isEmpty()) return 0;
        Set<BlockPos> allCaps = TemporalCapacitorBlockEntity.getLoadedCapacitors(level);
        if (allCaps.isEmpty()) return 0;

        int range = Math.clamp(ChronoFieldConfig.get().fluxRelayRange, 4, 64);
        double rangeSq = (double) range * range;

        Set<BlockPos> visitedRelays = new HashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        Deque<Integer> depths = new ArrayDeque<>();

        for (BlockPos relayPos : allRelays) {
            if (relayPos.distSqr(anchorPos) <= rangeSq && level.isLoaded(relayPos)) {
                visitedRelays.add(relayPos);
                queue.add(relayPos);
                depths.add(1);
            }
        }
        if (queue.isEmpty()) return 0;

        while (!queue.isEmpty()) {
            BlockPos current = queue.poll();
            int depth = depths.poll();
            if (depth >= MAX_HOPS) continue;
            for (BlockPos next : allRelays) {
                if (visitedRelays.contains(next)) continue;
                if (next.distSqr(current) <= rangeSq && level.isLoaded(next)) {
                    visitedRelays.add(next);
                    queue.add(next);
                    depths.add(depth + 1);
                }
            }
        }

        int found = 0;
        for (BlockPos capPos : allCaps) {
            if (seenPositions.contains(capPos) || !level.isLoaded(capPos)) continue;
            BlockPos nearestRelay = null;
            double bestDistSq = Double.MAX_VALUE;
            for (BlockPos relayPos : visitedRelays) {
                double dSq = capPos.distSqr(relayPos);
                if (dSq <= rangeSq && dSq < bestDistSq) {
                    bestDistSq = dSq;
                    nearestRelay = relayPos;
                }
            }
            if (nearestRelay != null && level.getBlockEntity(capPos) instanceof TemporalCapacitorBlockEntity cap) {
                seenPositions.add(capPos);
                outCaps.add(cap);
                if (outRelayBeamSources != null) {
                    outRelayBeamSources.add(nearestRelay);
                }
                found++;
            }
        }
        return found;
    }

    public static int countNearbyNetworkCapacitors(ServerLevel level, BlockPos relayPos, List<TemporalCapacitorBlockEntity> out) {
        Set<BlockPos> seen = new HashSet<>();
        return collectWirelessCapacitors(level, relayPos, seen, out, null);
    }

    public static int countNearbyRelays(ServerLevel level, BlockPos relayPos) {
        Set<BlockPos> allRelays = LOADED_RELAYS.get(level);
        if (allRelays == null || allRelays.isEmpty()) return 0;
        int range = Math.clamp(ChronoFieldConfig.get().fluxRelayRange, 4, 64);
        double rangeSq = (double) range * range;
        int count = 0;
        for (BlockPos other : allRelays) {
            if (!other.equals(relayPos) && other.distSqr(relayPos) <= rangeSq) {
                count++;
            }
        }
        return count;
    }
}
