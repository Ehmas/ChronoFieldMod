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
import java.util.List;

/**
 * One run through a Chronometer Gate track: a frame every two ticks (the last one at the finish), packed into
 * 16 bytes each. Positions are relative to the start gate.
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

    private static final int VERSION = 1;
    private static final int MAX_PALETTE = 255;
    private static final int MAX_TEXT = 256;

    /** A moment of a run; {@code item} is the held item's id, empty for an empty hand. */
    public record Pose(float x, float y, float z, float yRot, float xRot, int flags, String item) {}

    private final String runner;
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
            out.writeInt(frames);
            out.write(data, 0, frames * FRAME_BYTES);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return bytes.toByteArray();
    }

    /** Null for anything that is not exactly what {@link #encode()} writes. */
    @Nullable
    public static GateRecording decode(byte[] bytes) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (in.readByte() != VERSION) return null;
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
