package com.chronofield.feature;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TimeMode;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Hourglass: a short slow-motion bubble centred on its user. The user is exempt, so for a few seconds
 * everything around them moves at a quarter of the speed while they do not.
 */
public final class HourglassBubbles {
    private record Bubble(ResourceKey<Level> dimension, String fieldId) {}

    private static final Map<UUID, Bubble> ACTIVE = new HashMap<>();

    private HourglassBubbles() {}

    public static boolean isActive(UUID playerId) {
        return ACTIVE.containsKey(playerId);
    }

    /** Opens a bubble around the player; returns false if one is already open. */
    public static boolean start(ServerPlayer player) {
        if (!player.isAlive() || player.isSpectator() || ACTIVE.containsKey(player.getUUID())) return false;
        ChronoFieldConfig cfg = ChronoFieldConfig.get();
        ChronoField field = ChronoFieldManager.get(player.level()).createTemporarySphereField(ChronoFieldManager.HOURGLASS_PREFIX,
                center(player), cfg.hourglassRadius, TimeMode.DILATION, cfg.hourglassTimeScale,
                cfg.hourglassDurationTicks, player.getUUID());
        ACTIVE.put(player.getUUID(), new Bubble(player.level().dimension(), field.getId()));
        return true;
    }

    /** Runs before the levels tick, so the bubble is where its user is when entities move. */
    public static void tick(MinecraftServer server) {
        if (ACTIVE.isEmpty()) return;
        Iterator<Map.Entry<UUID, Bubble>> it = ACTIVE.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Bubble> entry = it.next();
            Bubble bubble = entry.getValue();
            ServerLevel level = server.getLevel(bubble.dimension());
            ChronoFieldManager manager = level != null ? ChronoFieldManager.getIfPresent(level) : null;
            ChronoField field = manager != null ? manager.getField(bubble.fieldId()) : null;
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (field == null) {
                it.remove();
                continue;
            }
            if (player == null || !player.isAlive() || player.isRemoved() || player.isSpectator() || player.level() != level) {
                manager.removeField(field.getId());
                it.remove();
                continue;
            }
            manager.moveSphereField(field, center(player));
        }
    }

    /** Ends the bubble of a player who left. */
    public static void stop(MinecraftServer server, UUID playerId) {
        Bubble bubble = ACTIVE.remove(playerId);
        if (bubble == null) return;
        ServerLevel level = server.getLevel(bubble.dimension());
        ChronoFieldManager manager = level != null ? ChronoFieldManager.getIfPresent(level) : null;
        if (manager != null) manager.removeField(bubble.fieldId());
    }

    public static void clearAll() {
        ACTIVE.clear();
    }

    private static Vec3 center(ServerPlayer player) {
        return player.position().add(0.0, player.getBbHeight() * 0.5, 0.0);
    }
}
