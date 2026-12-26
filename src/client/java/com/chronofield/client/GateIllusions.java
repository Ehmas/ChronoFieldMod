package com.chronofield.client;

import com.chronofield.network.GateReplayPayload;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Blocks a Chronometer Gate replay shows differently from what the server has. Those next to the player are always
 * the real ones: the server moves the player among the real blocks, and would pull them back out of a missing one.
 */
public final class GateIllusions {
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    private static final double REAL_RANGE = 1.0;

    private static final class Illusion {
        private final BlockPos gate;
        private final BlockPos pos;
        private BlockState real;
        private BlockState shown;
        private boolean near;

        private Illusion(BlockPos gate, BlockPos pos, BlockState real) {
            this.gate = gate;
            this.pos = pos;
            this.real = real;
        }

        private BlockState visible() {
            return near ? real : shown;
        }
    }

    private static final Long2ObjectMap<Illusion> ILLUSIONS = new Long2ObjectOpenHashMap<>();
    /** The illusions lifted because the player is next to them. */
    private static final List<Illusion> LIFTED = new ArrayList<>();
    /** The level the illusions are in; a respawn may keep it. */
    @Nullable private static ClientLevel current;

    private GateIllusions() {}

    public static void clear() {
        ILLUSIONS.clear();
        LIFTED.clear();
        current = null;
    }

    public static void handle(ClientLevel level, GateReplayPayload payload) {
        if (level != current) {
            clear();
            current = level;
        }
        if (payload.reset()) endOthers(level, payload);
        for (GateReplayPayload.Cell cell : payload.cells()) {
            Illusion illusion = ILLUSIONS.get(cell.pos().asLong());
            if (illusion == null) {
                // Not part of the round, or the world has changed there since
                if (!payload.reset()) continue;
                illusion = new Illusion(payload.gate(), cell.pos(), level.getBlockState(cell.pos()));
                ILLUSIONS.put(cell.pos().asLong(), illusion);
            } else if (!illusion.gate.equals(payload.gate())) {
                continue;
            }
            illusion.shown = cell.state();
        }
        // Before anything is drawn or moves, so that no block vanishes under the player even for a moment
        tick(level, Minecraft.getInstance().player);
        for (GateReplayPayload.Cell cell : payload.cells()) {
            Illusion illusion = ILLUSIONS.get(cell.pos().asLong());
            if (illusion != null) apply(level, illusion);
        }
    }

    /** Ends the gate's illusions that are not in its new round. */
    private static void endOthers(ClientLevel level, GateReplayPayload payload) {
        Set<BlockPos> kept = new HashSet<>();
        for (GateReplayPayload.Cell cell : payload.cells()) kept.add(cell.pos());
        for (ObjectIterator<Illusion> all = ILLUSIONS.values().iterator(); all.hasNext(); ) {
            Illusion illusion = all.next();
            if (!illusion.gate.equals(payload.gate()) || kept.contains(illusion.pos)) continue;
            all.remove();
            LIFTED.remove(illusion);
            level.setBlock(illusion.pos, illusion.real, FLAGS);
        }
    }

    private static void apply(ClientLevel level, Illusion illusion) {
        level.setBlock(illusion.pos, illusion.visible(), FLAGS);
    }

    /** Lifts the illusions the player is about to touch and puts back those left behind. */
    public static void tick(ClientLevel level, LocalPlayer player) {
        if (ILLUSIONS.isEmpty() || player == null) return;
        if (level != current) {
            clear();
            return;
        }
        AABB reach = player.getRootVehicle().getBoundingBox().minmax(player.getBoundingBox())
                .expandTowards(player.getRootVehicle().getDeltaMovement()).inflate(REAL_RANGE);
        for (int i = LIFTED.size() - 1; i >= 0; i--) {
            Illusion illusion = LIFTED.get(i);
            if (reach.intersects(new AABB(illusion.pos))) continue;
            LIFTED.remove(i);
            illusion.near = false;
            apply(level, illusion);
        }
        for (BlockPos pos : BlockPos.betweenClosed(reach)) {
            Illusion illusion = ILLUSIONS.get(pos.asLong());
            if (illusion == null || illusion.near) continue;
            illusion.near = true;
            LIFTED.add(illusion);
            apply(level, illusion);
        }
    }

    /** What to show for a block the server says is now {@code state}. */
    public static BlockState onServerState(ClientLevel level, BlockPos pos, BlockState state) {
        if (ILLUSIONS.isEmpty() || level != current) return state;
        Illusion illusion = ILLUSIONS.get(pos.asLong());
        if (illusion == null) return state;
        if (!state.is(illusion.real.getBlock())) {
            // Someone built or broke here: that is no longer the replay's to hide
            ILLUSIONS.remove(pos.asLong());
            LIFTED.remove(illusion);
            return state;
        }
        illusion.real = state;
        return illusion.visible();
    }

    /** A chunk arrives with the real blocks. */
    public static void onChunkData(ClientLevel level, int chunkX, int chunkZ) {
        if (level != current) return;
        for (Illusion illusion : ILLUSIONS.values()) {
            if (illusion.pos.getX() >> 4 != chunkX || illusion.pos.getZ() >> 4 != chunkZ) continue;
            illusion.real = level.getBlockState(illusion.pos);
            apply(level, illusion);
        }
    }
}
