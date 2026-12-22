package com.chronofield.client;

import com.chronofield.core.TimeMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleOptions;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Strictly bounded, zero-server-cost client-side particle history for Rewind playback.
 * Records spawned particles inside operational non-Stasis/non-Anomaly fields and replays
 * them with reversed velocity when the field enters Rewind mode.
 */
public final class ClientParticleRewind {
    private static final int MAX_PARTICLES_PER_TICK = 16;
    private static final int MAX_TOTAL_PARTICLES_PER_FIELD = 2048;
    private static final int MAX_TICKS_PER_FIELD = 600;

    private record ParticleSample(ParticleOptions options, float x, float y, float z, float vx, float vy, float vz) {}

    private static final class FieldBuffer {
        final Deque<List<ParticleSample>> history = new ArrayDeque<>();
        final List<ParticleSample> pending = new ArrayList<>(8);
        int totalParticles;
        double replayAccumulator;

        void clear() {
            history.clear();
            pending.clear();
            totalParticles = 0;
            replayAccumulator = 0.0;
        }
    }

    private static final Map<String, FieldBuffer> BUFFERS = new HashMap<>();
    private static volatile boolean replaying = false;

    private ClientParticleRewind() {}

    public static void runSuppressed(Runnable action) {
        boolean prev = replaying;
        replaying = true;
        try {
            action.run();
        } finally {
            replaying = prev;
        }
    }

    public static void onParticleAdded(ParticleOptions options, double x, double y, double z,
                                       double vx, double vy, double vz) {
        if (replaying || options == null || !ClientFieldCache.hasAnyFields()) return;
        if (!Minecraft.getInstance().isSameThread()) return;
        ClientFieldCache.ClientField field = findRecordableFieldAt(x, y, z);
        if (field == null) return;
        FieldBuffer buf = BUFFERS.computeIfAbsent(field.id, k -> new FieldBuffer());
        if (buf.pending.size() >= MAX_PARTICLES_PER_TICK) return;
        buf.pending.add(new ParticleSample(options, (float) x, (float) y, (float) z, (float) vx, (float) vy, (float) vz));
    }

    private static ClientFieldCache.ClientField findRecordableFieldAt(double x, double y, double z) {
        ClientFieldCache.ClientField[] arr = ClientFieldCache.getFieldArray();
        for (int i = 0; i < arr.length; i++) {
            ClientFieldCache.ClientField f = arr[i];
            if ((!f.isAnchorField && f.rewindRecordedTicks <= 0) || !f.isOperational()) continue;
            if (f.mode == TimeMode.STASIS || f.mode == TimeMode.ANOMALY || f.mode == TimeMode.REWIND) continue;
            if (f.contains(x, y, z)) return f;
        }
        return null;
    }

    public static void onFieldClientTick(ClientFieldCache.ClientField field, ClientLevel level) {
        FieldBuffer buf = BUFFERS.get(field.id);
        if (buf == null) return;

        if (field.rewindRecordedTicks == 0 && field.mode != TimeMode.REWIND) {
            if (!buf.history.isEmpty() || !buf.pending.isEmpty()) {
                buf.clear();
            }
            return;
        }

        if (field.mode == TimeMode.REWIND && field.isOperational()) {
            buf.pending.clear();
            double speed = Math.max(0.5, Math.min(2.0, Math.abs(field.rewindSpeed)));
            buf.replayAccumulator += speed;
            int steps = (int) Math.floor(buf.replayAccumulator);
            buf.replayAccumulator -= steps;
            if (steps <= 0 || buf.history.isEmpty()) return;

            replaying = true;
            try {
                for (int s = 0; s < steps; s++) {
                    List<ParticleSample> slice = buf.history.pollLast();
                    if (slice == null) break;
                    buf.totalParticles = Math.max(0, buf.totalParticles - slice.size());
                    for (int i = 0; i < slice.size(); i++) {
                        ParticleSample p = slice.get(i);
                        level.addParticle(p.options(), p.x(), p.y(), p.z(), -p.vx(), -p.vy(), -p.vz());
                    }
                }
            } finally {
                replaying = false;
            }
            return;
        }

        if (!field.isOperational() || field.mode == TimeMode.STASIS || field.mode == TimeMode.ANOMALY) {
            buf.pending.clear();
            buf.replayAccumulator = 0.0;
            return;
        }

        buf.replayAccumulator = 0.0;
        List<ParticleSample> committed = buf.pending.isEmpty() ? List.of() : new ArrayList<>(buf.pending);
        buf.pending.clear();
        buf.history.addLast(committed);
        buf.totalParticles += committed.size();

        int maxTicks = Math.min(MAX_TICKS_PER_FIELD, Math.max(20, field.rewindMaxTicks));
        while (buf.history.size() > maxTicks || (buf.totalParticles > MAX_TOTAL_PARTICLES_PER_FIELD && buf.history.size() > 20)) {
            List<ParticleSample> evicted = buf.history.pollFirst();
            if (evicted != null) {
                buf.totalParticles = Math.max(0, buf.totalParticles - evicted.size());
            }
        }
    }

    public static void removeField(String fieldId) {
        BUFFERS.remove(fieldId);
    }

    public static void clear() {
        BUFFERS.clear();
        replaying = false;
    }
}
