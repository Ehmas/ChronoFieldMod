package com.chronofield.core;

import com.chronofield.ChronoFieldMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;

public final class ChronoFieldTags {
    /** Entity tag on items a player dropped: rewinding leaves them alone. */
    public static final String PLAYER_DROP = "chronofield.player_drop";

    public static final TagKey<EntityType<?>> IMMUNE_ENTITIES = TagKey.create(
            Registries.ENTITY_TYPE,
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "immune_entities")
    );

    public static final TagKey<Block> IMMUNE_BLOCKS = TagKey.create(
            Registries.BLOCK,
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "immune_blocks")
    );

    /** Blocks an Era Shifter never takes out of the world or puts into it. */
    public static final TagKey<Block> ERA_SHIFTER_BLACKLIST = TagKey.create(
            Registries.BLOCK,
            Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "era_shifter_blacklist")
    );

    private ChronoFieldTags() {}
}
