package com.chronofield.loop;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Compact NBT form of recorded frames and Ghost Worker actions, so recordings survive leaving the world.
 */
final class WorkerRecordingCodec {
    private static final int LONGS_PER_FRAME = 6;
    private static final int MAX_FRAMES = 1200; // the longest loop
    private static final long PRESENT = 1, SNEAKING = 2, SPRINTING = 4, SWINGING = 8, INTERACTED = 16;

    private WorkerRecordingCodec() {}

    static long[] encodeFrames(List<EchoFrame> frames) {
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

    static List<EchoFrame> decodeFrames(long[] data) {
        List<EchoFrame> frames = new ArrayList<>(data.length / LONGS_PER_FRAME);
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
            frames.add(new EchoFrame(
                    Double.longBitsToDouble(data[o + 1]),
                    Double.longBitsToDouble(data[o + 2]),
                    Double.longBitsToDouble(data[o + 3]),
                    Float.intBitsToFloat((int) (data[o + 4] >>> 32)),
                    Float.intBitsToFloat((int) data[o + 4]),
                    (flags & SNEAKING) != 0,
                    (flags & SPRINTING) != 0,
                    (flags & SWINGING) != 0,
                    (flags & INTERACTED) != 0 ? BlockPos.of(data[o + 5]) : null
            ));
        }
        return frames;
    }

    static CompoundTag encodeAction(int tick, WorkerAction action) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("Tick", tick);
        tag.putString("Kind", action.kind().name());
        tag.putLong("Pos", action.pos().asLong());
        tag.put("Before", encodeState(action.before()));
        tag.put("After", encodeState(action.after()));
        tag.putString("Item", BuiltInRegistries.ITEM.getKey(action.item()).toString());
        Vec3 origin = action.origin();
        if (origin != null && action.victim() != null) {
            tag.putDouble("OriginX", origin.x);
            tag.putDouble("OriginY", origin.y);
            tag.putDouble("OriginZ", origin.z);
            tag.putFloat("Damage", action.damage());
            tag.putString("Victim", BuiltInRegistries.ENTITY_TYPE.getKey(action.victim()).toString());
        }
        return tag;
    }

    private static final float MAX_ACTION_DAMAGE = 100.0f;

    static WorkerAction decodeAction(CompoundTag tag) {
        String victimId = tag.getStringOr("Victim", "");
        boolean attack = !victimId.isEmpty();
        EntityType<?> victim = null;
        Vec3 origin = null;
        if (attack) {
            Identifier parsedVictim = Identifier.tryParse(victimId);
            victim = parsedVictim != null ? BuiltInRegistries.ENTITY_TYPE.getValue(parsedVictim) : null;
            double ox = tag.getDoubleOr("OriginX", 0);
            double oy = tag.getDoubleOr("OriginY", 0);
            double oz = tag.getDoubleOr("OriginZ", 0);
            if (Double.isFinite(ox) && Double.isFinite(oy) && Double.isFinite(oz)) {
                origin = new Vec3(ox, oy, oz);
            } else {
                victim = null;
            }
        }
        float rawDamage = tag.getFloatOr("Damage", 0.0f);
        float damage = Float.isFinite(rawDamage) ? Math.clamp(rawDamage, 0.0f, MAX_ACTION_DAMAGE) : 0.0f;
        Identifier parsedItem = Identifier.tryParse(tag.getStringOr("Item", "minecraft:air"));
        return new WorkerAction(
                WorkerAction.Kind.valueOf(tag.getStringOr("Kind", "BREAK")),
                BlockPos.of(tag.getLongOr("Pos", 0L)),
                decodeState(tag.get("Before")),
                decodeState(tag.get("After")),
                parsedItem != null ? BuiltInRegistries.ITEM.getValue(parsedItem) : BuiltInRegistries.ITEM.getValue(Identifier.parse("minecraft:air")),
                origin,
                damage,
                victim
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
