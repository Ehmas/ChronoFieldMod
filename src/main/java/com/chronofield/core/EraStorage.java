package com.chronofield.core;

import org.jetbrains.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A region's worth of values as a palette and two bytes per position. */
public final class EraStorage<T> {
    private static final byte VERSION = 1;

    private final List<T> palette = new ArrayList<>();
    private final Map<T, Integer> ids = new HashMap<>();
    private final char[] cells;

    public EraStorage(int size, T fill) {
        cells = new char[size];
        id(fill);
    }

    private EraStorage(List<T> entries, char[] cells) {
        this.cells = cells;
        for (T entry : entries) {
            ids.putIfAbsent(entry, palette.size());
            palette.add(entry);
        }
    }

    public T get(int index) {
        return palette.get(cells[index]);
    }

    public void set(int index, T value) {
        cells[index] = (char) id(value);
    }

    private int id(T value) {
        Integer id = ids.get(value);
        if (id != null) return id;
        if (palette.size() > Character.MAX_VALUE) throw new IllegalStateException("Era palette is full");
        ids.put(value, palette.size());
        palette.add(value);
        return palette.size() - 1;
    }

    public List<T> palette() {
        return List.copyOf(palette);
    }

    /** A version byte followed by the palette number of every position. */
    public byte[] encode() {
        ByteBuffer buffer = ByteBuffer.allocate(1 + cells.length * Character.BYTES);
        buffer.put(VERSION);
        buffer.asCharBuffer().put(cells);
        return buffer.array();
    }

    /** Null unless {@code bytes} hold exactly {@code size} positions that all name a palette entry. */
    @Nullable
    public static <T> EraStorage<T> decode(List<T> palette, byte[] bytes, int size) {
        if (bytes.length != 1 + (long) size * Character.BYTES || bytes[0] != VERSION
                || palette.size() > Character.MAX_VALUE + 1) {
            return null;
        }
        char[] cells = new char[size];
        ByteBuffer.wrap(bytes, 1, bytes.length - 1).asCharBuffer().get(cells);
        for (char cell : cells) {
            if (cell >= palette.size()) return null;
        }
        return new EraStorage<>(palette, cells);
    }
}
