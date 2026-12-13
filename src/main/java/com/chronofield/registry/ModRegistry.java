package com.chronofield.registry;

import com.chronofield.ChronoFieldMod;
import com.chronofield.block.ChronoAnchorBlock;
import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.TemporalCapacitorBlock;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.entity.ChronoOrbEntity;
import com.chronofield.item.ChronoOrbItem;
import com.chronofield.item.DeathInsuranceItem;
import com.chronofield.item.PhaseCaliperItem;
import com.chronofield.item.PocketWatchItem;
import com.chronofield.loop.EchoPhantomEntity;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.sounds.BlockSoundSets;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;

public final class ModRegistry {
    public static final ResourceKey<Block> CHRONO_ANCHOR_BLOCK_KEY = blockKey("chrono_anchor");
    public static final ResourceKey<Item> CHRONO_ANCHOR_ITEM_KEY = itemKey("chrono_anchor");

    public static final ResourceKey<Block> TEMPORAL_CAPACITOR_BLOCK_KEY = blockKey("temporal_capacitor");
    public static final ResourceKey<Item> TEMPORAL_CAPACITOR_ITEM_KEY = itemKey("temporal_capacitor");

    public static final ResourceKey<Item> PHASE_CALIPER_ITEM_KEY = itemKey("phase_caliper");
    public static final ResourceKey<Item> CHRONO_ORB_ITEM_KEY = itemKey("chrono_orb");
    public static final ResourceKey<Item> POCKET_WATCH_ITEM_KEY = itemKey("pocket_watch");
    public static final ResourceKey<Item> DEATH_INSURANCE_ITEM_KEY = itemKey("death_insurance");
    public static final ResourceKey<EntityType<?>> ECHO_PHANTOM_ENTITY_KEY = entityKey("echo_phantom");
    public static final ResourceKey<EntityType<?>> CHRONO_ORB_ENTITY_KEY = entityKey("chrono_orb");

    public static Block CHRONO_ANCHOR_BLOCK;
    public static Item CHRONO_ANCHOR_ITEM;

    public static Block TEMPORAL_CAPACITOR_BLOCK;
    public static Item TEMPORAL_CAPACITOR_ITEM;

    public static Item PHASE_CALIPER_ITEM;
    public static Item CHRONO_ORB_ITEM;
    public static Item POCKET_WATCH_ITEM;
    public static Item DEATH_INSURANCE_ITEM;

    public static BlockEntityType<ChronoAnchorBlockEntity> CHRONO_ANCHOR_BE;
    public static BlockEntityType<TemporalCapacitorBlockEntity> TEMPORAL_CAPACITOR_BE;

    public static EntityType<EchoPhantomEntity> ECHO_PHANTOM_ENTITY;
    public static EntityType<ChronoOrbEntity> CHRONO_ORB_ENTITY;

    public static CreativeModeTab CHRONOFIELD_TAB;

    private ModRegistry() {}

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, path);
    }

    private static ResourceKey<Block> blockKey(String path) {
        return ResourceKey.create(Registries.BLOCK, id(path));
    }

    private static ResourceKey<Item> itemKey(String path) {
        return ResourceKey.create(Registries.ITEM, id(path));
    }

    private static ResourceKey<EntityType<?>> entityKey(String path) {
        return ResourceKey.create(Registries.ENTITY_TYPE, id(path));
    }

    public static void registerAll() {
        // 1. Blocks
        CHRONO_ANCHOR_BLOCK = Registry.register(
                BuiltInRegistries.BLOCK,
                CHRONO_ANCHOR_BLOCK_KEY,
                new ChronoAnchorBlock(BlockBehaviour.Properties.of()
                        .setId(CHRONO_ANCHOR_BLOCK_KEY)
                        .mapColor(MapColor.COLOR_CYAN)
                        .strength(4.5f, 3600000.0f)
                        .pushReaction(PushReaction.IMMOVEABLE)
                        .requiresCorrectToolForDrops()
                        .sound(BlockSoundSets.METAL)
                        .lightLevel(state -> state.getValue(ChronoAnchorBlock.ACTIVE) ? 10 : 2))
        );

        TEMPORAL_CAPACITOR_BLOCK = Registry.register(
                BuiltInRegistries.BLOCK,
                TEMPORAL_CAPACITOR_BLOCK_KEY,
                new TemporalCapacitorBlock(BlockBehaviour.Properties.of()
                        .setId(TEMPORAL_CAPACITOR_BLOCK_KEY)
                        .mapColor(MapColor.COLOR_PURPLE)
                        .strength(3.5f, 9.0f)
                        .requiresCorrectToolForDrops()
                        .sound(BlockSoundSets.AMETHYST_BLOCK)
                        .lightLevel(state -> state.getValue(TemporalCapacitorBlock.CHARGED) ? 8 : 1))
        );

        // 2. Items (3 minimalist core elements)
        CHRONO_ANCHOR_ITEM = Registry.register(
                BuiltInRegistries.ITEM,
                CHRONO_ANCHOR_ITEM_KEY,
                new BlockItem(CHRONO_ANCHOR_BLOCK, new Item.Properties()
                        .setId(CHRONO_ANCHOR_ITEM_KEY)
                        .useBlockDescriptionPrefix())
        );

        TEMPORAL_CAPACITOR_ITEM = Registry.register(
                BuiltInRegistries.ITEM,
                TEMPORAL_CAPACITOR_ITEM_KEY,
                new BlockItem(TEMPORAL_CAPACITOR_BLOCK, new Item.Properties()
                        .setId(TEMPORAL_CAPACITOR_ITEM_KEY)
                        .useBlockDescriptionPrefix())
        );

        PHASE_CALIPER_ITEM = Registry.register(
                BuiltInRegistries.ITEM,
                PHASE_CALIPER_ITEM_KEY,
                new PhaseCaliperItem(new Item.Properties()
                        .setId(PHASE_CALIPER_ITEM_KEY)
                        .stacksTo(1))
        );

        CHRONO_ORB_ITEM = Registry.register(
                BuiltInRegistries.ITEM,
                CHRONO_ORB_ITEM_KEY,
                new ChronoOrbItem(new Item.Properties()
                        .setId(CHRONO_ORB_ITEM_KEY)
                        .stacksTo(16))
        );

        POCKET_WATCH_ITEM = Registry.register(
                BuiltInRegistries.ITEM,
                POCKET_WATCH_ITEM_KEY,
                new PocketWatchItem(new Item.Properties()
                        .setId(POCKET_WATCH_ITEM_KEY)
                        .stacksTo(1))
        );

        DEATH_INSURANCE_ITEM = Registry.register(
                BuiltInRegistries.ITEM,
                DEATH_INSURANCE_ITEM_KEY,
                new DeathInsuranceItem(new Item.Properties()
                        .setId(DEATH_INSURANCE_ITEM_KEY)
                        .stacksTo(1))
        );

        // 3. BlockEntityTypes
        CHRONO_ANCHOR_BE = Registry.register(
                BuiltInRegistries.BLOCK_ENTITY_TYPE,
                id("chrono_anchor"),
                FabricBlockEntityTypeBuilder.create(ChronoAnchorBlockEntity::new, CHRONO_ANCHOR_BLOCK).build()
        );

        TEMPORAL_CAPACITOR_BE = Registry.register(
                BuiltInRegistries.BLOCK_ENTITY_TYPE,
                id("temporal_capacitor"),
                FabricBlockEntityTypeBuilder.create(TemporalCapacitorBlockEntity::new, TEMPORAL_CAPACITOR_BLOCK).build()
        );

        // 4. EntityType (Echo Phantom for Loop mode)
        ECHO_PHANTOM_ENTITY = Registry.register(
                BuiltInRegistries.ENTITY_TYPE,
                ECHO_PHANTOM_ENTITY_KEY,
                EntityType.Builder.<EchoPhantomEntity>of(EchoPhantomEntity::new, MobCategory.MISC)
                        .sized(0.6f, 1.8f)
                        .eyeHeight(1.62f)
                        .clientTrackingRange(8)
                        .updateInterval(1)
                        .fireImmune()
                        .noSave()
                        .build(ECHO_PHANTOM_ENTITY_KEY)
        );

        CHRONO_ORB_ENTITY = Registry.register(
                BuiltInRegistries.ENTITY_TYPE,
                CHRONO_ORB_ENTITY_KEY,
                EntityType.Builder.<ChronoOrbEntity>of(ChronoOrbEntity::new, MobCategory.MISC)
                        .sized(0.25f, 0.25f)
                        .clientTrackingRange(4)
                        .updateInterval(10)
                        .build(CHRONO_ORB_ENTITY_KEY)
        );

        // 5. Creative Tab
        CHRONOFIELD_TAB = Registry.register(
                BuiltInRegistries.CREATIVE_MODE_TAB,
                id("chronofield_tab"),
                FabricCreativeModeTab.builder()
                        .icon(() -> new ItemStack(CHRONO_ANCHOR_ITEM))
                        .title(Component.translatable("itemGroup.chronofield"))
                        .displayItems((params, output) -> {
                            output.accept(CHRONO_ANCHOR_ITEM);
                            output.accept(PHASE_CALIPER_ITEM);
                            output.accept(TEMPORAL_CAPACITOR_ITEM);
                            output.accept(CHRONO_ORB_ITEM);
                            output.accept(POCKET_WATCH_ITEM);
                            output.accept(DEATH_INSURANCE_ITEM);
                        })
                        .build()
        );
    }
}
