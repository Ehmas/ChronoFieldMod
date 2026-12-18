package com.chronofield.core;

import com.chronofield.ChronoFieldMod;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * World persistence for all ChronoFields in a ServerLevel using Minecraft 26.4 SavedDataType + Codec.
 */
public class ChronoFieldSavedData extends SavedData {
    private static final Identifier DATA_ID = Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "chronofields");

    public static final Codec<ChronoFieldSavedData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.LONG.optionalFieldOf("next_order", 1L).forGetter(d -> d.nextOrder),
            CompoundTag.CODEC.listOf().optionalFieldOf("fields", List.of()).forGetter(ChronoFieldSavedData::encodeFields)
    ).apply(instance, ChronoFieldSavedData::fromCodec));

    public static final SavedDataType<ChronoFieldSavedData> TYPE = new SavedDataType<>(
            DATA_ID,
            ChronoFieldSavedData::new,
            CODEC,
            DataFixTypes.LEVEL
    );

    private long nextOrder = 1L;
    private final Map<String, ChronoField> fields = new LinkedHashMap<>();

    public ChronoFieldSavedData() {}

    private static ChronoFieldSavedData fromCodec(long nextOrder, List<CompoundTag> fieldTags) {
        ChronoFieldSavedData data = new ChronoFieldSavedData();
        data.nextOrder = Math.max(1L, nextOrder);
        for (CompoundTag tag : fieldTags) {
            try {
                ChronoField field = ChronoField.loadFromTag(tag);
                data.fields.put(field.getId(), field);
            } catch (Exception e) {
                ChronoFieldMod.LOGGER.warn("Skipping malformed ChronoField entry during world load", e);
            }
        }
        return data;
    }

    private List<CompoundTag> encodeFields() {
        List<CompoundTag> list = new ArrayList<>(fields.size());
        for (ChronoField field : fields.values()) {
            if (field.isTemporary()) continue;
            list.add(field.saveToTag());
        }
        return list;
    }

    public long allocateOrder() {
        setDirty();
        return nextOrder++;
    }

    /** Allocates a monotonic order id for temporary fields without marking world data dirty. */
    public long allocateTransientOrder() {
        return nextOrder++;
    }

    public Map<String, ChronoField> getFieldsMap() {
        return fields;
    }

    public static ChronoFieldSavedData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(TYPE);
    }
}
