package com.chronofield.feature;

import com.chronofield.causality.EntityFrame;
import com.chronofield.causality.TickSnapshot;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TimeMode;
import com.chronofield.item.ForesightLensItem;
import com.chronofield.network.ForesightSyncPayload;
import com.chronofield.network.ModNetworking;
import com.chronofield.watch.PocketWatchRewinder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Lightweight S2C foresight preview emitter.
 * Zero overhead when no player is wearing/holding a Foresight Lens.
 * Sends at most once every 4 ticks per active viewer, capped to 32 markers within 32 blocks.
 */
public final class ForesightTracker {
    private static final int SYNC_INTERVAL_TICKS = 4;
    private static final double RANGE = 32.0;
    private static final double RANGE_SQ = RANGE * RANGE;
    private static final double BOOKMARK_RANGE_SQ = 64.0 * 64.0;
    private static final double MIN_MOVE_SQ = 0.25; // 0.5 blocks
    private static final int MIN_FIELD_HISTORY_TICKS = 5;

    /** Players who currently have non-empty foresight markers on their client (so we clear once when empty). */
    private static final Set<UUID> PLAYERS_WITH_MARKERS = new HashSet<>();

    private ForesightTracker() {}

    public static void tick(MinecraftServer server) {
        if ((server.getTickCount() % SYNC_INTERVAL_TICKS) != 0) return;
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) return;

        for (ServerPlayer viewer : players) {
            UUID viewerId = viewer.getUUID();
            if (!ForesightLensItem.isActiveFor(viewer) || viewer.isSpectator()) {
                if (PLAYERS_WITH_MARKERS.remove(viewerId)) {
                    ModNetworking.sendToPlayer(viewer, new ForesightSyncPayload(List.of()));
                }
                continue;
            }

            List<ForesightSyncPayload.Marker> markers = collectForViewer(viewer, viewer.level());
            if (!markers.isEmpty()) {
                PLAYERS_WITH_MARKERS.add(viewerId);
                ModNetworking.sendToPlayer(viewer, new ForesightSyncPayload(markers));
            } else if (PLAYERS_WITH_MARKERS.remove(viewerId)) {
                ModNetworking.sendToPlayer(viewer, new ForesightSyncPayload(List.of()));
            }
        }
    }

    private static List<ForesightSyncPayload.Marker> collectForViewer(ServerPlayer viewer, ServerLevel level) {
        List<ForesightSyncPayload.Marker> out = new ArrayList<>(12);
        Vec3 viewerPos = viewer.position();
        UUID viewerId = viewer.getUUID();
        Set<Integer> seenRewindEntityIds = null;

        // 1. Self Pocket Watch destination (where the lens wearer themselves will go!)
        PocketWatchRewinder.ForesightPose selfWatch = PocketWatchRewinder.peekRewindDestination(viewerId);
        if (selfWatch != null && selfWatch.dimension() == level.dimension()
                && viewerPos.distanceToSqr(selfWatch.x(), selfWatch.y(), selfWatch.z()) >= MIN_MOVE_SQ) {
            out.add(new ForesightSyncPayload.Marker(
                    ForesightSyncPayload.KIND_WATCH_SELF, viewer.getId(),
                    selfWatch.x(), selfWatch.y(), selfWatch.z(),
                    selfWatch.yRot(), viewer.getBbWidth(), viewer.getBbHeight()
            ));
        }

        // 1b. Self Time Lock bookmark destination (if active)
        PocketWatchRewinder.ForesightPose bookmark = PocketWatchRewinder.peekBookmark(viewerId, level.getGameTime());
        if (bookmark != null && bookmark.dimension() == level.dimension()
                && viewerPos.distanceToSqr(bookmark.x(), bookmark.y(), bookmark.z()) <= BOOKMARK_RANGE_SQ
                && out.size() < ForesightSyncPayload.MAX_MARKERS) {
            out.add(new ForesightSyncPayload.Marker(
                    ForesightSyncPayload.KIND_BOOKMARK_SELF, viewer.getId(),
                    bookmark.x(), bookmark.y(), bookmark.z(),
                    bookmark.yRot(), viewer.getBbWidth(), viewer.getBbHeight()
            ));
        }

        // 2. Other nearby players' Pocket Watch destinations
        for (ServerPlayer other : level.players()) {
            if (out.size() >= ForesightSyncPayload.MAX_MARKERS) break;
            if (other == viewer || other.isSpectator() || !other.isAlive() || other.isInvisible()) continue;
            if (other.position().distanceToSqr(viewerPos) > RANGE_SQ) continue;
            PocketWatchRewinder.ForesightPose dest = PocketWatchRewinder.peekRewindDestination(other.getUUID());
            if (dest != null && dest.dimension() == level.dimension()
                    && other.position().distanceToSqr(dest.x(), dest.y(), dest.z()) >= MIN_MOVE_SQ) {
                out.add(new ForesightSyncPayload.Marker(
                        ForesightSyncPayload.KIND_WATCH_PLAYER, other.getId(),
                        dest.x(), dest.y(), dest.z(),
                        dest.yRot(), other.getBbWidth(), other.getBbHeight()
                ));
            }
        }

        // 3. Rewind Arrow marked entities (their hit origin)
        RewindMarks.collectActiveDestinations(level, viewer, viewerPos, RANGE_SQ, out, ForesightSyncPayload.MAX_MARKERS);

        // 4. Earliest recorded start of Rewind for entities inside nearby ChronoFields
        ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
        if (mgr != null && mgr.hasAnyFields() && out.size() < ForesightSyncPayload.MAX_MARKERS) {
            for (ChronoField field : mgr.getAllFields()) {
                if (out.size() >= ForesightSyncPayload.MAX_MARKERS) break;
                if (field.isTemporary() || !field.isOperational() || field.getMode() == TimeMode.ANOMALY) continue;
                double maxDist = field.getRadius() + RANGE;
                if (field.getCenter().distanceToSqr(viewerPos) > maxDist * maxDist) continue;
                if (field.getCausalityRecorder().recordedTickCount() < MIN_FIELD_HISTORY_TICKS) continue;
                TickSnapshot oldest = field.getCausalityRecorder().peekOldestSnapshot();
                if (oldest == null || oldest.entityFrames().isEmpty()) continue;

                for (EntityFrame frame : oldest.entityFrames()) {
                    if (out.size() >= ForesightSyncPayload.MAX_MARKERS) break;
                    Entity entity = level.getEntity(frame.entityId());
                    if (entity == null || entity.isRemoved() || !entity.isAlive()
                            || entity.isSpectator() || (entity != viewer && entity.isInvisible())) continue;
                    if (entity.position().distanceToSqr(viewerPos) > RANGE_SQ) continue;
                    if (entity.position().distanceToSqr(frame.x(), frame.y(), frame.z()) < MIN_MOVE_SQ) continue;
                    if (seenRewindEntityIds == null) seenRewindEntityIds = new HashSet<>();
                    if (!seenRewindEntityIds.add(entity.getId())) continue;
                    byte kind = entity instanceof Player
                            ? ForesightSyncPayload.KIND_REWIND_PLAYER
                            : ForesightSyncPayload.KIND_REWIND_MOB;
                    out.add(new ForesightSyncPayload.Marker(
                            kind, entity.getId(),
                            frame.x(), frame.y(), frame.z(),
                            frame.yRot(), entity.getBbWidth(), entity.getBbHeight()
                    ));
                }
            }
        }

        return out;
    }

    public static void forget(UUID playerId) {
        PLAYERS_WITH_MARKERS.remove(playerId);
    }

    public static void forgetAndClear(ServerPlayer player) {
        if (PLAYERS_WITH_MARKERS.remove(player.getUUID())) {
            ModNetworking.sendToPlayer(player, new ForesightSyncPayload(List.of()));
        }
    }

    public static void clearAll() {
        PLAYERS_WITH_MARKERS.clear();
    }
}
