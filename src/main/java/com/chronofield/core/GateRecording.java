package com.chronofield.core;

import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One run through a Chronometer Gate track: a frame every two ticks (the last one at the finish), packed into
 * 16 bytes each, plus the blocks the runner changed and the places they hit. Positions are relative to the
 * start gate.
 */
public final class GateRecording {
    public static final int FRAME_TICKS = 2;
    public static final int MAX_TICKS = 12000;
    public static final int MAX_FRAMES = MAX_TICKS / FRAME_TICKS + 1;
    public static final int FRAME_BYTES = 16;

    public static final int SNEAKING = 1;
    public static final int SPRINTING = 2;
    public static final int SWINGING = 4;
    public static final int GLIDING = 8;

    public static final int MAX_CHANGES = 4096;
    public static final int MAX_HITS = 4096;
    /** {@link Hit#stage} of a blow to a creature. */
    public static final int STRIKE = 10;
    /** {@link Hit#stage} once the runner stops digging. */
    public static final int DIG_END = -1;

    private static final int VERSION = 2;
    /** Without changes and hits. */
    private static final int VERSION_MOVES_ONLY = 1;
    private static final int MAX_PALETTE = 255;
    private static final int MAX_TEXT = 256;

    /** A moment of a run; {@code item} is the held item's id, empty for an empty hand. */
    public record Pose(float x, float y, float z, float yRot, float xRot, int flags, String item) {}

    /** A block the runner placed or broke, with the written-out block states around it. */
    public record Change(int tick, int x, int y, int z, String before, String after) {}

    /**
     * A blow: {@code stage} is how far a block is dug (0-9), {@link #DIG_END} or {@link #STRIKE}. Dug blocks are
     * given by their corner, blows to creatures by the exact point.
     */
    public record Hit(int tick, float x, float y, float z, int stage) {}

    private final String runner;
    private final List<Change> changes = new ArrayList<>();
    private final List<Hit> hits = new ArrayList<>();
    private final List<String> palette = new ArrayList<>();
    private byte[] data = new byte[64 * FRAME_BYTES];
    private int frames;
    private int duration;

    public GateRecording(String runner) {
        this.runner = runner;
    }

    public String runner() {
        return runner;
    }

    public int duration() {
        return duration;
    }

    public int frames() {
        return frames;
    }

    public List<Change> changes() {
        return Collections.unmodifiableList(changes);
    }

    public List<Hit> hits() {
        return Collections.unmodifiableList(hits);
    }

    /** Appends a changed block; ticks never go back. */
    public boolean addChange(Change change) {
        if (changes.size() >= MAX_CHANGES || change.tick() > MAX_TICKS
                || change.before().length() > MAX_TEXT || change.after().length() > MAX_TEXT) return false;
        return changes.add(change);
    }

    /** Appends a blow; ticks never go back. */
    public boolean addHit(Hit hit) {
        if (hits.size() >= MAX_HITS || hit.tick() > MAX_TICKS) return false;
        return hits.add(hit);
    }

    /** Appends the frame for {@code tick}; refused once the time limit is passed. */
    public boolean add(int tick, Pose pose) {
        if (frames >= MAX_FRAMES || tick > MAX_TICKS) return false;
        int at = frames * FRAME_BYTES;
        if (at >= data.length) data = Arrays.copyOf(data, Math.min(data.length * 2, MAX_FRAMES * FRAME_BYTES));
        ByteBuffer.wrap(data, at, FRAME_BYTES)
                .putFloat(pose.x()).putFloat(pose.y()).putFloat(pose.z())
                .put(packAngle(pose.yRot())).put(packAngle(pose.xRot()))
                .put((byte) pose.flags()).put((byte) paletteIndex(pose.item()));
        frames++;
        duration = tick;
        return true;
    }

    /** The pose {@code tick} ticks into the run, interpolated between frames. */
    public Pose sample(int tick) {
        int clamped = Math.clamp(tick, 0, duration);
        if (clamped == duration) return frame(frames - 1);
        int index = clamped / FRAME_TICKS;
        Pose a = frame(index);
        Pose b = frame(index + 1);
        int start = index * FRAME_TICKS;
        int end = Math.min(start + FRAME_TICKS, duration);
        float t = (clamped - start) / (float) (end - start);
        float turn = ((b.yRot() - a.yRot()) % 360.0f + 540.0f) % 360.0f - 180.0f;
        return new Pose(a.x() + (b.x() - a.x()) * t, a.y() + (b.y() - a.y()) * t, a.z() + (b.z() - a.z()) * t,
                a.yRot() + turn * t, a.xRot() + (b.xRot() - a.xRot()) * t, a.flags(), a.item());
    }

    private Pose frame(int index) {
        ByteBuffer in = ByteBuffer.wrap(data, index * FRAME_BYTES, FRAME_BYTES);
        float x = in.getFloat();
        float y = in.getFloat();
        float z = in.getFloat();
        float yRot = unpackAngle(in.get());
        float xRot = unpackAngle(in.get());
        int flags = in.get();
        int item = in.get() & 0xFF;
        return new Pose(x, y, z, yRot, xRot, flags, item == 0 ? "" : palette.get(item - 1));
    }

    private int paletteIndex(String item) {
        if (item.isEmpty()) return 0;
        int index = palette.indexOf(item);
        if (index >= 0) return index + 1;
        if (palette.size() >= MAX_PALETTE) return 0;
        palette.add(item);
        return palette.size();
    }

    private static byte packAngle(float degrees) {
        return (byte) Math.round(degrees * 256.0f / 360.0f);
    }

    private static float unpackAngle(byte packed) {
        return packed * 360.0f / 256.0f;
    }

    public byte[] encode() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(VERSION);
            out.writeInt(duration);
            out.writeUTF(runner);
            out.writeByte(palette.size());
            for (String item : palette) out.writeUTF(item);
            writeChanges(out);
            writeHits(out);
            out.writeInt(frames);
            out.write(data, 0, frames * FRAME_BYTES);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return bytes.toByteArray();
    }

    private void writeChanges(DataOutputStream out) throws IOException {
        Map<String, Integer> states = new LinkedHashMap<>();
        for (Change change : changes) {
            states.putIfAbsent(change.before(), states.size());
            states.putIfAbsent(change.after(), states.size());
        }
        out.writeShort(states.size());
        for (String state : states.keySet()) out.writeUTF(state);
        out.writeShort(changes.size());
        for (Change change : changes) {
            out.writeShort(change.tick());
            out.writeInt(change.x());
            out.writeInt(change.y());
            out.writeInt(change.z());
            out.writeShort(states.get(change.before()));
            out.writeShort(states.get(change.after()));
        }
    }

    private void writeHits(DataOutputStream out) throws IOException {
        out.writeShort(hits.size());
        for (Hit hit : hits) {
            out.writeShort(hit.tick());
            out.writeByte(hit.stage());
            out.writeFloat(hit.x());
            out.writeFloat(hit.y());
            out.writeFloat(hit.z());
        }
    }

    private boolean readChanges(DataInputStream in, int duration) throws IOException {
        String[] states = new String[in.readUnsignedShort()];
        if (states.length > MAX_CHANGES * 2) return false;
        for (int i = 0; i < states.length; i++) {
            states[i] = in.readUTF();
            if (states[i].length() > MAX_TEXT) return false;
        }
        int count = in.readUnsignedShort();
        if (count > MAX_CHANGES) return false;
        int last = 0;
        for (int i = 0; i < count; i++) {
            int tick = in.readUnsignedShort();
            int x = in.readInt();
            int y = in.readInt();
            int z = in.readInt();
            int before = in.readUnsignedShort();
            int after = in.readUnsignedShort();
            if (tick < last || tick > duration || before >= states.length || after >= states.length) return false;
            changes.add(new Change(last = tick, x, y, z, states[before], states[after]));
        }
        return true;
    }

    private boolean readHits(DataInputStream in, int duration) throws IOException {
        int count = in.readUnsignedShort();
        if (count > MAX_HITS) return false;
        int last = 0;
        for (int i = 0; i < count; i++) {
            int tick = in.readUnsignedShort();
            int stage = in.readByte();
            float x = in.readFloat();
            float y = in.readFloat();
            float z = in.readFloat();
            if (tick < last || tick > duration || stage < DIG_END || stage > STRIKE
                    || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return false;
            hits.add(new Hit(last = tick, x, y, z, stage));
        }
        return true;
    }

    /** Null for anything that is not exactly what {@link #encode()} writes. */
    @Nullable
    public static GateRecording decode(byte[] bytes) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            int version = in.readByte();
            if (version != VERSION && version != VERSION_MOVES_ONLY) return null;
            int duration = in.readInt();
            if (duration < 1 || duration > MAX_TICKS) return null;
            String runner = in.readUTF();
            if (runner.length() > MAX_TEXT) return null;
            GateRecording recording = new GateRecording(runner);
            for (int i = in.readUnsignedByte(); i > 0; i--) {
                String item = in.readUTF();
                if (item.length() > MAX_TEXT) return null;
                recording.palette.add(item);
            }
            if (version != VERSION_MOVES_ONLY
                    && !(recording.readChanges(in, duration) && recording.readHits(in, duration))) return null;
            int frames = in.readInt();
            // One frame per FRAME_TICKS from tick 0, plus the one at the finish
            if (frames != (duration + FRAME_TICKS - 1) / FRAME_TICKS + 1 || in.available() != frames * FRAME_BYTES) {
                return null;
            }
            recording.data = in.readNBytes(frames * FRAME_BYTES);
            recording.frames = frames;
            recording.duration = duration;
            for (int i = 0; i < frames; i++) {
                ByteBuffer frame = ByteBuffer.wrap(recording.data, i * FRAME_BYTES, FRAME_BYTES);
                if (!Float.isFinite(frame.getFloat()) || !Float.isFinite(frame.getFloat())
                        || !Float.isFinite(frame.getFloat())
                        || (recording.data[i * FRAME_BYTES + FRAME_BYTES - 1] & 0xFF) > recording.palette.size()) {
                    return null;
                }
            }
            return recording;
        } catch (IOException e) {
            return null;
        }
    }
}
