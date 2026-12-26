package com.chronofield.loop;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Compact NBT form of recorded frames and Ghost Worker actions, so recordings survive leaving the world.
 */
public final class WorkerRecordingCodec {
    private static final int LONGS_PER_FRAME = 6;
    private static final int MAX_FRAMES = 1200; // the longest loop
    private static final long PRESENT = 1, SNEAKING = 2, SPRINTING = 4, SWINGING = 8, INTERACTED = 16;

    private WorkerRecordingCodec() {}

    public static long[] encodeFrames(List<EchoFrame> frames) {
        long[] data = new long[frames.size() * LONGS_PER_FRAME];
        for (int i = 0; i < frames.size(); i++) {
            EchoFrame f = frames.get(i);
            if (f == null) continue; // stays all zero: the player was outside the field
            int o = i * LONGS_PER_FRAME;
            BlockPos interacted = f.interactedBlock();
            data[o] = PRESENT | (f.sneaking() ? SNEAKING : 0) | (f.sprinting() ? SPRINTING : 0)
                    | (f.swinging() ? SWINGING : 0) | (interacted != null ? INTERACTED : 0);
            data[o + 1] = Double.doubleToLongBits(f.x());
            data[o + 2] = Double.doubleToLongBits(f.y());
            data[o + 3] = Double.doubleToLongBits(f.z());
            data[o + 4] = ((long) Float.floatToIntBits(f.yRot()) << 32) | (Float.floatToIntBits(f.xRot()) & 0xFFFFFFFFL);
            data[o + 5] = interacted != null ? interacted.asLong() : 0L;
        }
        return data;
    }

    public static List<EchoFrame> decodeFrames(long[] data) {
        List<EchoFrame> frames = new ArrayList<>(Math.min(MAX_FRAMES, data.length / LONGS_PER_FRAME));
        for (int o = 0; o + LONGS_PER_FRAME <= data.length && frames.size() < MAX_FRAMES; o += LONGS_PER_FRAME) {
            long flags = data[o];
            if ((flags & PRESENT) == 0) {
                frames.add(null);
                continue;
            }
            // An edited save must not put an entity at NaN or infinity
            if (!Double.isFinite(Double.longBitsToDouble(data[o + 1]))
                    || !Double.isFinite(Double.longBitsToDouble(data[o + 2]))
                    || !Double.isFinite(Double.longBitsToDouble(data[o + 3]))) {
                frames.add(null);
                continue;
            }
            float yRot = Float.intBitsToFloat((int) (data[o + 4] >>> 32));
            float xRot = Float.intBitsToFloat((int) data[o + 4]);
            if (!Float.isFinite(yRot)) yRot = 0.0f;
            if (!Float.isFinite(xRot)) xRot = 0.0f;
            frames.add(new EchoFrame(
                    Double.longBitsToDouble(data[o + 1]),
                    Double.longBitsToDouble(data[o + 2]),
                    Double.longBitsToDouble(data[o + 3]),
                    yRot,
                    xRot,
                    (flags & SNEAKING) != 0,
                    (flags & SPRINTING) != 0,
                    (flags & SWINGING) != 0,
                    (flags & INTERACTED) != 0 ? BlockPos.of(data[o + 5]) : null
            ));
        }
        return frames;
    }

    /** Run-length encodes held item transitions across recorded frames for tiny NBT footprint. */
    public static ListTag encodeHeldItems(List<EchoFrame> frames) {
        ListTag list = new ListTag();
        Item last = Items.AIR;
        for (int i = 0; i < frames.size(); i++) {
            EchoFrame f = frames.get(i);
            if (f == null) continue;
            Item current = f.heldItem() != null ? f.heldItem() : Items.AIR;
            if (current != last) {
                CompoundTag entry = new CompoundTag();
                entry.putInt("T", i);
                entry.putString("I", BuiltInRegistries.ITEM.getKey(current).toString());
                list.add(entry);
                last = current;
            }
        }
        return list;
    }

    /** Applies run-length encoded held item transitions back onto decoded frames. */
    public static void applyHeldItems(List<EchoFrame> frames, ListTag heldItems) {
        if (heldItems == null || heldItems.isEmpty() || frames.isEmpty()) return;
        int entryCount = Math.min(heldItems.size(), MAX_FRAMES);
        int nextIdx = 0;
        int nextTick = heldItems.getCompoundOrEmpty(0).getIntOr("T", Integer.MAX_VALUE);
        Item current = Items.AIR;
        for (int i = 0; i < frames.size(); i++) {
            while (nextIdx < entryCount && nextTick <= i) {
                CompoundTag entry = heldItems.getCompoundOrEmpty(nextIdx);
                Identifier parsed = Identifier.tryParse(entry.getStringOr("I", "minecraft:air"));
                current = parsed != null ? BuiltInRegistries.ITEM.getValue(parsed) : Items.AIR;
                nextIdx++;
                nextTick = nextIdx < entryCount
                        ? heldItems.getCompoundOrEmpty(nextIdx).getIntOr("T", Integer.MAX_VALUE)
                        : Integer.MAX_VALUE;
            }
            EchoFrame f = frames.get(i);
            if (f != null && current != Items.AIR) {
                frames.set(i, f.withHeldItem(current));
            }
        }
    }

    public static CompoundTag encodeAction(int tick, WorkerAction action) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("Tick", tick);
        tag.putString("Kind", action.kind().name());
        tag.putLong("Pos", action.pos().asLong());
        tag.put("Before", encodeState(action.before()));
        tag.put("After", encodeState(action.after()));
        tag.putString("Item", BuiltInRegistries.ITEM.getKey(action.item()).toString());
        Vec3 origin = action.origin();
        if (origin != null) {
            tag.putDouble("OriginX", origin.x);
            tag.putDouble("OriginY", origin.y);
            tag.putDouble("OriginZ", origin.z);
        }
        if (action.victim() != null) {
            tag.putFloat("Damage", action.damage());
            tag.putString("Victim", BuiltInRegistries.ENTITY_TYPE.getKey(action.victim()).toString());
        }
        Vec3 velocity = action.velocity();
        if (velocity != null) {
            tag.putDouble("VelX", velocity.x);
            tag.putDouble("VelY", velocity.y);
            tag.putDouble("VelZ", velocity.z);
            tag.putFloat("Damage", action.damage());
        }
        if (action.ammo() != null && action.ammo() != Items.AIR) {
            tag.putString("Ammo", BuiltInRegistries.ITEM.getKey(action.ammo()).toString());
        }
        return tag;
    }

    private static final float MAX_ACTION_DAMAGE = 100.0f;
    private static final double MAX_ARROW_SPEED = 4.0;

    public static WorkerAction decodeAction(CompoundTag tag) {
        WorkerAction.Kind kind;
        try {
            kind = WorkerAction.Kind.valueOf(tag.getStringOr("Kind", "BREAK"));
        } catch (IllegalArgumentException e) {
            kind = WorkerAction.Kind.BREAK;
        }
        String victimId = tag.getStringOr("Victim", "");
        EntityType<?> victim = null;
        Vec3 origin = null;
        if (tag.contains("OriginX") || !victimId.isEmpty()) {
            double ox = tag.getDoubleOr("OriginX", Double.NaN);
            double oy = tag.getDoubleOr("OriginY", Double.NaN);
            double oz = tag.getDoubleOr("OriginZ", Double.NaN);
            if (Double.isFinite(ox) && Double.isFinite(oy) && Double.isFinite(oz)) {
                origin = new Vec3(ox, oy, oz);
            }
        }
        if (!victimId.isEmpty() && origin != null) {
            Identifier parsedVictim = Identifier.tryParse(victimId);
            victim = parsedVictim != null ? BuiltInRegistries.ENTITY_TYPE.getOptional(parsedVictim).orElse(null) : null;
        }
        Vec3 velocity = null;
        if (tag.contains("VelX")) {
            double vx = tag.getDoubleOr("VelX", Double.NaN);
            double vy = tag.getDoubleOr("VelY", Double.NaN);
            double vz = tag.getDoubleOr("VelZ", Double.NaN);
            if (Double.isFinite(vx) && Double.isFinite(vy) && Double.isFinite(vz)) {
                Vec3 v = new Vec3(vx, vy, vz);
                double len = v.length();
                velocity = len > MAX_ARROW_SPEED ? v.scale(MAX_ARROW_SPEED / len) : v;
            }
        }
        float rawDamage = tag.getFloatOr("Damage", 0.0f);
        float damage = Float.isFinite(rawDamage) ? Math.clamp(rawDamage, 0.0f, MAX_ACTION_DAMAGE) : 0.0f;
        Identifier parsedItem = Identifier.tryParse(tag.getStringOr("Item", "minecraft:air"));
        Item item = parsedItem != null ? BuiltInRegistries.ITEM.getValue(parsedItem) : Items.AIR;
        Identifier parsedAmmo = Identifier.tryParse(tag.getStringOr("Ammo", "minecraft:air"));
        Item ammo = parsedAmmo != null ? BuiltInRegistries.ITEM.getValue(parsedAmmo) : Items.AIR;
        return new WorkerAction(
                kind,
                BlockPos.of(tag.getLongOr("Pos", 0L)),
                decodeState(tag.get("Before")),
                decodeState(tag.get("After")),
                item,
                origin,
                damage,
                victim,
                velocity,
                ammo
        );
    }

    static Tag encodeState(BlockState state) {
        return BlockState.CODEC.encodeStart(NbtOps.INSTANCE, state).getOrThrow();
    }

    /**
     * Takes any tag type: default states are written as a plain string, others as a compound.
     * A block from a mod that is gone decodes as air, which workers never act on.
     */
    static BlockState decodeState(@Nullable Tag tag) {
        if (tag == null) return Blocks.AIR.defaultBlockState();
        return BlockState.CODEC.parse(NbtOps.INSTANCE, tag).result().orElse(Blocks.AIR.defaultBlockState());
    }
}
