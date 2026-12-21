package com.chronofield.registry;

import com.chronofield.ChronoFieldMod;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.block.ChronoAnchorBlock;
import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.ChronoRecorderBlock;
import com.chronofield.block.ChronoRecorderBlockEntity;
import com.chronofield.block.FluxRelayBlock;
import com.chronofield.block.FluxRelayBlockEntity;
import com.chronofield.block.ProjectileRedirectorBlock;
import com.chronofield.block.RestorationSealBlock;
import com.chronofield.block.RestorationSealBlockEntity;
import com.chronofield.block.TemporalSensorBlock;
import com.chronofield.block.TemporalSensorBlockEntity;
import com.chronofield.item.AgingWandItem;
import com.chronofield.item.ChronoArrowItem;
import com.chronofield.item.ChronoLensItem;
import com.chronofield.item.HourglassItem;
import com.chronofield.block.TemporalCapacitorBlock;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.entity.ChronoOrbEntity;
import com.chronofield.entity.ChronophageEntity;
import com.chronofield.item.ChronoOrbItem;
import com.chronofield.item.DeathInsuranceItem;
import com.chronofield.item.PhaseCaliperItem;
import com.chronofield.item.ParadoxMirrorItem;
import com.chronofield.item.PocketWatchItem;
import com.chronofield.item.RewindArrowItem;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.worldgen.WatchtowerStructure;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.TooltipDisplay;
import java.util.Locale;
import java.util.function.Consumer;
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

    public static final ResourceKey<Block> FLUX_RELAY_BLOCK_KEY = blockKey("flux_relay");
    public static final ResourceKey<Item> FLUX_RELAY_ITEM_KEY = itemKey("flux_relay");

    public static final ResourceKey<Block> RESTORATION_SEAL_BLOCK_KEY = blockKey("restoration_seal");
    public static final ResourceKey<Item> RESTORATION_SEAL_ITEM_KEY = itemKey("restoration_seal");
    public static final ResourceKey<Block> CHRONO_RECORDER_BLOCK_KEY = blockKey("chrono_recorder");
    public static final ResourceKey<Item> CHRONO_RECORDER_ITEM_KEY = itemKey("chrono_recorder");
    public static final ResourceKey<Block> TEMPORAL_SENSOR_BLOCK_KEY = blockKey("temporal_sensor");
    public static final ResourceKey<Item> TEMPORAL_SENSOR_ITEM_KEY = itemKey("temporal_sensor");
    public static final ResourceKey<Block> PROJECTILE_REDIRECTOR_BLOCK_KEY = blockKey("projectile_redirector");
    public static final ResourceKey<Item> PROJECTILE_REDIRECTOR_ITEM_KEY = itemKey("projectile_redirector");
    public static final ResourceKey<Item> HOURGLASS_ITEM_KEY = itemKey("hourglass");
    public static final ResourceKey<Item> AGING_WAND_ITEM_KEY = itemKey("aging_wand");
    public static final ResourceKey<Item> CHRONO_LENS_ITEM_KEY = itemKey("chrono_lens");
    public static final ResourceKey<Item> CHRONO_ARROW_ITEM_KEY = itemKey("chrono_arrow");
    public static final ResourceKey<Item> REWIND_ARROW_ITEM_KEY = itemKey("rewind_arrow");

    public static final ResourceKey<Item> PHASE_CALIPER_ITEM_KEY = itemKey("phase_caliper");
    public static final ResourceKey<Item> CHRONO_ORB_ITEM_KEY = itemKey("chrono_orb");
    public static final ResourceKey<Item> POCKET_WATCH_ITEM_KEY = itemKey("pocket_watch");
    public static final ResourceKey<Item> DEATH_INSURANCE_ITEM_KEY = itemKey("death_insurance");
    public static final ResourceKey<Item> PARADOX_MIRROR_ITEM_KEY = itemKey("paradox_mirror");
    public static final ResourceKey<EntityType<?>> ECHO_PHANTOM_ENTITY_KEY = entityKey("echo_phantom");
    public static final ResourceKey<EntityType<?>> CHRONO_ORB_ENTITY_KEY = entityKey("chrono_orb");
    public static final ResourceKey<EntityType<?>> CHRONOPHAGE_ENTITY_KEY = entityKey("chronophage");

    public static Block CHRONO_ANCHOR_BLOCK;
    public static Item CHRONO_ANCHOR_ITEM;

    public static Block TEMPORAL_CAPACITOR_BLOCK;
    public static Item TEMPORAL_CAPACITOR_ITEM;

    public static Block FLUX_RELAY_BLOCK;
    public static Item FLUX_RELAY_ITEM;

    public static Block RESTORATION_SEAL_BLOCK;
    public static Item RESTORATION_SEAL_ITEM;
    public static Block CHRONO_RECORDER_BLOCK;
    public static Item CHRONO_RECORDER_ITEM;
    public static Block TEMPORAL_SENSOR_BLOCK;
    public static Item TEMPORAL_SENSOR_ITEM;
    public static Block PROJECTILE_REDIRECTOR_BLOCK;
    public static Item PROJECTILE_REDIRECTOR_ITEM;
    public static Item HOURGLASS_ITEM;
    public static Item AGING_WAND_ITEM;
    public static Item CHRONO_LENS_ITEM;
    public static Item CHRONO_ARROW_ITEM;
    public static Item REWIND_ARROW_ITEM;

    public static BlockEntityType<RestorationSealBlockEntity> RESTORATION_SEAL_BE;
    public static BlockEntityType<ChronoRecorderBlockEntity> CHRONO_RECORDER_BE;
    public static BlockEntityType<TemporalSensorBlockEntity> TEMPORAL_SENSOR_BE;

    public static Item PHASE_CALIPER_ITEM;
    public static Item CHRONO_ORB_ITEM;
    public static Item POCKET_WATCH_ITEM;
    public static Item DEATH_INSURANCE_ITEM;
    public static Item PARADOX_MIRROR_ITEM;

    public static BlockEntityType<ChronoAnchorBlockEntity> CHRONO_ANCHOR_BE;
    public static BlockEntityType<TemporalCapacitorBlockEntity> TEMPORAL_CAPACITOR_BE;
    public static BlockEntityType<FluxRelayBlockEntity> FLUX_RELAY_BE;

    public static Holder<MobEffect> TEMPORAL_IMMUNITY_EFFECT;
    public static Holder<Potion> TEMPORAL_IMMUNITY_POTION;
    public static Holder<Potion> LONG_TEMPORAL_IMMUNITY_POTION;

    public static EntityType<EchoPhantomEntity> ECHO_PHANTOM_ENTITY;
    public static EntityType<ChronoOrbEntity> CHRONO_ORB_ENTITY;
    public static EntityType<ChronophageEntity> CHRONOPHAGE_ENTITY;
    public static StructureType<WatchtowerStructure> WATCHTOWER_STRUCTURE_TYPE;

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

        FLUX_RELAY_BLOCK = Registry.register(
                BuiltInRegistries.BLOCK,
                FLUX_RELAY_BLOCK_KEY,
                new FluxRelayBlock(BlockBehaviour.Properties.of()
                        .setId(FLUX_RELAY_BLOCK_KEY)
                        .mapColor(MapColor.COLOR_PURPLE)
                        .strength(3.0f, 9.0f)
                        .requiresCorrectToolForDrops()
                        .sound(BlockSoundSets.AMETHYST_BLOCK)
                        .lightLevel(state -> state.getValue(FluxRelayBlock.ACTIVE) ? 9 : 2))
        );

        RESTORATION_SEAL_BLOCK = Registry.register(BuiltInRegistries.BLOCK, RESTORATION_SEAL_BLOCK_KEY,
                new RestorationSealBlock(BlockBehaviour.Properties.of()
                        .setId(RESTORATION_SEAL_BLOCK_KEY)
                        .mapColor(MapColor.COLOR_LIGHT_BLUE)
                        .strength(5.0f, 3600000.0f)
                        .pushReaction(PushReaction.IMMOVEABLE)
                        .requiresCorrectToolForDrops()
                        .sound(BlockSoundSets.AMETHYST_BLOCK)
                        .lightLevel(state -> 6)));
        CHRONO_RECORDER_BLOCK = Registry.register(BuiltInRegistries.BLOCK, CHRONO_RECORDER_BLOCK_KEY,
                new ChronoRecorderBlock(BlockBehaviour.Properties.of()
                        .setId(CHRONO_RECORDER_BLOCK_KEY)
                        .mapColor(MapColor.COLOR_RED)
                        .strength(2.0f, 6.0f)
                        .pushReaction(PushReaction.IMMOVEABLE)
                        .sound(BlockSoundSets.COPPER)));
        TEMPORAL_SENSOR_BLOCK = Registry.register(BuiltInRegistries.BLOCK, TEMPORAL_SENSOR_BLOCK_KEY,
                new TemporalSensorBlock(BlockBehaviour.Properties.of()
                        .setId(TEMPORAL_SENSOR_BLOCK_KEY)
                        .mapColor(MapColor.COLOR_PURPLE)
                        .strength(2.0f, 6.0f)
                        .pushReaction(PushReaction.IMMOVEABLE)
                        .sound(BlockSoundSets.AMETHYST_BLOCK)
                        .lightLevel(state -> state.getValue(TemporalSensorBlock.POWER) > 0 ? 5 : 0)));

        PROJECTILE_REDIRECTOR_BLOCK = Registry.register(BuiltInRegistries.BLOCK, PROJECTILE_REDIRECTOR_BLOCK_KEY,
                new ProjectileRedirectorBlock(BlockBehaviour.Properties.of()
                        .setId(PROJECTILE_REDIRECTOR_BLOCK_KEY)
                        .mapColor(MapColor.COLOR_CYAN)
                        .strength(3.0f, 6.0f)
                        .requiresCorrectToolForDrops()
                        .sound(BlockSoundSets.COPPER)));

        // 2. Items
        RESTORATION_SEAL_ITEM = Registry.register(BuiltInRegistries.ITEM, RESTORATION_SEAL_ITEM_KEY,
                new BlockItem(RESTORATION_SEAL_BLOCK, new Item.Properties().setId(RESTORATION_SEAL_ITEM_KEY).useBlockDescriptionPrefix()));
        CHRONO_RECORDER_ITEM = Registry.register(BuiltInRegistries.ITEM, CHRONO_RECORDER_ITEM_KEY,
                new BlockItem(CHRONO_RECORDER_BLOCK, new Item.Properties().setId(CHRONO_RECORDER_ITEM_KEY).useBlockDescriptionPrefix()));
        TEMPORAL_SENSOR_ITEM = Registry.register(BuiltInRegistries.ITEM, TEMPORAL_SENSOR_ITEM_KEY,
                new BlockItem(TEMPORAL_SENSOR_BLOCK, new Item.Properties().setId(TEMPORAL_SENSOR_ITEM_KEY).useBlockDescriptionPrefix()));
        PROJECTILE_REDIRECTOR_ITEM = Registry.register(BuiltInRegistries.ITEM, PROJECTILE_REDIRECTOR_ITEM_KEY,
                new BlockItem(PROJECTILE_REDIRECTOR_BLOCK, new Item.Properties().setId(PROJECTILE_REDIRECTOR_ITEM_KEY).useBlockDescriptionPrefix()));
        HOURGLASS_ITEM = Registry.register(BuiltInRegistries.ITEM, HOURGLASS_ITEM_KEY,
                new HourglassItem(new Item.Properties().setId(HOURGLASS_ITEM_KEY).stacksTo(1)));
        AGING_WAND_ITEM = Registry.register(BuiltInRegistries.ITEM, AGING_WAND_ITEM_KEY,
                new AgingWandItem(new Item.Properties().setId(AGING_WAND_ITEM_KEY)
                        .durability(128)
                        .repairable(net.minecraft.world.item.Items.AMETHYST_SHARD)
                        .enchantable(12)));
        CHRONO_LENS_ITEM = Registry.register(BuiltInRegistries.ITEM, CHRONO_LENS_ITEM_KEY,
                new ChronoLensItem(new Item.Properties().setId(CHRONO_LENS_ITEM_KEY).stacksTo(1)));
        CHRONO_ARROW_ITEM = Registry.register(BuiltInRegistries.ITEM, CHRONO_ARROW_ITEM_KEY,
                new ChronoArrowItem(new Item.Properties().setId(CHRONO_ARROW_ITEM_KEY)
                        .dispensed(net.minecraft.core.dispenser.DispenseBehaviorIds.DEFAULT_PROJECTILE)));
        PARADOX_MIRROR_ITEM = Registry.register(BuiltInRegistries.ITEM, PARADOX_MIRROR_ITEM_KEY,
                new ParadoxMirrorItem(new Item.Properties().setId(PARADOX_MIRROR_ITEM_KEY).stacksTo(1)));
        REWIND_ARROW_ITEM = Registry.register(BuiltInRegistries.ITEM, REWIND_ARROW_ITEM_KEY,
                new RewindArrowItem(new Item.Properties().setId(REWIND_ARROW_ITEM_KEY)
                        .dispensed(net.minecraft.core.dispenser.DispenseBehaviorIds.DEFAULT_PROJECTILE)));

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
                        .useBlockDescriptionPrefix()) {
                    @Override
                    public void appendHoverText(ItemStack stack, TooltipContext context,
                                                TooltipDisplay tooltipDisplay,
                                                Consumer<Component> tooltipAdder,
                                                TooltipFlag flag) {
                        super.appendHoverText(stack, context, tooltipDisplay, tooltipAdder, flag);
                        double stored = TemporalCapacitorBlockEntity.getStoredFluxFromStack(stack);
                        if (stored > 0.0) {
                            double max = Math.max(100.0, ChronoFieldConfig.get().capacitorMaxFlux);
                            double clamped = Math.min(stored, max);
                            int pct = (int) Math.round((clamped / max) * 100.0);
                            tooltipAdder.accept(Component.translatable(
                                    "message.chronofield.capacitor_status",
                                    String.format(Locale.ROOT, "%.0f", clamped),
                                    String.format(Locale.ROOT, "%.0f", max),
                                    pct
                            ).withStyle(ChatFormatting.LIGHT_PURPLE));
                        }
                    }
                }
        );

        FLUX_RELAY_ITEM = Registry.register(
                BuiltInRegistries.ITEM,
                FLUX_RELAY_ITEM_KEY,
                new BlockItem(FLUX_RELAY_BLOCK, new Item.Properties()
                        .setId(FLUX_RELAY_ITEM_KEY)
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
                        .stacksTo(16)
                        .dispensed(net.minecraft.core.dispenser.DispenseBehaviorIds.DEFAULT_PROJECTILE))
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

        FLUX_RELAY_BE = Registry.register(
                BuiltInRegistries.BLOCK_ENTITY_TYPE,
                id("flux_relay"),
                FabricBlockEntityTypeBuilder.create(FluxRelayBlockEntity::new, FLUX_RELAY_BLOCK).build()
        );

        TEMPORAL_IMMUNITY_EFFECT = Registry.registerForHolder(
                BuiltInRegistries.MOB_EFFECT,
                id("temporal_immunity"),
                new MobEffect(MobEffectCategory.BENEFICIAL, 0xA855F7) {}
        );
        TEMPORAL_IMMUNITY_POTION = Registry.registerForHolder(
                BuiltInRegistries.POTION,
                id("temporal_immunity"),
                new Potion("temporal_immunity", new MobEffectInstance(TEMPORAL_IMMUNITY_EFFECT, 3000))
        );
        LONG_TEMPORAL_IMMUNITY_POTION = Registry.registerForHolder(
                BuiltInRegistries.POTION,
                id("long_temporal_immunity"),
                new Potion("temporal_immunity", new MobEffectInstance(TEMPORAL_IMMUNITY_EFFECT, 7200))
        );

        RESTORATION_SEAL_BE = Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, id("restoration_seal"),
                FabricBlockEntityTypeBuilder.create(RestorationSealBlockEntity::new, RESTORATION_SEAL_BLOCK).build());
        CHRONO_RECORDER_BE = Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, id("chrono_recorder"),
                FabricBlockEntityTypeBuilder.create(ChronoRecorderBlockEntity::new, CHRONO_RECORDER_BLOCK).build());
        TEMPORAL_SENSOR_BE = Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, id("temporal_sensor"),
                FabricBlockEntityTypeBuilder.create(TemporalSensorBlockEntity::new, TEMPORAL_SENSOR_BLOCK).build());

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

        CHRONOPHAGE_ENTITY = Registry.register(
                BuiltInRegistries.ENTITY_TYPE,
                CHRONOPHAGE_ENTITY_KEY,
                EntityType.Builder.<ChronophageEntity>of(ChronophageEntity::new, MobCategory.MONSTER)
                        .sized(0.7f, 2.9f)
                        .eyeHeight(2.55f)
                        .clientTrackingRange(8)
                        .build(CHRONOPHAGE_ENTITY_KEY)
        );
        FabricDefaultAttributeRegistry.register(CHRONOPHAGE_ENTITY, ChronophageEntity.createAttributes());

        WATCHTOWER_STRUCTURE_TYPE = Registry.register(
                BuiltInRegistries.STRUCTURE_TYPE,
                id("watchtower"),
                () -> WatchtowerStructure.CODEC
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
                            output.accept(FLUX_RELAY_ITEM);
                            output.accept(CHRONO_ORB_ITEM);
                            output.accept(POCKET_WATCH_ITEM);
                            output.accept(DEATH_INSURANCE_ITEM);
                            output.accept(PARADOX_MIRROR_ITEM);
                            output.accept(HOURGLASS_ITEM);
                            output.accept(AGING_WAND_ITEM);
                            output.accept(CHRONO_LENS_ITEM);
                            output.accept(CHRONO_ARROW_ITEM);
                            output.accept(REWIND_ARROW_ITEM);
                            output.accept(RESTORATION_SEAL_ITEM);
                            output.accept(CHRONO_RECORDER_ITEM);
                            output.accept(TEMPORAL_SENSOR_ITEM);
                            output.accept(PROJECTILE_REDIRECTOR_ITEM);
                            output.accept(PotionContents.createItemStack(Items.POTION, TEMPORAL_IMMUNITY_POTION));
                            output.accept(PotionContents.createItemStack(Items.SPLASH_POTION, TEMPORAL_IMMUNITY_POTION));
                        })
                        .build()
        );
    }
}
