package com.chronofield.gametest;

import com.chronofield.ChronoFieldMod;
import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.FluxRelayBlockEntity;
import com.chronofield.block.TemporalCapacitorBlock;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.client.ClientFieldCache;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.AnomalyChaos;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.OverlapRule;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TemporalTickScheduler;
import com.chronofield.core.TimeMode;
import com.chronofield.entity.ChronoOrbEntity;
import com.chronofield.entity.ChronophageEntity;
import com.chronofield.feature.ChronophageSpawner;
import com.chronofield.feature.ParadoxEchoes;
import com.chronofield.feature.RewindMarks;
import com.chronofield.feature.TemporalRiftSpawner;
import com.chronofield.feature.TimeDebts;
import com.chronofield.feature.TimeSiphons;
import com.chronofield.item.ChronoOrbItem;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.loop.WorkerAction;
import com.chronofield.loop.WorkerExecutor;
import com.chronofield.network.FieldSyncPayload;
import com.chronofield.network.UpdateAnchorPayload;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import com.chronofield.watch.PocketWatchRewinder;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.EnchantmentTags;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.equine.Horse;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * Adversarial scenarios: item duplication, item loss, state leaking into the save, and
 * worker / watch edge cases. Every scenario runs even if an earlier one failed.
 */
@SuppressWarnings("UnstableApiUsage")
public class ChronoFieldBugGameTest implements FabricClientGameTest {
    private final List<String> failures = new ArrayList<>();
    private final String testFilter = System.getProperty("chronofield.testFilter", "").trim().toLowerCase(java.util.Locale.ROOT);
    private ClientGameTestContext context;
    private TestSingleplayerContext sp;
    private BlockPos origin;
    private int arenas;

    private interface Scenario {
        void run(BlockPos c) throws Exception;
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        this.context = context;
        TestWorldSave save;
        BlockPos loopBlock;
        BlockPos frozenAt;
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            this.sp = world;
            context.waitTicks(30);
            server((level, player) -> origin = player.blockPosition().offset(0, 0, 8));

            scenario("stasis entities are saved as they really are", this::stasisSave);
            scenario("rewound entities are saved as they really are", this::rewindSave);
            scenario("rewind does not duplicate merged item stacks", this::mergeDupe);
            scenario("rewind does not duplicate a mined and collected block", this::mineDupe);
            scenario("rewind does not delete items a player dropped", this::droppedItemsKept);
            scenario("rewind does not duplicate items a hopper took", this::hopperDupe);
            scenario("rewind does not duplicate a collected arrow", this::arrowDupe);
            scenario("loop playback does not swallow placed blocks", this::loopPlacement);
            scenario("crafting grid works inside a loop", this::craftingInLoop);
            scenario("capacitor only takes experience the player has", this::capacitorExperience);
            scenario("/kill works while protected", this::killWhileProtected);
            scenario("watch restores blocks whose drops merged", this::watchMergedDrops);
            scenario("watch restores a placement next to a hopper", this::watchBesideHopper);
            scenario("insurance saves from the void", this::insuranceVoid);
            scenario("workers place wall torches", this::workerWallTorch);
            scenario("workers leave unripe cocoa", this::workerCocoa);
            scenario("echoes cannot hit through walls", this::echoThroughWall);
            scenario("echoes spare tamed horses", this::echoTamedHorse);

            scenario("rewind restores a broken chest without copying its contents", this::chestContents);
            scenario("rewind revives a mob without copying its loot", this::mobLoot);
            scenario("rewind does not duplicate fallen sand", this::fallenSand);
            scenario("overdubbing does not consume placed blocks", this::overdubPlacement);
            scenario("watch restores doors, beds and attached blocks", this::watchMultiBlocks);
            scenario("workers do not imitate what the watch undid", this::watchRetractsWork);
            scenario("insurance saves from a deadly fall", this::insuranceFall);
            scenario("right-clicking the watch rewinds", this::realClickWatch);
            scenario("a refused placement leaves the client in sync", this::realClickRefusedPlacement);
            scenario("workers are switched on and watched through the real screen", this::realScreen);

            scenario("the caliper cannot move a field far from its anchor", this::farBounds);
            scenario("a forged recording cannot turn one block into another", this::forgedRecording);
            scenario("a fast arrow stops at the edge of a stasis field", this::fastArrowStopsAtEdge);
            scenario("rewind does not duplicate a broken chest whose drops were stashed", this::chestBreakStashDupe);
            scenario("double chest inside a loop cannot be looted from outside", this::doubleChestLoopAntiDupe);
            scenario("hopper cannot loot a virtual chest during loop playback", this::hopperVirtualChestLoopDupe);
            scenario("rewind does not duplicate an item merged across the field boundary", this::boundaryMergeDupe);
            scenario("watch does not restore TNT ignited by placing redstone", this::watchRedstoneTntExploit);
            scenario("watch does not refund an altered stacked slab", this::watchStackedSlabDupe);
            scenario("a forged air worker recording cannot place blocks from empty slots", this::workerForgedAirPlacement);
            scenario("capacitor only takes the XP needed to top off", this::capacitorDoesNotWasteXp);
            scenario("starved survival dilation anchor stays starved without flickering", this::survivalFluxStarvationStaysStarved);
            scenario("overlap rules resolve speed and ticks accurately", this::overlapRulesResolveCorrectly);
            scenario("temporal bookmark locks, returns, and uses configurable cooldown", this::temporalBookmarkAndConfigCooldown);
            scenario("workers shoot recorded arrows and show held items", this::workerBowAndHeldItem);
            scenario("workers till farmland and harvest sweet berries", this::workerInteractions);
            scenario("chrono orb accelerate mode creates fast temporary field", this::chronoOrbAccelerateMode);
            scenario("capacitor accepts amethyst fuel and resonance bonus", this::capacitorItemFeedingAndResonance);
            scenario("bugfix_verify: rewind restores mob head rotation and fire state", this::rewindMobHeadAndFire);
            scenario("bugfix_verify: slow dilation slows redstone repeaters", this::slowDilationRedstone);
            scenario("v12_verify: survival capacitor starts at 0 flux and preserves flux when mined", this::survivalCapacitorZeroStartAndPreservesFlux);
            scenario("v12_verify: rewind blocks pickup_all double-click diamond dupe", this::rewindPickupAllAntiDupe);
            scenario("v12_verify: ephemeral loop protects player items from shift-click loss", this::ephemeralLoopShiftClickProtected);
            scenario("v12_verify: rewind does not duplicate stripped armor stand equipment", this::rewindArmorStandAntiDupe);
            scenario("v12_verify: held frozen explosions are discarded when rewind begins", this::frozenExplosionClearedOnRewind);
            scenario("v12_verify: multiplayer range-entry sync, custom box preservation, and survival stasis flag", this::multiplayerSyncAndConfigSafety);
            scenario("player_time_verify: non-exempt player freezes in stasis and scales walk speed in slow-motion", this::nonExemptPlayerStasisAndSlowMo);
            scenario("stasis_look_lock_verify: non-exempt player cannot turn in stasis or chrono orb, but can open chat and inventory", this::stasisLookLockAndGui);
            scenario("temporal_ward_verify: temporal ward armor protects players and mobs from all temporal effects", this::temporalWardArmor);
            scenario("v13_features_verify: temporal immunity potion, time siphon + arrows, accelerated player, flux relay, and chaotic anomaly rift", this::v13FeaturesVerify);
            scenario("chronophage_v2_verify: enderman scale, 1x safety, stress, small-anchor spawn, tether, wither targeting, and relay flux drain", this::chronophageV2Verify);

            AtomicReference<BlockPos> frozen = new AtomicReference<>(origin);
            boolean runReloadFrozen = matchesFilter("a frozen item falls again after a restart");
            boolean runReloadLoop = matchesFilter("a loop left in unloaded chunks does not stay virtual");
            if (runReloadFrozen) {
                scenario("freeze an item before quitting", c -> frozen.set(freezeItem()));
            }
            frozenAt = frozen.get();

            AtomicReference<BlockPos> away = new AtomicReference<>(origin);
            if (runReloadLoop) {
                scenario("set up a loop and walk away", c -> away.set(setUpLoopThenWalkAway()));
            }
            loopBlock = away.get();
            save = (runReloadFrozen || runReloadLoop) ? world.getWorldSave() : null;
        }
        if (save != null) {
            try (TestSingleplayerContext world = save.open()) {
                this.sp = world;
                scenario("a frozen item falls again after a restart", c -> frozenAfterReload(frozenAt));
                scenario("a loop left in unloaded chunks does not stay virtual", c -> loopAfterReload(loopBlock));
            }
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("ChronoFieldBugGameTest FAILED:\n - " + String.join("\n - ", failures));
        }
        ChronoFieldMod.LOGGER.info("[BugTest] ALL SCENARIOS PASSED");
    }

    // ---- Framework ----

    private boolean matchesFilter(String name) {
        return testFilter.isEmpty() || name.toLowerCase(java.util.Locale.ROOT).contains(testFilter);
    }

    private void scenario(String name, Scenario body) {
        if (!matchesFilter(name)) return;
        try {
            body.run(origin);
            ChronoFieldMod.LOGGER.info("[BugTest] PASS {}", name);
        } catch (Throwable t) {
            failures.add(name + ": " + t.getMessage());
            ChronoFieldMod.LOGGER.error("[BugTest] FAIL {}", name, t);
        }
    }

    private void server(BiConsumer<ServerLevel, ServerPlayer> action) {
        sp.getServer().runOnServer(server -> {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            action.accept(player.level(), player);
        });
    }

    /** A fresh stone floor with air above; the player is moved next to it in survival. */
    private BlockPos arena() {
        int index = arenas++;
        BlockPos c = origin.offset((index % 6) * 24, 0, (index / 6) * 24);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 8.5);
        });
        context.waitTicks(3);
        server((level, player) -> {
            for (int dx = -9; dx <= 9; dx++) {
                for (int dz = -10; dz <= 9; dz++) {
                    level.setBlock(c.offset(dx, -1, dz), Blocks.STONE.defaultBlockState(), 3);
                    for (int dy = 0; dy <= 6; dy++) {
                        level.setBlock(c.offset(dx, dy, dz), Blocks.AIR.defaultBlockState(), 3);
                    }
                }
            }
            level.getEntitiesOfClass(Entity.class, new AABB(c).inflate(10.0), e -> !(e instanceof ServerPlayer))
                    .forEach(Entity::discard);
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().clearContent();
            player.setHealth(20.0f);
        });
        context.waitTicks(1);
        return c;
    }

    private static ChronoField recording(ServerLevel level, String id, BlockPos c) {
        ChronoField field = ChronoFieldManager.get(level)
                .createSphereField(id, Vec3.atCenterOf(c), 6.0, TimeMode.DILATION, 1.0, true);
        field.setExemptionMode(ExemptionMode.ALL_PLAYERS);
        return field;
    }

    private void rewind(String id, int ticks) {
        server((level, player) -> {
            ChronoField field = ChronoFieldManager.get(level).getField(id);
            field.startRewind(ticks, -1.0);
            ChronoFieldManager.get(level).markDirtyAndSync(field);
        });
        context.waitTicks(ticks + 10);
    }

    private void removeField(String id) {
        server((level, player) -> ChronoFieldManager.get(level).removeField(id));
    }

    private void standAt(Vec3 pos) {
        server((level, player) -> player.teleportTo(pos.x, pos.y, pos.z));
    }

    private static ItemEntity spawnItem(ServerLevel level, Vec3 pos, ItemStack stack) {
        ItemEntity item = new ItemEntity(level, pos.x, pos.y, pos.z, stack);
        item.setDeltaMovement(Vec3.ZERO);
        level.addFreshEntity(item);
        return item;
    }

    private static int onGround(ServerLevel level, BlockPos c, Item item) {
        return level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(10.0), e -> e.getItem().is(item))
                .stream().mapToInt(e -> e.getItem().getCount()).sum();
    }

    private static CompoundTag saved(ServerLevel level, Entity entity) {
        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
        entity.saveWithoutId(output);
        return output.buildResult();
    }

    private static void placeAgainst(ServerPlayer player, Item item, BlockPos support, Direction face) {
        ItemStack stack = new ItemStack(item);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        Vec3 point = Vec3.atCenterOf(support).add(Vec3.atLowerCornerOf(face.getUnitVec3i()).scale(0.5));
        stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, new BlockHitResult(point, face, support, false)));
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    // ---- Stasis edge ----

    private void fastArrowStopsAtEdge(BlockPos unused) {
        BlockPos c = arena();
        Vec3 center = Vec3.atCenterOf(c.above(3));
        double radius = 3.0;
        // Starts 1.5 blocks outside, so the unfixed arrow would jump well past the edge.
        Vec3 start = center.add(0.0, 0.0, -radius - 1.5);
        AtomicReference<Entity> arrow = new AtomicReference<>();
        server((level, player) -> {
            ChronoFieldManager.get(level).createSphereField("bt_edge", center, radius, TimeMode.STASIS, 0.0, true)
                    .setExemptionMode(ExemptionMode.ALL_PLAYERS);
            ChronoFieldManager.get(level).markDirtyAndSync(ChronoFieldManager.get(level).getField("bt_edge"));
        });
        context.waitTicks(3);
        server((level, player) -> {
            Arrow entity = EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND);
            entity.setPos(start.x, start.y, start.z);
            entity.setDeltaMovement(0.0, 0.0, 3.0);
            level.addFreshEntity(entity);
            arrow.set(entity);
        });
        context.waitTicks(10);
        try {
            double[] serverDepth = new double[1];
            int[] id = new int[1];
            server((level, player) -> {
                serverDepth[0] = radius - arrow.get().position().add(0.0, arrow.get().getBbHeight() * 0.5, 0.0).distanceTo(center);
                id[0] = arrow.get().getId();
            });
            double clientDepth = context.computeOnClient(client -> {
                Entity entity = client.level.getEntity(id[0]);
                return radius - entity.position().add(0.0, entity.getBbHeight() * 0.5, 0.0).distanceTo(center);
            });
            check(serverDepth[0] >= 0.0 && serverDepth[0] < 0.4, "server arrow is " + serverDepth[0] + " blocks inside");
            check(clientDepth >= 0.0 && clientDepth < 0.4, "client arrow is " + clientDepth + " blocks inside");
            server((level, player) -> ChronoFieldManager.get(level).removeField("bt_edge"));
            context.waitTicks(1);
            server((level, player) -> check(arrow.get().getDeltaMovement().z > 2.0,
                    "the arrow lost its speed: " + arrow.get().getDeltaMovement()));
        } finally {
            removeField("bt_edge");
            server((level, player) -> arrow.get().discard());
        }
    }

    // ---- Saving ----

    private void stasisSave(BlockPos unused) {
        BlockPos c = arena();
        AtomicReference<ItemEntity> item = new AtomicReference<>();
        server((level, player) -> {
            ItemEntity entity = spawnItem(level, Vec3.atCenterOf(c.above(3)), new ItemStack(Items.DIAMOND));
            entity.setDeltaMovement(0.2, 0.1, 0.0);
            item.set(entity);
            ChronoFieldManager.get(level).createSphereField("bt_stasis_save", Vec3.atCenterOf(c.above(3)), 4.0, TimeMode.STASIS, 0.0, true);
        });
        context.waitTicks(4);
        try {
            server((level, player) -> {
                check(item.get().isNoGravity(), "precondition: the item should be frozen");
                CompoundTag tag = saved(level, item.get());
                check(!tag.getBooleanOr("NoGravity", false), "a frozen item is saved as weightless and floats for ever after a reload");
                check(tag.getListOrEmpty("Motion").getDoubleOr(0, 0.0) > 0.01, "the momentum of a frozen item is lost on reload");
            });
        } finally {
            removeField("bt_stasis_save");
        }
    }

    private void rewindSave(BlockPos unused) {
        BlockPos c = arena();
        AtomicReference<Entity> cow = new AtomicReference<>();
        server((level, player) -> {
            var entity = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
            entity.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            level.addFreshEntity(entity);
            cow.set(entity);
            recording(level, "bt_rewind_save", c);
        });
        context.waitTicks(30);
        try {
            server((level, player) -> ChronoFieldManager.get(level).getField("bt_rewind_save").startRewind(25, -0.5));
            context.waitTicks(4);
            server((level, player) -> {
                check(cow.get().isNoGravity(), "precondition: the cow should be held by the rewind");
                check(!saved(level, cow.get()).getBooleanOr("NoGravity", false),
                        "quitting during a rewind leaves mobs weightless for ever");
            });
        } finally {
            removeField("bt_rewind_save");
        }
    }

    // ---- Rewind fields: items ----

    private void mergeDupe(BlockPos unused) {
        BlockPos c = arena();
        AtomicReference<ItemEntity> second = new AtomicReference<>();
        server((level, player) -> {
            spawnItem(level, Vec3.atBottomCenterOf(c).add(-2, 0, 0), new ItemStack(Items.COBBLESTONE));
            second.set(spawnItem(level, Vec3.atBottomCenterOf(c).add(2, 0, 0), new ItemStack(Items.COBBLESTONE)));
        });
        context.waitTicks(5);
        try {
            server((level, player) -> recording(level, "bt_merge", c));
            context.waitTicks(20);
            server((level, player) -> second.get().setPos(c.getX() + 0.5 - 2, c.getY(), c.getZ() + 0.5));
            context.waitTicks(45);
            server((level, player) -> {
                List<ItemEntity> items = level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(8.0));
                check(items.size() == 1, "precondition: the stacks should have merged, found " + items.size());
            });
            rewind("bt_merge", 55);
            server((level, player) -> check(onGround(level, c, Items.COBBLESTONE) == 2,
                    "expected 2 cobblestone after rewinding a merge, found " + onGround(level, c, Items.COBBLESTONE)));
        } finally {
            removeField("bt_merge");
        }
    }

    private void mineDupe(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> level.setBlock(c, Blocks.DIAMOND_BLOCK.defaultBlockState(), 3));
        context.waitTicks(3);
        try {
            server((level, player) -> recording(level, "bt_mine", c));
            context.waitTicks(10);
            server((level, player) -> {
                player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_PICKAXE));
                player.gameMode.destroyBlock(c);
            });
            context.waitTicks(20);
            standAt(Vec3.atBottomCenterOf(c));
            context.waitTicks(15);
            server((level, player) -> check(player.getInventory().countItem(Items.DIAMOND_BLOCK) == 1,
                    "precondition: the drop should have been collected"));
            standAt(Vec3.atBottomCenterOf(c).add(0, 0, -8));
            rewind("bt_mine", 60);
            server((level, player) -> {
                int held = player.getInventory().countItem(Items.DIAMOND_BLOCK) + onGround(level, c, Items.DIAMOND_BLOCK);
                int standing = level.getBlockState(c).is(Blocks.DIAMOND_BLOCK) ? 1 : 0;
                check(standing + held == 1, "one diamond block became " + standing + " placed + " + held + " items");
            });
        } finally {
            removeField("bt_mine");
        }
    }

    private void droppedItemsKept(BlockPos unused) {
        BlockPos c = arena();
        try {
            server((level, player) -> recording(level, "bt_dropped", c));
            context.waitTicks(10);
            standAt(Vec3.atBottomCenterOf(c));
            server((level, player) -> {
                player.setYRot(0.0f);
                player.drop(new ItemStack(Items.EMERALD, 7), false, net.minecraft.util.Prediction.SERVER_ONLY);
            });
            context.waitTicks(3);
            standAt(Vec3.atBottomCenterOf(c).add(0, 0, -8));
            context.waitTicks(20);
            rewind("bt_dropped", 45);
            server((level, player) -> {
                int left = onGround(level, c, Items.EMERALD) + player.getInventory().countItem(Items.EMERALD);
                check(left == 7, "items the player dropped were deleted by the rewind, " + left + " of 7 left");
            });
        } finally {
            removeField("bt_dropped");
        }
    }

    private void hopperDupe(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> level.setBlock(c, Blocks.HOPPER.defaultBlockState(), 3));
        context.waitTicks(3);
        try {
            server((level, player) -> {
                spawnItem(level, Vec3.atBottomCenterOf(c).add(0, 5, 0), new ItemStack(Items.DIAMOND));
                recording(level, "bt_hopper", c);
            });
            context.waitTicks(40);
            server((level, player) -> check(((Container) level.getBlockEntity(c)).getItem(0).is(Items.DIAMOND),
                    "precondition: the hopper should have taken the item"));
            rewind("bt_hopper", 60);
            server((level, player) -> {
                Container hopper = (Container) level.getBlockEntity(c);
                int total = onGround(level, c, Items.DIAMOND);
                for (int i = 0; i < hopper.getContainerSize(); i++) {
                    if (hopper.getItem(i).is(Items.DIAMOND)) total += hopper.getItem(i).getCount();
                }
                check(total == 1, "one diamond became " + total);
            });
        } finally {
            removeField("bt_hopper");
        }
    }

    private void arrowDupe(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> {
            Arrow arrow = EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND);
            arrow.setPos(c.getX() + 0.5, c.getY() + 1.0, c.getZ() + 0.5);
            arrow.setDeltaMovement(0.0, -1.0, 0.0);
            arrow.pickup = AbstractArrow.Pickup.ALLOWED;
            level.addFreshEntity(arrow);
        });
        context.waitTicks(20);
        try {
            server((level, player) -> recording(level, "bt_arrow", c));
            context.waitTicks(10);
            standAt(Vec3.atBottomCenterOf(c));
            context.waitTicks(10);
            server((level, player) -> check(player.getInventory().countItem(Items.ARROW) == 1,
                    "precondition: the arrow should have been collected"));
            standAt(Vec3.atBottomCenterOf(c).add(0, 0, -8));
            rewind("bt_arrow", 45);
            server((level, player) -> {
                int total = player.getInventory().countItem(Items.ARROW)
                        + level.getEntitiesOfClass(Arrow.class, new AABB(c).inflate(8.0)).size();
                check(total == 1, "one arrow became " + total);
            });
        } finally {
            removeField("bt_arrow");
        }
    }

    // ---- Loop mode ----

    private ChronoField startLoop(ServerLevel level, String id, BlockPos c) {
        ChronoField field = ChronoFieldManager.get(level)
                .createSphereField(id, Vec3.atCenterOf(c), 5.0, TimeMode.LOOP, 1.0, true);
        field.getLoopRecorder().startRecording(level, field, 40);
        return field;
    }

    private void loopPlacement(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, Blocks.STONE.defaultBlockState(), 3);
            startLoop(level, "bt_loop_place", c);
        });
        context.waitTicks(10);
        try {
            server((level, player) -> player.gameMode.destroyBlock(c));
            // Recording ends after 40 ticks; in the cycle the block disappears again around tick 10
            context.waitTicks(55);
            server((level, player) -> {
                player.getInventory().clearContent();
                check(level.getBlockState(c).isAir(), "precondition: the replay should have removed the block");
                placeAgainst(player, Items.COBBLESTONE, c.below(), Direction.UP);
                ChronoFieldManager.get(level).getField("bt_loop_place").getLoopRecorder().stop(level);
                int kept = player.getInventory().countItem(Items.COBBLESTONE)
                        + (level.getBlockState(c).is(Blocks.COBBLESTONE) ? 1 : 0);
                check(kept == 1, "a block placed during playback vanished when the loop stopped");
            });
        } finally {
            removeField("bt_loop_place");
        }
    }

    private void craftingInLoop(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> startLoop(level, "bt_loop_craft", c));
        context.waitTicks(50);
        try {
            standAt(Vec3.atBottomCenterOf(c));
            context.waitTicks(2);
            server((level, player) -> {
                player.inventoryMenu.setCarried(new ItemStack(Items.OAK_LOG));
                player.inventoryMenu.clicked(1, 0, ContainerInput.PICKUP, player);
                player.inventoryMenu.clicked(1, 0, ContainerInput.PICKUP, player);
                boolean gotBack = player.inventoryMenu.getCarried().is(Items.OAK_LOG);
                player.inventoryMenu.setCarried(ItemStack.EMPTY);
                player.inventoryMenu.getSlot(1).set(ItemStack.EMPTY);
                check(gotBack, "items put in the crafting grid cannot be taken out while standing in a loop");
            });
        } finally {
            removeField("bt_loop_craft");
        }
    }

    // ---- Items and blocks of the mod ----

    private void capacitorExperience(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            // What is left after spending every level at an enchanting table
            player.totalExperience = 500;
            player.experienceLevel = 0;
            player.experienceProgress = 0.0f;
            TemporalCapacitorBlockEntity capacitor = (TemporalCapacitorBlockEntity) level.getBlockEntity(c);
            double before = capacitor.getStoredFlux();
            level.getBlockState(c).useWithoutItem(level, player,
                    new BlockHitResult(Vec3.atCenterOf(c), Direction.UP, c, false));
            check(capacitor.getStoredFlux() == before,
                    "free flux: a player without experience added " + (capacitor.getStoredFlux() - before));
        });
    }

    private void killWhileProtected(BlockPos unused) {
        arena();
        context.waitTicks(40);
        server((level, player) -> {
            check(PocketWatchRewinder.start(player) == PocketWatchRewinder.Result.STARTED, "precondition: rewind must start");
            check(ServerLivingEntityEvents.ALLOW_DAMAGE.invoker()
                            .allowDamage(player, player.damageSources().genericKill(), Float.MAX_VALUE),
                    "/kill does nothing while the watch is rewinding");
        });
        context.waitTicks(60);
    }

    // ---- Pocket Watch ----

    private void watchMergedDrops(BlockPos unused) {
        BlockPos c = arena();
        BlockPos single = c.offset(-1, 0, 0);
        BlockPos twice = c.offset(1, 0, 0);
        server((level, player) -> {
            level.setBlock(single, Blocks.OAK_SLAB.defaultBlockState(), 3);
            level.setBlock(twice, Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE), 3);
        });
        context.waitTicks(40);
        server((level, player) -> {
            player.gameMode.destroyBlock(single);
            player.gameMode.destroyBlock(twice);
        });
        context.waitTicks(2);
        server((level, player) -> level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(8.0))
                .forEach(e -> {
                    e.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 2.5);
                    e.setDeltaMovement(Vec3.ZERO);
                }));
        context.waitTicks(50);
        server((level, player) -> {
            check(level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(8.0)).size() == 1,
                    "precondition: the drops should have merged");
            PocketWatchRewinder.start(player);
        });
        context.waitTicks(70);
        server((level, player) -> {
            check(level.getBlockState(single).is(Blocks.OAK_SLAB) && level.getBlockState(twice).is(Blocks.OAK_SLAB),
                    "blocks not restored: " + level.getBlockState(single) + ", " + level.getBlockState(twice));
            check(onGround(level, c, Items.OAK_SLAB) == 0, "drops left behind");
        });
    }

    private void watchBesideHopper(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> level.setBlock(c, Blocks.HOPPER.defaultBlockState(), 3));
        context.waitTicks(40);
        server((level, player) -> placeAgainst(player, Items.REDSTONE_BLOCK, c.east().below(), Direction.UP));
        context.waitTicks(5);
        server((level, player) -> {
            check(level.getBlockState(c.east()).is(Blocks.REDSTONE_BLOCK), "precondition: block placed");
            PocketWatchRewinder.start(player);
        });
        context.waitTicks(70);
        server((level, player) -> {
            check(level.getBlockState(c.east()).isAir(), "the placed block was not taken back");
            check(player.getInventory().countItem(Items.REDSTONE_BLOCK) == 1, "the placed block was not refunded");
        });
    }

    private void insuranceVoid(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(ModRegistry.DEATH_INSURANCE_ITEM)));
        context.waitTicks(40);
        standAt(Vec3.atBottomCenterOf(c).add(0, -200, 0));
        context.waitTicks(4);
        server((level, player) -> {
            player.hurtServer(level, player.damageSources().fellOutOfWorld(), 1000.0f);
            check(player.isAlive(), "the player died in the void with insurance in hand");
        });
        context.waitTicks(115);
        server((level, player) -> {
            check(player.isAlive() && player.getY() > c.getY() - 2, "not brought back out of the void, y=" + player.getY());
            player.getInventory().clearContent();
        });
    }

    // ---- Ghost Workers ----

    /** An anchor with a chest next to it, in worker mode. */
    private BlockPos workerArena() {
        BlockPos c = arena();
        BlockPos anchorPos = c.offset(0, 0, -3);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            level.setBlock(anchorPos.east(), Blocks.CHEST.defaultBlockState(), 3);
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            ChronoAnchorBlockEntity anchor = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
            anchor.initializeField(level, player);
            ChronoField field = anchor.getOrCreateField(level);
            field.setMode(TimeMode.LOOP);
            field.getLoopRecorder().setWorkerMode(true, level);
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 1.5);
            player.setGameMode(GameType.SURVIVAL);
        });
        context.waitTicks(5);
        server((level, player) -> check(((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos))
                .getOrCreateField(level).isOperational(), "precondition: the worker field must be running"));
        return anchorPos;
    }

    private void record(BlockPos anchorPos) {
        server((level, player) -> {
            ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
            field.getLoopRecorder().startRecording(level, field, 30);
        });
        context.waitTicks(3);
    }

    private void removeAnchor(BlockPos anchorPos) {
        server((level, player) -> level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3));
    }

    private static Container chest(ServerLevel level, BlockPos anchorPos) {
        return (Container) level.getBlockEntity(anchorPos.east());
    }

    private void workerWallTorch(BlockPos unused) {
        BlockPos anchorPos = workerArena();
        BlockPos wall = anchorPos.offset(0, 0, 4);
        BlockPos torch = wall.north();
        server((level, player) -> level.setBlock(wall, Blocks.STONE.defaultBlockState(), 3));
        record(anchorPos);
        try {
            server((level, player) -> placeAgainst(player, Items.TORCH, wall, Direction.NORTH));
            context.waitTicks(40);
            server((level, player) -> {
                level.setBlock(torch, Blocks.AIR.defaultBlockState(), 3);
                chest(level, anchorPos).setItem(0, new ItemStack(Items.TORCH, 5));
            });
            context.waitTicks(45);
            server((level, player) -> check(level.getBlockState(torch).is(Blocks.WALL_TORCH),
                    "the wall torch was not placed: " + level.getBlockState(torch)));
        } finally {
            removeAnchor(anchorPos);
        }
    }

    private void workerCocoa(BlockPos unused) {
        BlockPos anchorPos = workerArena();
        BlockPos log = anchorPos.offset(0, 0, 4);
        BlockPos pod = log.north();
        var ripe = Blocks.COCOA.defaultBlockState().setValue(CocoaBlock.FACING, Direction.SOUTH).setValue(CocoaBlock.AGE, 2);
        server((level, player) -> {
            level.setBlock(log, Blocks.JUNGLE_LOG.defaultBlockState(), 3);
            level.setBlock(pod, ripe, 3);
        });
        record(anchorPos);
        try {
            server((level, player) -> player.gameMode.destroyBlock(pod));
            context.waitTicks(40);
            server((level, player) -> level.setBlock(pod, ripe, 3));
            context.waitTicks(35);
            server((level, player) -> check(level.getBlockState(pod).isAir(), "precondition: ripe cocoa must be harvested"));
            server((level, player) -> level.setBlock(pod, ripe.setValue(CocoaBlock.AGE, 0), 3));
            context.waitTicks(70);
            server((level, player) -> check(level.getBlockState(pod).is(Blocks.COCOA), "unripe cocoa was harvested"));
        } finally {
            removeAnchor(anchorPos);
        }
    }

    private void echoThroughWall(BlockPos unused) {
        BlockPos anchorPos = workerArena();
        BlockPos mobPos = anchorPos.offset(0, 0, 4);
        AtomicReference<LivingEntity> husk = new AtomicReference<>();
        server((level, player) -> husk.set(spawnStill(level, mobPos)));
        context.waitTicks(3);
        record(anchorPos);
        try {
            server((level, player) -> husk.get().hurtServer(level, player.damageSources().playerAttack(player), 4.0f));
            context.waitTicks(40);
            server((level, player) -> husk.get().setHealth(husk.get().getMaxHealth()));
            context.waitTicks(40);
            server((level, player) -> check(husk.get().getHealth() < husk.get().getMaxHealth(),
                    "precondition: the echo must hit in the open"));
            server((level, player) -> {
                husk.get().discard();
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dy = 0; dy <= 3; dy++) {
                        level.setBlock(mobPos.offset(dx, dy, -1), Blocks.GLASS.defaultBlockState(), 3);
                    }
                }
                husk.set(spawnStill(level, mobPos));
            });
            context.waitTicks(70);
            server((level, player) -> {
                check(husk.get().getHealth() == husk.get().getMaxHealth(), "the echo hit through a wall");
                husk.get().discard();
            });
        } finally {
            removeAnchor(anchorPos);
        }
    }

    private static LivingEntity spawnStill(ServerLevel level, BlockPos pos) {
        var husk = EntityTypes.HUSK.create(level, EntitySpawnReason.COMMAND);
        husk.setPos(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        husk.setNoAi(true);
        level.addFreshEntity(husk);
        return husk;
    }

    private void echoTamedHorse(BlockPos unused) {
        BlockPos anchorPos = workerArena();
        BlockPos mobPos = anchorPos.offset(0, 0, 4);
        AtomicReference<Horse> horse = new AtomicReference<>();
        server((level, player) -> {
            Horse entity = EntityTypes.HORSE.create(level, EntitySpawnReason.COMMAND);
            entity.setPos(mobPos.getX() + 0.5, mobPos.getY(), mobPos.getZ() + 0.5);
            entity.setNoAi(true);
            level.addFreshEntity(entity);
            horse.set(entity);
        });
        context.waitTicks(3);
        record(anchorPos);
        try {
            server((level, player) -> horse.get().hurtServer(level, player.damageSources().playerAttack(player), 2.0f));
            context.waitTicks(40);
            server((level, player) -> horse.get().setHealth(horse.get().getMaxHealth()));
            context.waitTicks(40);
            server((level, player) -> {
                check(horse.get().getHealth() < horse.get().getMaxHealth(), "precondition: the echo must hit a wild horse");
                horse.get().setTamed(true);
                horse.get().setHealth(horse.get().getMaxHealth());
            });
            context.waitTicks(70);
            server((level, player) -> {
                check(horse.get().getHealth() == horse.get().getMaxHealth(), "the echo attacked a tamed horse");
                horse.get().discard();
            });
        } finally {
            removeAnchor(anchorPos);
        }
    }

    // ---- Second round ----

    private void chestContents(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, Blocks.CHEST.defaultBlockState(), 3);
            ((Container) level.getBlockEntity(c)).setItem(0, new ItemStack(Items.DIAMOND, 10));
        });
        context.waitTicks(3);
        try {
            server((level, player) -> recording(level, "bt_chest", c));
            context.waitTicks(10);
            server((level, player) -> player.gameMode.destroyBlock(c));
            context.waitTicks(20);
            server((level, player) -> level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(6.0))
                    .forEach(e -> {
                        e.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
                        e.setDeltaMovement(Vec3.ZERO);
                    }));
            standAt(Vec3.atBottomCenterOf(c));
            context.waitTicks(15);
            server((level, player) -> check(player.getInventory().countItem(Items.DIAMOND) == 10,
                    "precondition: the contents should have been collected, got " + player.getInventory().countItem(Items.DIAMOND)));
            standAt(Vec3.atBottomCenterOf(c).add(0, 0, -8));
            rewind("bt_chest", 70);
            server((level, player) -> {
                check(level.getBlockState(c).is(Blocks.CHEST), "the chest did not come back");
                Container chest = (Container) level.getBlockEntity(c);
                int inChest = 0;
                for (int i = 0; i < chest.getContainerSize(); i++) {
                    if (chest.getItem(i).is(Items.DIAMOND)) inChest += chest.getItem(i).getCount();
                }
                int held = player.getInventory().countItem(Items.DIAMOND);
                int ground = onGround(level, c, Items.DIAMOND);
                check(inChest + held + ground == 10, "10 diamonds became " + inChest + " chest + " + held + " held + " + ground + " ground");
                check(player.getInventory().countItem(Items.CHEST) + onGround(level, c, Items.CHEST) == 0, "the chest was duplicated");
            });
        } finally {
            removeField("bt_chest");
        }
    }

    private void mobLoot(BlockPos unused) {
        BlockPos c = arena();
        AtomicReference<LivingEntity> pig = new AtomicReference<>();
        server((level, player) -> {
            var entity = EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND);
            entity.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            entity.setNoAi(true);
            level.addFreshEntity(entity);
            pig.set(entity);
        });
        context.waitTicks(5);
        try {
            server((level, player) -> recording(level, "bt_pig", c));
            context.waitTicks(10);
            server((level, player) -> pig.get().hurtServer(level, player.damageSources().playerAttack(player), 100.0f));
            context.waitTicks(25);
            standAt(Vec3.atBottomCenterOf(c));
            context.waitTicks(15);
            server((level, player) -> check(player.getInventory().countItem(Items.PORKCHOP) > 0, "precondition: loot collected"));
            standAt(Vec3.atBottomCenterOf(c).add(0, 0, -8));
            rewind("bt_pig", 60);
            server((level, player) -> {
                Entity revived = level.getEntity(pig.get().getUUID());
                check(revived instanceof LivingEntity living && living.isAlive(), "the pig did not come back");
                int left = player.getInventory().countItem(Items.PORKCHOP) + onGround(level, c, Items.PORKCHOP);
                check(left == 0, "the pig is alive and " + left + " porkchops still exist");
                revived.discard();
            });
        } finally {
            removeField("bt_pig");
        }
    }

    private void fallenSand(BlockPos unused) {
        BlockPos c = arena();
        BlockPos support = c.above(3);
        server((level, player) -> {
            level.setBlock(support, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(support.above(), Blocks.SAND.defaultBlockState(), 3);
        });
        context.waitTicks(5);
        try {
            server((level, player) -> recording(level, "bt_sand", c.above(2)));
            context.waitTicks(10);
            server((level, player) -> level.setBlock(support, Blocks.AIR.defaultBlockState(), 3));
            context.waitTicks(30);
            server((level, player) -> check(level.getBlockState(c).is(Blocks.SAND), "precondition: sand landed"));
            rewind("bt_sand", 35);
            context.waitTicks(40);
            server((level, player) -> {
                int sand = 0;
                for (int dy = 0; dy <= 5; dy++) {
                    if (level.getBlockState(c.above(dy)).is(Blocks.SAND)) sand++;
                }
                sand += onGround(level, c, Items.SAND);
                check(sand == 1, "one sand block became " + sand);
            });
        } finally {
            removeField("bt_sand");
        }
    }

    private void overdubPlacement(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> {
            ChronoField field = ChronoFieldManager.get(level)
                    .createSphereField("bt_overdub", Vec3.atCenterOf(c), 5.0, TimeMode.LOOP, 1.0, true);
            field.getLoopRecorder().setMaxLayers(2);
            field.getLoopRecorder().startRecording(level, field, 40);
        });
        context.waitTicks(45);
        try {
            server((level, player) -> {
                ChronoField field = ChronoFieldManager.get(level).getField("bt_overdub");
                field.getLoopRecorder().startRecording(level, field, 40);
            });
            context.waitTicks(3);
            server((level, player) -> {
                ItemStack stack = new ItemStack(Items.COBBLESTONE, 4);
                player.setItemInHand(InteractionHand.MAIN_HAND, stack);
                stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                        new BlockHitResult(Vec3.atCenterOf(c.below()).add(0, 0.5, 0), Direction.UP, c.below(), false)));
                check(level.getBlockState(c).is(Blocks.COBBLESTONE), "the block must be placed");
                check(player.getMainHandItem().getCount() == 4, "a block that will not stay was consumed");
                ChronoFieldManager.get(level).getField("bt_overdub").getLoopRecorder().stop(level);
                check(level.getBlockState(c).isAir(), "the overdubbed block must not stay");
            });
        } finally {
            removeField("bt_overdub");
        }
    }

    private void watchMultiBlocks(BlockPos unused) {
        BlockPos c = arena();
        BlockPos door = c.offset(-2, 0, 0);
        BlockPos bed = c.offset(0, 0, 0);
        BlockPos base = c.offset(2, 0, 0);
        server((level, player) -> {
            player.setYRot(0.0f);
            placeAgainst(player, Items.OAK_DOOR, door.below(), Direction.UP);
            placeAgainst(player, Items.BED.red(), bed.below(), Direction.UP);
            level.setBlock(base, Blocks.DIRT.defaultBlockState(), 3);
            level.setBlock(base.above(), Blocks.TORCH.defaultBlockState(), 3);
            player.getInventory().clearContent();
        });
        context.waitTicks(130);
        AtomicReference<String> before = new AtomicReference<>();
        server((level, player) -> {
            before.set(describe(level, c));
            player.gameMode.destroyBlock(door);
            player.gameMode.destroyBlock(bed);
            player.gameMode.destroyBlock(base);
        });
        context.waitTicks(5);
        server((level, player) -> {
            check(!describe(level, c).equals(before.get()), "precondition: blocks broken");
            PocketWatchRewinder.start(player);
        });
        context.waitTicks(70);
        server((level, player) -> {
            check(describe(level, c).equals(before.get()), "not restored:\n was " + before.get() + "\n now " + describe(level, c));
            for (Item item : List.of(Items.OAK_DOOR, Items.BED.red(), Items.DIRT, Items.TORCH)) {
                int left = player.getInventory().countItem(item) + onGround(level, c, item);
                check(left == 0, "drop left behind: " + left + " of " + item);
            }
        });
    }

    private static String describe(ServerLevel level, BlockPos c) {
        StringBuilder out = new StringBuilder();
        for (BlockPos pos : BlockPos.betweenClosed(c.offset(-3, 0, -2), c.offset(3, 2, 2))) {
            if (!level.getBlockState(pos).isAir()) {
                out.append(pos.subtract(c).toShortString()).append('=').append(level.getBlockState(pos).getBlock().getDescriptionId()).append(' ');
            }
        }
        return out.toString();
    }

    private void watchRetractsWork(BlockPos unused) {
        BlockPos anchorPos = workerArena();
        BlockPos spot = anchorPos.offset(0, 0, 3);
        context.waitTicks(30);
        record(anchorPos);
        try {
            server((level, player) -> placeAgainst(player, Items.OAK_PLANKS, spot.below(), Direction.UP));
            context.waitTicks(3);
            server((level, player) -> PocketWatchRewinder.start(player));
            context.waitTicks(40);
            server((level, player) -> {
                check(level.getBlockState(spot).isAir(), "precondition: the watch undid the placement");
                chest(level, anchorPos).setItem(0, new ItemStack(Items.OAK_PLANKS, 5));
            });
            context.waitTicks(60);
            server((level, player) -> check(level.getBlockState(spot).isAir(), "workers placed a block the watch had undone"));
        } finally {
            removeAnchor(anchorPos);
        }
    }

    private void insuranceFall(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> {
            ItemStack insurance = new ItemStack(ModRegistry.DEATH_INSURANCE_ITEM);
            player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(insurance));
            player.setItemInHand(InteractionHand.MAIN_HAND, insurance);
        });
        context.waitTicks(40);
        standAt(Vec3.atBottomCenterOf(c).add(0, 60, 0));
        AtomicReference<Boolean> saved = new AtomicReference<>(false);
        for (int i = 0; i < 30 && !saved.get(); i++) {
            context.waitTicks(5);
            server((level, player) -> saved.set(PocketWatchRewinder.isRewinding(player.getUUID())));
        }
        check(saved.get(), "the fall should have triggered the insurance");
        context.waitTicks(115);
        server((level, player) -> {
            check(player.isAlive(), "died after all");
            check(player.getY() < c.getY() + 2 && player.getHealth() > 15.0f,
                    "not back on the ground: y=" + (player.getY() - c.getY()) + " health=" + player.getHealth());
            player.getInventory().clearContent();
        });
    }

    // ---- Real input ----

    private void look(float yRot, float xRot) {
        context.runOnClient(client -> {
            client.player.setYRot(yRot);
            client.player.setXRot(xRot);
        });
        context.waitTicks(3);
    }

    private void realClickWatch(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModRegistry.POCKET_WATCH_ITEM)));
        context.waitTicks(40);
        standAt(Vec3.atBottomCenterOf(c));
        look(0.0f, -40.0f);
        context.waitTicks(15);
        context.getInput().holdKeyFor(options -> options.keyUse, 2);
        context.waitTicks(8);
        context.takeScreenshot("bug_watch_rewinding");
        context.waitTicks(60);
        server((level, player) -> {
            check(player.getZ() < c.getZ() - 6, "the click did not rewind, z=" + (player.getZ() - c.getZ()));
            check(player.getCooldowns().isOnCooldown(player.getMainHandItem()), "no cooldown");
        });
        context.runOnClient(client -> {
            check(client.player.getZ() < c.getZ() - 6, "the client was left behind, z=" + (client.player.getZ() - c.getZ()));
            check(client.player.getCooldowns().isOnCooldown(client.player.getMainHandItem()), "client shows no cooldown");
        });
    }

    private void realClickRefusedPlacement(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, Blocks.STONE.defaultBlockState(), 3);
            startLoop(level, "bt_loop_click", c);
        });
        context.waitTicks(5);
        try {
            server((level, player) -> player.gameMode.destroyBlock(c));
            context.waitTicks(52);
            server((level, player) -> {
                check(level.getBlockState(c).isAir(), "precondition: replay removed the block");
                player.getInventory().clearContent();
                player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.COBBLESTONE, 3));
                player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 1.8);
            });
            context.waitTicks(4);
            // Eye 1.62 above the floor, aiming at the middle of the floor block under c
            look(0.0f, (float) Math.toDegrees(Math.atan2(1.62, 2.3)));
            context.getInput().holdKeyFor(options -> options.keyUse, 2);
            context.waitTicks(6);
            server((level, player) -> check(player.getMainHandItem().getCount() == 3,
                    "server consumed the block: " + player.getMainHandItem()));
            context.runOnClient(client -> {
                check(client.player.getMainHandItem().getCount() == 3, "client shows " + client.player.getMainHandItem().getCount() + " blocks");
                check(client.level.getBlockState(c).isAir(), "client shows a ghost block");
            });
        } finally {
            removeField("bt_loop_click");
        }
    }

    private void realScreen(BlockPos unused) {
        BlockPos c = arena();
        BlockPos anchorPos = c.offset(0, 1, 0);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            level.setBlock(anchorPos.below(), Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).initializeField(level, player);
            level.setBlock(anchorPos.east(), Blocks.CHEST.defaultBlockState(), 3);
            player.getInventory().clearContent();
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 2.5);
        });
        context.waitTicks(10);
        try {
            look(0.0f, 8.0f);
            context.getInput().holdKeyFor(options -> options.keyUse, 2);
            context.waitForScreen(com.chronofield.client.screen.ChronoAnchorScreen.class);
            context.clickScreenButton("Loop");
            context.waitTicks(1);
            context.clickScreenButton("Workers: OFF");
            context.waitTicks(2);
            context.takeScreenshot("bug_anchor_screen_workers");
            context.clickScreenButton("Done");
            context.waitTicks(10);
            server((level, player) -> {
                ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
                check(field.getLoopRecorder().isWorkerMode(), "the button did not switch workers on");
                field.setMode(TimeMode.LOOP);
                field.getLoopRecorder().startRecording(level, field, 40);
            });
            context.waitTicks(5);
            server((level, player) -> placeAgainst(player, Items.OAK_PLANKS, c.offset(-2, -1, 0), Direction.UP));
            context.waitTicks(40);
            // The chest is empty: the echo has to say so
            server((level, player) -> {
                level.setBlock(c.offset(-2, 0, 0), Blocks.AIR.defaultBlockState(), 3);
                player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 6.5);
            });
            look(0.0f, 5.0f);
            context.waitTicks(60);
            context.takeScreenshot("bug_worker_status");
        } finally {
            removeAnchor(anchorPos);
        }
    }

    // ---- Security ----

    private void farBounds(BlockPos unused) {
        BlockPos anchorPos = workerArena();
        try {
            server((level, player) -> {
                ChronoAnchorBlockEntity anchor = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
                ChronoField field = anchor.getOrCreateField(level);
                field.setCreativeMode(false);
                Vec3 center = field.getBoundingBox().getCenter();
                anchor.applyCustomBoxBounds(level, anchorPos.offset(500, 0, 0), anchorPos.offset(510, 4, 10), player);
                check(field.getBoundingBox().getCenter().equals(center), "the field was moved 500 blocks away");
                anchor.applyCustomBoxBounds(level, anchorPos.offset(-3, 0, -3), anchorPos.offset(3, 3, 3), player);
                check(field.getShape() == com.chronofield.core.FieldShape.BOX, "a box around the anchor must still work");
            });
        } finally {
            removeAnchor(anchorPos);
        }
    }

    private void forgedRecording(BlockPos unused) {
        BlockPos anchorPos = workerArena();
        BlockPos spot = anchorPos.offset(0, 0, 3);
        try {
            server((level, player) -> {
                ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
                chest(level, anchorPos).setItem(0, new ItemStack(Items.DIRT, 1));
                WorkerExecutor.perform(level, field, WorkerAction.placing(
                        spot, Blocks.AIR.defaultBlockState(), Blocks.DIAMOND_BLOCK.defaultBlockState(), Items.DIRT));
                check(level.getBlockState(spot).isAir(), "dirt became " + level.getBlockState(spot));
                WorkerExecutor.perform(level, field, WorkerAction.placing(
                        spot, Blocks.AIR.defaultBlockState(), Blocks.DIRT.defaultBlockState(), Items.DIRT));
                check(level.getBlockState(spot).is(Blocks.DIRT), "an honest recording must still work");
            });
        } finally {
            removeAnchor(anchorPos);
        }
    }

    // ---- Audit regression scenarios ----

    private void chestBreakStashDupe(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, Blocks.CHEST.defaultBlockState(), 3);
            ((Container) level.getBlockEntity(c)).setItem(0, new ItemStack(Items.DIAMOND, 10));
        });
        context.waitTicks(3);
        try {
            server((level, player) -> recording(level, "bt_chest_stash", c));
            context.waitTicks(10);
            server((level, player) -> player.gameMode.destroyBlock(c));
            context.waitTicks(20);
            server((level, player) -> level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(6.0))
                    .forEach(e -> {
                        e.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
                        e.setDeltaMovement(Vec3.ZERO);
                    }));
            standAt(Vec3.atBottomCenterOf(c));
            context.waitTicks(15);
            server((level, player) -> {
                check(player.getInventory().countItem(Items.DIAMOND) == 10, "precondition: diamonds collected");
                // Player stashes/spends the diamonds elsewhere before rewinding
                player.getInventory().clearContent();
            });
            standAt(Vec3.atBottomCenterOf(c).add(0, 0, -8));
            rewind("bt_chest_stash", 70);
            server((level, player) -> {
                check(level.getBlockState(c).is(Blocks.CHEST), "the chest should be restored");
                Container chest = (Container) level.getBlockEntity(c);
                int inChest = 0;
                for (int i = 0; i < chest.getContainerSize(); i++) {
                    if (chest.getItem(i).is(Items.DIAMOND)) inChest += chest.getItem(i).getCount();
                }
                check(inChest == 0, "stashed diamonds were duplicated back into the chest: " + inChest);
            });
        } finally {
            removeField("bt_chest_stash");
        }
    }

    private void doubleChestLoopAntiDupe(BlockPos unused) {
        BlockPos c = arena();
        BlockPos leftPos = c;
        BlockPos rightPos = c.east();
        server((level, player) -> {
            level.setBlock(leftPos, Blocks.CHEST.defaultBlockState()
                    .setValue(ChestBlock.FACING, Direction.NORTH).setValue(ChestBlock.TYPE, ChestType.RIGHT), 3);
            level.setBlock(rightPos, Blocks.CHEST.defaultBlockState()
                    .setValue(ChestBlock.FACING, Direction.NORTH).setValue(ChestBlock.TYPE, ChestType.LEFT), 3);
            ((Container) level.getBlockEntity(leftPos)).setItem(0, new ItemStack(Items.DIAMOND, 10));
            startLoop(level, "bt_dchest_loop", c);
        });
        context.waitTicks(45);
        try {
            // Stand outside the 5-block sphere while opening the double chest inside it
            standAt(Vec3.atBottomCenterOf(c).add(0, 0, -6.5));
            context.waitTicks(3);
            server((level, player) -> {
                MenuProvider provider = level.getBlockState(leftPos).getMenuProvider(level, leftPos);
                check(provider != null, "precondition: double chest menu provider");
                player.openMenu(provider);
                player.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, player);
                player.closeContainer();
                check(player.getInventory().countItem(Items.DIAMOND) == 0,
                        "extracted diamonds from a double chest inside an ephemeral loop while standing outside");
            });
        } finally {
            removeField("bt_dchest_loop");
        }
    }

    private void hopperVirtualChestLoopDupe(BlockPos unused) {
        BlockPos c = arena();
        BlockPos chestPos = c.above();
        BlockPos hopperPos = c;
        server((level, player) -> {
            level.setBlock(hopperPos, Blocks.HOPPER.defaultBlockState(), 3);
            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            ((Container) level.getBlockEntity(chestPos)).setItem(0, new ItemStack(Items.DIAMOND, 10));
            // Sphere covers the chest (dist 3.0) while leaving the hopper outside (dist 4.0)
            ChronoField field = ChronoFieldManager.get(level)
                    .createSphereField("bt_hopper_loop", Vec3.atCenterOf(chestPos.above(3)), 3.5, TimeMode.LOOP, 1.0, true);
            field.getLoopRecorder().startRecording(level, field, 30);
        });
        context.waitTicks(24);
        try {
            server((level, player) -> {
                player.gameMode.destroyBlock(chestPos);
                // Remove the real drops from breaking during recording so only playback pulls are measured
                level.getEntitiesOfClass(ItemEntity.class, new AABB(chestPos).inflate(4.0)).forEach(Entity::discard);
                ((Container) level.getBlockEntity(hopperPos)).clearContent();
            });
            // Wait until playback starts (tick 30): virtual chest now sits above the hopper for 24 ticks per cycle
            context.waitTicks(10);
            server((level, player) -> {
                check(level.getBlockState(chestPos).is(Blocks.CHEST), "precondition: virtual chest restored in playback");
                ((Container) level.getBlockEntity(hopperPos)).clearContent();
            });
            // Give the outside hopper plenty of ticks to try pulling from the virtual chest
            context.waitTicks(45);
            server((level, player) -> {
                Container hopper = (Container) level.getBlockEntity(hopperPos);
                int pulled = 0;
                for (int i = 0; i < hopper.getContainerSize(); i++) {
                    if (hopper.getItem(i).is(Items.DIAMOND)) pulled += hopper.getItem(i).getCount();
                }
                check(pulled == 0, "hopper looted " + pulled + " diamonds from a virtual loop chest");
            });
        } finally {
            removeField("bt_hopper_loop");
        }
    }

    private void boundaryMergeDupe(BlockPos unused) {
        BlockPos c = arena();
        AtomicReference<ItemEntity> inside = new AtomicReference<>();
        server((level, player) -> {
            // Sphere radius 6.0 centered at c; outside item sits at x + 6.3, inside item at x + 3.0
            spawnItem(level, Vec3.atBottomCenterOf(c).add(6.3, 0, 0), new ItemStack(Items.COBBLESTONE, 1));
            inside.set(spawnItem(level, Vec3.atBottomCenterOf(c).add(3.0, 0, 0), new ItemStack(Items.COBBLESTONE, 1)));
        });
        context.waitTicks(5);
        try {
            server((level, player) -> recording(level, "bt_bmerge", c));
            context.waitTicks(15);
            // Move inside item to boundary so it merges into the outside stack
            server((level, player) -> inside.get().setPos(c.getX() + 0.5 + 6.2, c.getY(), c.getZ() + 0.5));
            context.waitTicks(45);
            server((level, player) -> {
                List<ItemEntity> items = level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(10.0),
                        e -> e.getItem().is(Items.COBBLESTONE));
                check(items.size() == 1 && items.getFirst().getItem().getCount() == 2,
                        "precondition: stacks should have merged across boundary");
            });
            rewind("bt_bmerge", 55);
            server((level, player) -> {
                int total = onGround(level, c, Items.COBBLESTONE);
                check(total == 2, "boundary merge rewind duplicated cobblestone: total=" + total);
            });
        } finally {
            removeField("bt_bmerge");
        }
    }

    private void watchRedstoneTntExploit(BlockPos unused) {
        BlockPos c = arena();
        BlockPos tntPos = c;
        BlockPos redstonePos = c.east();
        server((level, player) -> level.setBlock(tntPos, Blocks.TNT.defaultBlockState(), 3));
        context.waitTicks(40);
        server((level, player) -> {
            placeAgainst(player, Items.REDSTONE_BLOCK, redstonePos.below(), Direction.UP);
            check(level.getBlockState(tntPos).isAir(), "precondition: TNT ignited synchronously");
        });
        context.waitTicks(3);
        server((level, player) -> PocketWatchRewinder.start(player));
        context.waitTicks(70);
        server((level, player) -> check(!level.getBlockState(tntPos).is(Blocks.TNT),
                "Pocket Watch restored TNT after PrimedTnt was already spawned"));
    }

    private void watchStackedSlabDupe(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> level.setBlock(c, Blocks.OAK_SLAB.defaultBlockState(), 3));
        context.waitTicks(125);
        server((level, player) -> {
            placeAgainst(player, Items.OAK_SLAB, c, Direction.UP);
            check(level.getBlockState(c).getValue(SlabBlock.TYPE) == SlabType.DOUBLE,
                    "precondition: double slab created");
            // External change reverts double slab back to bottom slab
            level.setBlock(c, Blocks.OAK_SLAB.defaultBlockState(), 3);
            player.getInventory().clearContent();
        });
        context.waitTicks(3);
        server((level, player) -> PocketWatchRewinder.start(player));
        context.waitTicks(70);
        server((level, player) -> check(player.getInventory().countItem(Items.OAK_SLAB) == 0,
                "Pocket Watch refunded a free oak slab for an already-changed double slab"));
    }

    private void workerForgedAirPlacement(BlockPos unused) {
        BlockPos anchorPos = workerArena();
        BlockPos spot = anchorPos.offset(0, 0, 3);
        try {
            server((level, player) -> {
                ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
                chest(level, anchorPos).clearContent();
                WorkerExecutor.perform(level, field, WorkerAction.placing(
                        spot, Blocks.AIR.defaultBlockState(), Blocks.FIRE.defaultBlockState(), Items.AIR));
                check(level.getBlockState(spot).isAir(), "forged AIR item placed " + level.getBlockState(spot));
            });
        } finally {
            removeAnchor(anchorPos);
        }
    }

    private void capacitorDoesNotWasteXp(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
            TemporalCapacitorBlockEntity cap = (TemporalCapacitorBlockEntity) level.getBlockEntity(c);
            cap.addFlux(cap.getMaxFlux() - cap.getStoredFlux() - 10.0);
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            player.experienceLevel = 0;
            player.experienceProgress = 0.0f;
            player.totalExperience = 0;
            player.giveExperiencePoints(100);
            player.setShiftKeyDown(true);
            level.getBlockState(c).useWithoutItem(level, player,
                    new BlockHitResult(Vec3.atCenterOf(c), Direction.UP, c, false));
            player.setShiftKeyDown(false);
            // Needed at most 1 XP (25 flux/XP for 10 room), so player must still have >= 95 XP (not 50 XP)
            int remainingXp = (int) (player.experienceLevel * player.experienceLevel + 6.0 * player.experienceLevel)
                    + Math.round(player.experienceProgress * player.getXpNeededForNextLevel());
            check(remainingXp >= 95, "capacitor wasted XP when nearly full; remaining XP=" + remainingXp);
        });
    }

    private void survivalFluxStarvationStaysStarved(BlockPos unused) {
        BlockPos c = arena();
        BlockPos anchorPos = c;
        server((level, player) -> {
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            ChronoAnchorBlockEntity anchor = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
            anchor.initializeField(level, player);
            ChronoField field = anchor.getOrCreateField(level);
            field.setCreativeMode(false);
            field.setMode(TimeMode.DILATION);
            field.setConfiguredTimeScale(4.0);
        });
        context.waitTicks(4);
        try {
            // Check across 6 consecutive ticks that it never oscillates back to operational without flux
            for (int t = 0; t < 6; t++) {
                context.waitTicks(1);
                int tickNum = t;
                server((level, player) -> {
                    ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
                    check(field.isStarvedOfFlux(), "anchor flickered off flux starvation on tick " + tickNum);
                    check(!field.isOperational(), "starved anchor must not be operational on tick " + tickNum);
                });
            }
        } finally {
            removeAnchor(anchorPos);
        }
    }

    private void overlapRulesResolveCorrectly(BlockPos unused) {
        BlockPos c = arena();
        OverlapRule originalRule = ChronoFieldConfig.get().getOverlapRule();
        server((level, player) -> {
            ChronoFieldManager mgr = ChronoFieldManager.get(level);
            ChronoField fast = mgr.createSphereField("bt_ov_fast", Vec3.atCenterOf(c), 5.0, TimeMode.DILATION, 2.0, true);
            fast.setPriority(5);
            ChronoField slow = mgr.createSphereField("bt_ov_slow", Vec3.atCenterOf(c), 5.0, TimeMode.DILATION, 0.5, true);
            slow.setPriority(1);
        });
        context.waitTicks(2);
        try {
            server((level, player) -> {
                ChronoFieldManager mgr = ChronoFieldManager.get(level);
                ChronoFieldConfig.get().setOverlapRule(OverlapRule.MIN_SPEED);
                var minRes = mgr.resolveAtBlock(c);
                check(Math.abs(minRes.effectiveScale() - 0.5) < 1e-6, "MIN_SPEED scale expected 0.5, got " + minRes.effectiveScale());
                check("bt_ov_slow".equals(minRes.primaryField().getId()), "MIN_SPEED must choose slow field");
                check(minRes.ticksToRun() <= 1, "MIN_SPEED must not run 2 ticks from fast field: " + minRes.ticksToRun());

                ChronoFieldConfig.get().setOverlapRule(OverlapRule.MAX_SPEED);
                var maxRes = mgr.resolveAtBlock(c);
                check(Math.abs(maxRes.effectiveScale() - 2.0) < 1e-6, "MAX_SPEED scale expected 2.0, got " + maxRes.effectiveScale());
                check("bt_ov_fast".equals(maxRes.primaryField().getId()), "MAX_SPEED must choose fast field");
                check(maxRes.ticksToRun() == 2, "MAX_SPEED must run 2 ticks: " + maxRes.ticksToRun());

                ChronoFieldConfig.get().setOverlapRule(OverlapRule.PRIORITY_MULTIPLICATIVE);
                var mulRes = mgr.resolveAtBlock(c);
                check(Math.abs(mulRes.effectiveScale() - 1.0) < 1e-6, "2.0 * 0.5 expected 1.0, got " + mulRes.effectiveScale());
                check(mulRes.ticksToRun() == 1, "Combined 1.0x must run 1 tick, got " + mulRes.ticksToRun());
            });
        } finally {
            ChronoFieldConfig.get().setOverlapRule(originalRule);
            removeField("bt_ov_fast");
            removeField("bt_ov_slow");
        }
    }

    // ---- New features: Bookmark, Worker Bow/Interactions/HeldItem, Orb Accelerate, Capacitor Fuel ----

    private void temporalBookmarkAndConfigCooldown(BlockPos unused) {
        BlockPos c = arena();
        int origWatchCd = ChronoFieldConfig.get().pocketWatchCooldownTicks;
        int origBookmarkTicks = ChronoFieldConfig.get().temporalBookmarkTicks;
        ChronoFieldConfig.get().pocketWatchCooldownTicks = 40;
        ChronoFieldConfig.get().temporalBookmarkTicks = 60;
        try {
            server((level, player) -> {
                player.setGameMode(GameType.SURVIVAL);
                player.getInventory().clearContent();
                player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModRegistry.POCKET_WATCH_ITEM));
                player.setHealth(20.0f);
                player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
                player.setShiftKeyDown(true);
                player.getItemInHand(InteractionHand.MAIN_HAND).use(level, player, InteractionHand.MAIN_HAND);
                player.setShiftKeyDown(false);
                check(PocketWatchRewinder.hasActiveBookmark(player.getUUID(), level.getGameTime()),
                        "Sneak+Use must set Temporal Bookmark");
                check(!player.getCooldowns().isOnCooldown(player.getMainHandItem()),
                        "Setting bookmark must not trigger cooldown yet");
            });
            context.waitTicks(10);
            server((level, player) -> {
                player.teleportTo(c.getX() + 8.5, c.getY(), c.getZ() + 8.5);
                player.setHealth(8.0f);
                player.setShiftKeyDown(true);
                player.getItemInHand(InteractionHand.MAIN_HAND).use(level, player, InteractionHand.MAIN_HAND);
                player.setShiftKeyDown(false);
                check(Math.hypot(player.getX() - (c.getX() + 0.5), player.getZ() - (c.getZ() + 0.5)) < 1.0,
                        "Returning to Temporal Bookmark must restore position");
                check(player.getHealth() >= 19.5f, "Returning to Temporal Bookmark must restore health: " + player.getHealth());
                check(player.getCooldowns().isOnCooldown(player.getMainHandItem()),
                        "Returning to Temporal Bookmark must apply configured cooldown");
                check(!PocketWatchRewinder.hasActiveBookmark(player.getUUID(), level.getGameTime()),
                        "Bookmark must clear after returning");
            });
            // Verify expiry
            server((level, player) -> {
                player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(player.getMainHandItem()));
                player.setShiftKeyDown(true);
                player.getItemInHand(InteractionHand.MAIN_HAND).use(level, player, InteractionHand.MAIN_HAND);
                player.setShiftKeyDown(false);
                check(PocketWatchRewinder.hasActiveBookmark(player.getUUID(), level.getGameTime()),
                        "Second bookmark must be set");
            });
            context.waitTicks(65);
            server((level, player) -> check(!PocketWatchRewinder.hasActiveBookmark(player.getUUID(), level.getGameTime()),
                    "Temporal Bookmark must expire cleanly after configured duration"));
        } finally {
            ChronoFieldConfig.get().pocketWatchCooldownTicks = origWatchCd;
            ChronoFieldConfig.get().temporalBookmarkTicks = origBookmarkTicks;
        }
    }

    private void workerBowAndHeldItem(BlockPos unused) {
        BlockPos c = arena();
        BlockPos anchorPos = c.offset(-4, 0, -4);
        BlockPos chestPos = anchorPos.east();
        server((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().clearContent();
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            ChronoAnchorBlockEntity be = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
            be.initializeField(level, player);
            ChronoField field = be.getOrCreateField(level);
            field.setCreativeMode(true);
            field.setMode(TimeMode.LOOP);
            field.getLoopRecorder().setWorkerMode(true, level);
            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            Container chest = (Container) level.getBlockEntity(chestPos);
            chest.setItem(0, new ItemStack(Items.BOW));
            chest.setItem(1, new ItemStack(Items.ARROW, 5));

            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.BOW));
            field.getLoopRecorder().startRecording(level, field, 30);
        });
        context.waitTicks(4);
        server((level, player) -> {
            // Simulate player releasing a bow inside the recording worker loop
            Arrow shot = new Arrow(level, player, new ItemStack(Items.ARROW), new ItemStack(Items.BOW));
            shot.shootFromRotation(player, 0.0f, 0.0f, 0.0f, 2.2f, 0.0f);
            level.addFreshEntity(shot);
        });
        context.waitTicks(35);
        try {
            server((level, player) -> {
                for (AbstractArrow a : level.getEntitiesOfClass(AbstractArrow.class, new AABB(c).inflate(20.0))) {
                    a.discard();
                }
            });
            context.waitTicks(35);
            server((level, player) -> {
                Container chest = (Container) level.getBlockEntity(chestPos);
                int arrowsLeft = chest.getItem(1).getCount();
                int bowDamage = chest.getItem(0).getDamageValue();
                check(arrowsLeft < 5, "Worker bow replay must consume real arrows from chest, left=" + arrowsLeft);
                check(bowDamage > 0, "Worker bow replay must damage bow in chest, dmg=" + bowDamage);

                List<EchoPhantomEntity> echoes = level.getEntitiesOfClass(EchoPhantomEntity.class, new AABB(c).inflate(12.0));
                check(!echoes.isEmpty(), "EchoPhantomEntity must be spawned during playback");
                check(echoes.getFirst().getHeldItem().is(Items.BOW),
                        "EchoPhantomEntity must sync recorded held item (BOW), got=" + echoes.getFirst().getHeldItem());
            });
        } finally {
            removeAnchor(anchorPos);
        }
    }

    private void workerInteractions(BlockPos unused) {
        BlockPos c = arena();
        BlockPos anchorPos = c.offset(-4, 0, -4);
        BlockPos chestPos = anchorPos.east();
        BlockPos dirtPos = c.offset(-2, -1, -2);
        BlockPos berryPos = c.offset(-1, 0, -2);
        server((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            ChronoAnchorBlockEntity be = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
            be.initializeField(level, player);
            ChronoField field = be.getOrCreateField(level);
            field.setCreativeMode(true);
            field.setMode(TimeMode.LOOP);
            field.getLoopRecorder().setWorkerMode(true, level);

            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            Container chest = (Container) level.getBlockEntity(chestPos);
            chest.setItem(0, new ItemStack(Items.IRON_HOE));

            level.setBlock(dirtPos, Blocks.DIRT.defaultBlockState(), 3);
            level.setBlock(dirtPos.above(), Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(berryPos.below(), Blocks.DIRT.defaultBlockState(), 3);
            level.setBlock(berryPos, Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE, 3), 3);

            WorkerExecutor.perform(level, field, WorkerAction.interacting(
                    dirtPos, Blocks.DIRT.defaultBlockState(), Blocks.FARMLAND.defaultBlockState(), Items.IRON_HOE));
            WorkerExecutor.perform(level, field, WorkerAction.interacting(
                    berryPos, Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE, 3),
                    Blocks.SWEET_BERRY_BUSH.defaultBlockState().setValue(SweetBerryBushBlock.AGE, 1), Items.AIR));

            check(level.getBlockState(dirtPos).is(Blocks.FARMLAND), "Worker must till dirt into farmland");
            check(chest.getItem(0).getDamageValue() == 1, "Worker hoe tilling must damage hoe by 1");
            check(level.getBlockState(berryPos).getValue(SweetBerryBushBlock.AGE) == 1, "Worker must harvest sweet berry bush to age 1");
            int berries = 0;
            for (int i = 0; i < chest.getContainerSize(); i++) {
                if (chest.getItem(i).is(Items.SWEET_BERRIES)) berries += chest.getItem(i).getCount();
            }
            check(berries >= 2, "Worker must deposit harvested sweet berries in chest, got=" + berries);
        });
        removeAnchor(anchorPos);
    }

    private void chronoOrbAccelerateMode(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> {
            ItemStack orbStack = new ItemStack(ModRegistry.CHRONO_ORB_ITEM);
            check(ChronoOrbItem.getOrbMode(orbStack) == ChronoOrbItem.OrbMode.STASIS, "Default orb mode is STASIS");
            player.setItemInHand(InteractionHand.MAIN_HAND, orbStack);
            player.setShiftKeyDown(true);
            orbStack.use(level, player, InteractionHand.MAIN_HAND);
            check(ChronoOrbItem.getOrbMode(orbStack) == ChronoOrbItem.OrbMode.SLOW, "First sneak-use switches to SLOW");
            orbStack.use(level, player, InteractionHand.MAIN_HAND);
            check(ChronoOrbItem.getOrbMode(orbStack) == ChronoOrbItem.OrbMode.ACCELERATE, "Second sneak-use switches to ACCELERATE");
            player.setShiftKeyDown(false);

            ChronoOrbEntity orb = new ChronoOrbEntity(
                    level, c.getX() + 0.5, c.getY() + 1.5, c.getZ() + 0.5,
                    orbStack.copyWithCount(1), ChronoOrbItem.OrbMode.ACCELERATE);
            orb.setOwner(player);
            orb.setDeltaMovement(0.0, -0.8, 0.0);
            level.addFreshEntity(orb);
        });
        context.waitTicks(8);
        server((level, player) -> {
            ChronoField found = null;
            for (ChronoField f : ChronoFieldManager.get(level).getAllFields()) {
                if (f.isTemporary() && f.getMode() == TimeMode.DILATION && f.getEffectiveTimeScale() > 2.0) {
                    found = f;
                    break;
                }
            }
            check(found != null, "Accelerate Chrono Orb must spawn temporary >2x DILATION field");
            if (found != null) {
                check(Math.abs(found.getEffectiveTimeScale() - ChronoOrbItem.ACCELERATE_SCALE) < 0.01,
                        "Accelerate Chrono Orb scale mismatch: " + found.getEffectiveTimeScale());
                ChronoFieldManager.get(level).removeField(found.getId());
            }
        });
    }

    private void capacitorItemFeedingAndResonance(BlockPos unused) {
        BlockPos c = arena();
        server((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            level.setBlock(c, ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
            TemporalCapacitorBlockEntity cap = (TemporalCapacitorBlockEntity) level.getBlockEntity(c);
            double before = cap.getStoredFlux();
            ItemStack shards = new ItemStack(Items.AMETHYST_SHARD, 3);
            player.setItemInHand(InteractionHand.MAIN_HAND, shards);
            player.setShiftKeyDown(false);
            BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(c), Direction.UP, c, false);
            level.getBlockState(c).useItemOn(shards, level, player, InteractionHand.MAIN_HAND, hit);
            check(shards.getCount() == 2, "Single right-click must consume 1 amethyst shard, left=" + shards.getCount());
            check(cap.getStoredFlux() >= before + 249.0, "Amethyst shard must infuse +250 Flux");

            level.setBlock(c.east(), Blocks.AMETHYST_CLUSTER.defaultBlockState(), 3);
        });
        context.waitTicks(25);
        server((level, player) -> {
            TemporalCapacitorBlockEntity cap = (TemporalCapacitorBlockEntity) level.getBlockEntity(c);
            check(cap.getStoredFlux() > 280.0, "Capacitor must continue charging with amethyst resonance: " + cap.getStoredFlux());
            level.setBlock(c.east(), Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(c, Blocks.AIR.defaultBlockState(), 3);
        });
    }

    private void rewindMobHeadAndFire(BlockPos unused) {
        BlockPos c = arena();
        AtomicReference<java.util.UUID> pigId = new AtomicReference<>();
        server((level, player) -> {
            recording(level, "bt_pig_fire", c);
            var pig = EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND);
            pig.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            pig.setNoAi(true);
            pig.setYRot(-90.0f);
            pig.setYHeadRot(-90.0f);
            level.addFreshEntity(pig);
            pigId.set(pig.getUUID());
        });
        context.waitTicks(5);
        server((level, player) -> {
            LivingEntity pig = (LivingEntity) level.getEntity(pigId.get());
            pig.setRemainingFireTicks(120);
            pig.setSharedFlagOnFire(true);
            pig.setYRot(90.0f);
            pig.setYHeadRot(90.0f);
        });
        context.waitTicks(6);
        server((level, player) -> {
            LivingEntity pig = (LivingEntity) level.getEntity(pigId.get());
            pig.hurtServer(level, level.damageSources().onFire(), 1000.0f);
        });
        context.waitTicks(25);
        // Rewind back into the burning frame (around 30 ticks ago)
        server((level, player) -> {
            ChronoField field = ChronoFieldManager.get(level).getField("bt_pig_fire");
            field.startRewind(28, -1.0);
            ChronoFieldManager.get(level).markDirtyAndSync(field);
        });
        context.waitTicks(32);
        try {
            server((level, player) -> {
                Entity entity = level.getEntity(pigId.get());
                check(entity instanceof LivingEntity living && living.isAlive(), "Rewound burned pig must be alive");
                if (entity instanceof LivingEntity living) {
                    check(living.isOnFire() && living.getRemainingFireTicks() > 0,
                            "Rewound burned pig must show fire animation (isOnFire=" + living.isOnFire()
                                    + ", fireTicks=" + living.getRemainingFireTicks() + ")");
                    float diff = Math.abs(net.minecraft.util.Mth.wrapDegrees(living.getYHeadRot() - 90.0f));
                    check(diff < 5.0f, "Rewound pig head yaw must match recorded 90 deg, got=" + living.getYHeadRot());
                    living.discard();
                }
            });
        } finally {
            removeField("bt_pig_fire");
        }
    }

    private void slowDilationRedstone(BlockPos unused) {
        BlockPos c = arena();
        BlockPos repPos = c.offset(1, 0, 0);
        BlockPos srcPos = c.offset(0, 0, 0);
        server((level, player) -> {
            ChronoFieldManager.get(level).createSphereField("bt_slow_rs", Vec3.atCenterOf(c), 6.0, TimeMode.DILATION, 0.1, true);
            // DELAY=2 is 4 game ticks in vanilla -> 40 game ticks at 0.1x speed!
            level.setBlock(repPos, Blocks.REPEATER.defaultBlockState()
                    .setValue(RepeaterBlock.FACING, Direction.WEST)
                    .setValue(RepeaterBlock.DELAY, 2), 3);
        });
        context.waitTicks(2);
        server((level, player) -> level.setBlock(srcPos, Blocks.REDSTONE_BLOCK.defaultBlockState(), 3));
        context.waitTicks(15);
        try {
            server((level, player) -> check(!level.getBlockState(repPos).getValue(RepeaterBlock.POWERED),
                    "2-redstone-tick (4gt) repeater inside 0.1x field must NOT power in 15 ticks!"));
            context.waitTicks(45);
            server((level, player) -> check(level.getBlockState(repPos).getValue(RepeaterBlock.POWERED),
                    "2-redstone-tick (4gt) repeater inside 0.1x field must power after ~40-60 ticks!"));
        } finally {
            removeField("bt_slow_rs");
            server((level, player) -> {
                level.setBlock(srcPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(repPos, Blocks.AIR.defaultBlockState(), 3);
            });
        }
    }

    // ---- A frozen item across a restart ----

    private BlockPos freezeItem() {
        BlockPos c = arena();
        server((level, player) -> {
            ChronoFieldManager.get(level).createSphereField("bt_frozen", Vec3.atCenterOf(c.above(3)), 3.0, TimeMode.STASIS, 0.0, true);
            spawnItem(level, Vec3.atCenterOf(c.above(3)), new ItemStack(Items.NETHER_STAR));
        });
        context.waitTicks(10);
        return c;
    }

    private void frozenAfterReload(BlockPos c) {
        standAt(Vec3.atBottomCenterOf(c).add(0, 0, -6));
        context.waitTicks(40);
        removeField("bt_frozen");
        context.waitTicks(40);
        server((level, player) -> {
            List<ItemEntity> items = level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(6.0),
                    e -> e.getItem().is(Items.NETHER_STAR));
            check(items.size() == 1, "the item is gone");
            check(!items.getFirst().isNoGravity() && items.getFirst().getY() < c.getY() + 1,
                    "still floating at " + (items.getFirst().getY() - c.getY()));
        });
    }

    // ---- Loop across unloaded chunks and a restart ----

    private BlockPos setUpLoopThenWalkAway() {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, Blocks.STONE.defaultBlockState(), 3);
            startLoop(level, "bt_loop_away", c);
        });
        context.waitTicks(35);
        server((level, player) -> player.gameMode.destroyBlock(c));
        context.waitTicks(12);
        server((level, player) -> check(level.getBlockState(c).is(Blocks.STONE), "precondition: playback shows the past"));
        server((level, player) -> {
            player.setGameMode(GameType.SPECTATOR);
            player.teleportTo(c.getX() + 3000.5, c.getY() + 10, c.getZ() + 0.5);
        });
        context.waitTicks(300);
        server((level, player) -> ChronoFieldMod.LOGGER.info("[BugTest] loop chunk loaded after walking away: {}", level.isLoaded(c)));
        return c;
    }

    private void loopAfterReload(BlockPos c) {
        context.waitTicks(20);
        standAt(Vec3.atBottomCenterOf(c).add(0, 10, -8));
        context.waitTicks(60);
        server((level, player) -> check(level.getBlockState(c).isAir(),
                "the loop's past stayed in the world for good: " + level.getBlockState(c)));
    }

    // ---- v1.2 Survival, Anti-Dupe & Multiplayer Regression Scenarios ----

    private void survivalCapacitorZeroStartAndPreservesFlux(BlockPos unused) {
        BlockPos c = arena();
        BlockPos capPos = c.above();
        server((level, player) -> {
            level.setBlock(capPos, ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
            TemporalCapacitorBlockEntity cap = (TemporalCapacitorBlockEntity) level.getBlockEntity(capPos);
            check(cap != null && cap.getStoredFlux() == 0.0,
                    "newly placed capacitor must start at 0 flux, got=" + (cap != null ? cap.getStoredFlux() : -1));
            TemporalCapacitorBlock.feed(level, capPos, player, new ItemStack(Items.AMETHYST_BLOCK, 1), false);
            check(cap != null && cap.getStoredFlux() >= 1000.0, "capacitor should hold >= 1000 flux after feeding amethyst block");
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_PICKAXE));
            player.gameMode.destroyBlock(capPos);
        });
        context.waitTicks(4);
        AtomicReference<ItemStack> droppedStack = new AtomicReference<>(ItemStack.EMPTY);
        server((level, player) -> {
            List<ItemEntity> drops = level.getEntitiesOfClass(ItemEntity.class, new AABB(capPos).inflate(4.0),
                    e -> e.getItem().is(ModRegistry.TEMPORAL_CAPACITOR_ITEM));
            check(drops.size() == 1, "mining capacitor in survival must drop 1 capacitor item, got=" + drops.size());
            if (!drops.isEmpty()) {
                droppedStack.set(drops.getFirst().getItem().copy());
                drops.getFirst().discard();
            }
            double savedFlux = TemporalCapacitorBlockEntity.getStoredFluxFromStack(droppedStack.get());
            check(savedFlux >= 1000.0, "dropped capacitor stack must preserve stored flux, got=" + savedFlux);

            // Re-place the charged capacitor on the stone floor at capPos (c) and verify flux is restored!
            level.setBlock(c, Blocks.AIR.defaultBlockState(), 3);
            player.setItemInHand(InteractionHand.MAIN_HAND, droppedStack.get());
            var hit = new BlockHitResult(Vec3.atCenterOf(c.below()), Direction.UP, c.below(), false);
            droppedStack.get().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
            TemporalCapacitorBlockEntity replaced = (TemporalCapacitorBlockEntity) level.getBlockEntity(c);
            check(replaced != null && replaced.getStoredFlux() >= 1000.0,
                    "re-placed capacitor must restore preserved flux, got=" + (replaced != null ? replaced.getStoredFlux() : -1));
            level.setBlock(c, Blocks.AIR.defaultBlockState(), 3);
        });
    }

    private void rewindPickupAllAntiDupe(BlockPos unused) {
        BlockPos c = arena();
        BlockPos chestPos = c;
        server((level, player) -> {
            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            Container chest = (Container) level.getBlockEntity(chestPos);
            chest.setItem(0, new ItemStack(Items.DIAMOND, 4));
            chest.setItem(1, new ItemStack(Items.DIAMOND, 4));
            recording(level, "bt_pickup_all", c);
        });
        context.waitTicks(15);
        try {
            server((level, player) -> {
                MenuProvider provider = level.getBlockState(chestPos).getMenuProvider(level, chestPos);
                player.openMenu(provider);
                // Put 1 diamond on cursor from slot 0, then double-click (PICKUP_ALL) slot 0 to vacuum slot 1 too!
                player.containerMenu.clicked(0, 0, ContainerInput.PICKUP, player);
                player.containerMenu.clicked(0, 0, ContainerInput.PICKUP_ALL, player);
                // Place carried stack into player's inventory (slot 27 in a 27-slot chest menu)
                player.containerMenu.clicked(27, 0, ContainerInput.PICKUP, player);
                player.closeContainer();
                check(player.getInventory().countItem(Items.DIAMOND) == 8,
                        "precondition: player should have pulled all 8 diamonds via PICKUP_ALL, got="
                                + player.getInventory().countItem(Items.DIAMOND));
            });
            context.waitTicks(5);
            rewind("bt_pickup_all", 30);
            server((level, player) -> {
                int inPlayer = player.getInventory().countItem(Items.DIAMOND);
                Container chest = (Container) level.getBlockEntity(chestPos);
                int inChest = 0;
                if (chest != null) {
                    for (int i = 0; i < chest.getContainerSize(); i++) {
                        if (chest.getItem(i).is(Items.DIAMOND)) inChest += chest.getItem(i).getCount();
                    }
                }
                check(inPlayer + inChest == 8,
                        "PICKUP_ALL rewind duplicated diamonds! player=" + inPlayer + " chest=" + inChest);
            });
        } finally {
            removeField("bt_pickup_all");
        }
    }

    private void ephemeralLoopShiftClickProtected(BlockPos unused) {
        BlockPos c = arena();
        BlockPos chestPos = c;
        server((level, player) -> {
            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            startLoop(level, "bt_loop_shift", c);
        });
        context.waitTicks(45);
        try {
            server((level, player) -> {
                player.getInventory().setItem(0, new ItemStack(Items.NETHERITE_INGOT, 5));
                MenuProvider provider = level.getBlockState(chestPos).getMenuProvider(level, chestPos);
                player.openMenu(provider);
                // Slot 54 in a 27-slot chest menu is hotbar slot 0 (27 chest + 27 main inv + 0 hotbar)
                player.containerMenu.clicked(54, 0, ContainerInput.QUICK_MOVE, player);
                player.closeContainer();
                check(player.getInventory().countItem(Items.NETHERITE_INGOT) == 5,
                        "shift-clicking player item into a virtual loop chest must not consume it! left="
                                + player.getInventory().countItem(Items.NETHERITE_INGOT));
            });
        } finally {
            removeField("bt_loop_shift");
        }
    }

    private void rewindArmorStandAntiDupe(BlockPos unused) {
        BlockPos c = arena();
        AtomicReference<java.util.UUID> standId = new AtomicReference<>();
        server((level, player) -> {
            ArmorStand stand = EntityTypes.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND);
            stand.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            stand.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
            level.addFreshEntity(stand);
            standId.set(stand.getUUID());
            recording(level, "bt_armor_rw", c);
        });
        context.waitTicks(10);
        try {
            server((level, player) -> {
                Entity stand = level.getEntity(standId.get());
                check(stand instanceof ArmorStand, "precondition: armor stand present");
                if (stand != null) {
                    stand.hurtServer(level, level.damageSources().playerAttack(player), 100.0f);
                    stand.hurtServer(level, level.damageSources().playerAttack(player), 100.0f);
                }
            });
            context.waitTicks(5);
            server((level, player) -> {
                // Collect dropped diamond helmet into player inventory, then simulate spending/stashing it
                for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(6.0))) {
                    item.setNoPickUpDelay();
                    item.playerTouch(player);
                }
                check(player.getInventory().countItem(Items.DIAMOND_HELMET) == 1,
                        "precondition: player picked up diamond helmet from broken armor stand");
                // Clear inventory to simulate stashing the helmet outside the field before Rewind
                player.getInventory().clearContent();
            });
            context.waitTicks(5);
            rewind("bt_armor_rw", 30);
            server((level, player) -> {
                int helmetsOnStands = 0;
                for (ArmorStand stand : level.getEntitiesOfClass(ArmorStand.class, new AABB(c).inflate(6.0))) {
                    if (stand.getItemBySlot(EquipmentSlot.HEAD).is(Items.DIAMOND_HELMET)) helmetsOnStands++;
                }
                int helmetsOnGround = onGround(level, c, Items.DIAMOND_HELMET);
                check(helmetsOnStands == 0 && helmetsOnGround == 0,
                        "rewind duplicated stripped ArmorStand helmet! onStands=" + helmetsOnStands + " onGround=" + helmetsOnGround);
            });
        } finally {
            removeField("bt_armor_rw");
        }
    }

    private void frozenExplosionClearedOnRewind(BlockPos unused) {
        BlockPos c = arena();
        BlockPos targetStone = c.offset(1, 0, 0);
        server((level, player) -> {
            level.setBlock(targetStone, Blocks.OBSIDIAN.defaultBlockState(), 3);
            level.setBlock(c.offset(2, 0, 0), Blocks.SANDSTONE.defaultBlockState(), 3);
            ChronoField field = ChronoFieldManager.get(level)
                    .createSphereField("bt_frozen_boom_rw", Vec3.atCenterOf(c), 6.0, TimeMode.STASIS, 0.0, true);
            field.setExemptionMode(ExemptionMode.ALL_PLAYERS);
        });
        context.waitTicks(12);
        try {
            server((level, player) -> {
                level.explode(null, c.getX() + 0.5, c.getY() + 0.5, c.getZ() + 0.5,
                        3.0f, net.minecraft.world.level.Level.ExplosionInteraction.TNT);
                check(ChronoFieldManager.get(level).getFrozenExplosions().heldCount() > 0,
                        "precondition: Stasis should hold explosion");
            });
            context.waitTicks(2);
            rewind("bt_frozen_boom_rw", 10);
            context.waitTicks(10);
            server((level, player) -> {
                check(ChronoFieldManager.get(level).getFrozenExplosions().heldCount() == 0,
                        "held explosion must be discarded when field enters Rewind");
                check(level.getBlockState(c.offset(2, 0, 0)).is(Blocks.SANDSTONE),
                        "discarded frozen explosion must NOT detonate sandstone after Rewind ends!");
            });
        } finally {
            removeField("bt_frozen_boom_rw");
        }
    }

    private void multiplayerSyncAndConfigSafety(BlockPos unused) {
        BlockPos c = arena();
        BlockPos anchorPos = c;
        BlockPos capPos = c.east();
        try {
            // 1. Custom small offset Phase Caliper box (3x3x3, radius 1.5) must NOT be wiped by GUI updates!
            server((level, player) -> {
                level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
                ChronoAnchorBlockEntity anchor = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
                anchor.initializeField(level, player);
                BlockPos p1 = anchorPos.offset(3, 0, 3);
                BlockPos p2 = anchorPos.offset(5, 2, 5);
                check(anchor.applyCustomBoxBounds(level, p1, p2, player), "precondition: custom 3x3x3 box applied");
                ChronoField field = ChronoFieldManager.get(level).getField(anchor.getFieldId());
                AABB originalBox = field.getBoundingBox();

                UpdateAnchorPayload update = new UpdateAnchorPayload(
                        anchorPos, TimeMode.STASIS, FieldShape.BOX, field.getRadius(), 0.0,
                        ExemptionMode.LISTED_ONLY, 0, true, 200, 600, -1.0, false, 0, 1,
                        FieldVisibility.FULL, TargetFilterMode.ALL, List.of(),
                        0.0, 2.0, 60, field.getAnchorOffset(), UpdateAnchorPayload.Action.APPLY_SETTINGS
                );
                anchor.handleConfigUpdate(player, update);
                check(field.getBoundingBox().equals(originalBox),
                        "GUI settings update clobbered custom Phase Caliper box! before=" + originalBox + " after=" + field.getBoundingBox());

                // 2. Survival Stasis anchor starts starved (0 flux) -> charging adjacent capacitor immediately flips hasOperationalStasis!
                check(!ChronoFieldManager.get(level).hasOperationalStasis(),
                        "starved survival stasis anchor must not mark operational stasis");
                level.setBlock(capPos, ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
                TemporalCapacitorBlock.feed(level, capPos, player, new ItemStack(Items.AMETHYST_BLOCK, 1), false);
            });
            context.waitTicks(2);
            server((level, player) -> check(ChronoFieldManager.get(level).hasOperationalStasis(),
                    "charging adjacent capacitor must immediately activate survival Stasis operational flag!"));

            // 3. Range-entry sync: idle Stasis field created >200 blocks away must sync to client within 4 ticks of entering range!
            BlockPos farPos = c.offset(220, 0, 0);
            server((level, player) -> ChronoFieldManager.get(level)
                    .createSphereField("bt_far_sync", Vec3.atCenterOf(farPos), 5.0, TimeMode.STASIS, 0.0, true));
            context.waitTicks(4);
            context.runOnClient(client -> check(ClientFieldCache.getField("bt_far_sync") == null,
                    "precondition: far field >200 blocks away should not have been sent yet"));
            standAt(Vec3.atBottomCenterOf(farPos).add(0, 0, -10));
            context.waitTicks(4);
            context.runOnClient(client -> check(ClientFieldCache.getField("bt_far_sync") != null,
                    "idle field must sync immediately (within 4 ticks) when a player enters range!"));
        } finally {
            removeField("bt_far_sync");
            server((level, player) -> {
                level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(capPos, Blocks.AIR.defaultBlockState(), 3);
            });
        }
    }

    private void nonExemptPlayerStasisAndSlowMo(BlockPos unused) {
        BlockPos c = arena();
        try {
            // 1. Non-exempt player in STASIS must be 100% frozen (ground walk/jump AND mid-air freeze)
            standAt(Vec3.atBottomCenterOf(c));
            look(0.0f, 0.0f);
            server((level, player) -> {
                ChronoField f = ChronoFieldManager.get(level)
                        .createSphereField("bt_player_stasis", Vec3.atCenterOf(c), 8.0, TimeMode.STASIS, 0.0, true);
                f.setExemptionMode(ExemptionMode.NONE);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });
            context.waitTicks(4);
            AtomicReference<Vec3> startPos = new AtomicReference<>();
            server((level, player) -> startPos.set(player.position()));
            context.getInput().holdKey(options -> options.keyUp);
            context.getInput().holdKey(options -> options.keyJump);
            context.waitTicks(20);
            context.getInput().releaseKey(options -> options.keyUp);
            context.getInput().releaseKey(options -> options.keyJump);
            context.waitTicks(2);
            server((level, player) -> {
                double moved = player.position().distanceTo(startPos.get());
                check(moved < 0.05, "non-exempt player moved in Stasis (server): moved=" + moved);
            });
            context.runOnClient(client -> {
                double moved = client.player.position().distanceTo(startPos.get());
                check(moved < 0.05, "non-exempt player moved in Stasis (client): moved=" + moved);
            });

            // Mid-air freeze check
            removeField("bt_player_stasis");
            context.waitTicks(3);
            standAt(Vec3.atBottomCenterOf(c).add(0, 3.0, 0));
            server((level, player) -> {
                ChronoField f = ChronoFieldManager.get(level)
                        .createSphereField("bt_player_stasis", Vec3.atCenterOf(c.above(3)), 8.0, TimeMode.STASIS, 0.0, true);
                f.setExemptionMode(ExemptionMode.NONE);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });
            context.waitTicks(4);
            AtomicReference<Double> airY = new AtomicReference<>();
            server((level, player) -> airY.set(player.getY()));
            context.waitTicks(20);
            server((level, player) -> check(Math.abs(player.getY() - airY.get()) < 0.05,
                    "non-exempt player fell in mid-air Stasis: dy=" + (player.getY() - airY.get())));
            removeField("bt_player_stasis");
            context.waitTicks(5);

            // 2. Non-exempt player in Slow-Motion: 0.50x must walk much faster than 0.05x on the ground!
            double dist50 = measureWalkDistance(c, "bt_player_slow50", 0.50, ExemptionMode.NONE);
            double dist05 = measureWalkDistance(c, "bt_player_slow05", 0.05, ExemptionMode.NONE);
            double distExempt = measureWalkDistance(c, "bt_player_exempt", 0.05, ExemptionMode.ALL_PLAYERS);
            ChronoFieldMod.LOGGER.info("[BugTest] walk distances (20t): 0.50x={}, 0.05x={}, exempt={}",
                    String.format(java.util.Locale.ROOT, "%.3f", dist50),
                    String.format(java.util.Locale.ROOT, "%.3f", dist05),
                    String.format(java.util.Locale.ROOT, "%.3f", distExempt));
            check(dist50 > 1.2 && dist50 < 3.2, "0.50x walk distance should be ~2.1 blocks, got=" + dist50);
            check(dist05 > 0.05 && dist05 < 0.45, "0.05x walk distance should be ~0.21 blocks, got=" + dist05);
            check(dist50 > dist05 * 5.0, "0.50x walk must be dramatically faster than 0.05x! dist50=" + dist50 + " dist05=" + dist05);
            check(distExempt > 3.0, "exempt player in 0.05x must still walk at full speed, got=" + distExempt);
        } finally {
            removeField("bt_player_stasis");
            removeField("bt_player_slow50");
            removeField("bt_player_slow05");
            removeField("bt_player_exempt");
        }
    }

    private double measureWalkDistance(BlockPos c, String id, double scale, ExemptionMode exemptionMode) {
        standAt(Vec3.atBottomCenterOf(c.offset(0, 0, -6)));
        look(0.0f, 0.0f);
        context.waitTicks(4);
        server((level, player) -> {
            ChronoField f = ChronoFieldManager.get(level)
                    .createSphereField(id, Vec3.atCenterOf(c), 12.0, TimeMode.DILATION, scale, true);
            f.setExemptionMode(exemptionMode);
            ChronoFieldManager.get(level).markDirtyAndSync(f);
        });
        context.waitTicks(4);
        AtomicReference<Vec3> start = new AtomicReference<>();
        server((level, player) -> start.set(player.position()));
        context.getInput().holdKeyFor(options -> options.keyUp, 20);
        context.waitTicks(3);
        AtomicReference<Double> dist = new AtomicReference<>(0.0);
        server((level, player) -> dist.set(Math.hypot(player.getX() - start.get().x, player.getZ() - start.get().z)));
        removeField(id);
        context.waitTicks(3);
        return dist.get();
    }

    private static ItemStack enchantedItem(ServerLevel level, Item item, ResourceKey<Enchantment> key) {
        ItemStack stack = new ItemStack(item);
        Holder<Enchantment> holder = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(key);
        stack.enchant(holder, 1);
        return stack;
    }

    private void stasisLookLockAndGui(BlockPos unused) {
        BlockPos c = arena();
        AtomicReference<String> orbFieldId = new AtomicReference<>();
        try {
            // 1. Anchor Stasis look lock (client + server snapback) + Chat & Inventory usability
            standAt(Vec3.atBottomCenterOf(c));
            look(15.0f, 10.0f);
            context.waitTicks(2);
            server((level, player) -> {
                ChronoField f = ChronoFieldManager.get(level)
                        .createSphereField("bt_look_lock", Vec3.atCenterOf(c), 8.0, TimeMode.STASIS, 0.0, true);
                f.setExemptionMode(ExemptionMode.NONE);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });
            context.waitTicks(4);

            AtomicReference<Float> lockedYaw = new AtomicReference<>(0.0f);
            AtomicReference<Float> lockedPitch = new AtomicReference<>(0.0f);
            server((level, player) -> {
                lockedYaw.set(player.getYRot());
                lockedPitch.set(player.getXRot());
            });

            // Client turn() must be blocked
            context.runOnClient(client -> {
                check(ClientFieldCache.isLocalPlayerLookLocked(client.player), "player must be look-locked inside non-exempt Stasis");
                client.player.turn(200.0, 100.0);
                check(Math.abs(Mth.degreesDifference(client.player.getYRot(), lockedYaw.get())) < 0.5f,
                        "client yaw changed in Stasis: " + client.player.getYRot() + " vs " + lockedYaw.get());
                check(Math.abs(client.player.getXRot() - lockedPitch.get()) < 0.5f,
                        "client pitch changed in Stasis: " + client.player.getXRot() + " vs " + lockedPitch.get());
            });
            context.waitTicks(2);
            server((level, player) -> {
                check(Math.abs(Mth.degreesDifference(player.getYRot(), lockedYaw.get())) < 1.5f,
                        "server yaw changed in Stasis: " + player.getYRot() + " vs " + lockedYaw.get());
                check(Math.abs(player.getXRot() - lockedPitch.get()) < 1.5f,
                        "server pitch changed in Stasis: " + player.getXRot() + " vs " + lockedPitch.get());
                // Simulate spoofed server-side rotation packet -> must snap back within 2 ticks
                player.setYRot(lockedYaw.get() + 60.0f);
                player.setXRot(Math.clamp(lockedPitch.get() - 35.0f, -90.0f, 90.0f));
            });
            context.waitTicks(3);
            server((level, player) -> {
                check(Math.abs(Mth.degreesDifference(player.getYRot(), lockedYaw.get())) < 1.5f,
                        "server failed to snap spoofed yaw back in Stasis: " + player.getYRot() + " vs " + lockedYaw.get());
                check(Math.abs(player.getXRot() - lockedPitch.get()) < 1.5f,
                        "server failed to snap spoofed pitch back in Stasis: " + player.getXRot() + " vs " + lockedPitch.get());
            });

            // Chat and Inventory screens must open cleanly while frozen in Stasis
            context.runOnClient(client -> {
                client.gui.setScreen(new ChatScreen("", false));
                check(client.gui.screen() instanceof ChatScreen, "ChatScreen must open while in Stasis");
            });
            context.waitTicks(2);
            context.runOnClient(client -> {
                client.gui.setScreen(new InventoryScreen(client.player));
                check(client.gui.screen() instanceof InventoryScreen, "InventoryScreen must open while in Stasis");
            });
            context.waitTicks(2);
            context.runOnClient(client -> {
                client.gui.setScreen(null);
                check(ClientFieldCache.isLocalPlayerLookLocked(client.player), "look lock must persist after closing GUI");
                client.player.turn(180.0, 90.0);
                check(Math.abs(Mth.degreesDifference(client.player.getYRot(), lockedYaw.get())) < 0.5f,
                        "client yaw changed after closing GUI in Stasis");
            });

            removeField("bt_look_lock");
            context.waitTicks(4);

            // 2. Chrono Orb Stasis bubble (thrown by someone else) must also lock movement AND rotation
            AtomicReference<Vec3> orbStartPos = new AtomicReference<>();
            server((level, player) -> {
                orbStartPos.set(player.position());
                lockedYaw.set(player.getYRot());
                lockedPitch.set(player.getXRot());
                ChronoField orbField = ChronoFieldManager.get(level).createTemporarySphereField(
                        player.position().add(0, 1, 0),
                        ChronoOrbItem.STASIS_RADIUS,
                        TimeMode.STASIS,
                        0.0,
                        ChronoOrbItem.STASIS_DURATION_TICKS,
                        java.util.UUID.randomUUID()
                );
                orbFieldId.set(orbField.getId());
            });
            context.waitTicks(4);
            context.runOnClient(client -> {
                check(ClientFieldCache.isLocalPlayerLookLocked(client.player),
                        "player must be look-locked inside non-exempt Chrono Orb Stasis");
                client.player.turn(180.0, 60.0);
                check(Math.abs(Mth.degreesDifference(client.player.getYRot(), lockedYaw.get())) < 0.5f,
                        "client yaw changed inside Chrono Orb Stasis");
            });
            context.getInput().holdKeyFor(options -> options.keyUp, 15);
            context.waitTicks(2);
            server((level, player) -> {
                double moved = player.position().distanceTo(orbStartPos.get());
                check(moved < 0.05, "non-exempt player moved inside Chrono Orb Stasis: moved=" + moved);
            });

            // After Stasis ends, looking around works normally again
            removeField(orbFieldId.get());
            orbFieldId.set(null);
            context.waitTicks(4);
            context.runOnClient(client -> {
                check(!ClientFieldCache.isLocalPlayerLookLocked(client.player), "look lock must clear once Stasis ends");
                client.player.turn(120.0, 0.0);
                check(Math.abs(Mth.degreesDifference(client.player.getYRot(), lockedYaw.get())) > 10.0f,
                        "player could not turn after Stasis ended: yaw=" + client.player.getYRot());
            });
        } finally {
            context.runOnClient(client -> {
                if (client.gui.screen() != null) client.gui.setScreen(null);
            });
            removeField("bt_look_lock");
            if (orbFieldId.get() != null) removeField(orbFieldId.get());
        }
    }

    private void temporalWardArmor(BlockPos unused) {
        BlockPos c = arena();
        AtomicReference<Zombie> wardZombieRef = new AtomicReference<>();
        AtomicReference<Horse> wardHorseRef = new AtomicReference<>();
        AtomicReference<ItemStack> savedHelmet = new AtomicReference<>(ItemStack.EMPTY);
        try {
            server((level, player) -> {
                savedHelmet.set(player.getItemBySlot(EquipmentSlot.HEAD).copy());
                var reg = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
                Holder<Enchantment> ward = reg.getOrThrow(ModEnchantments.TEMPORAL_WARD);
                check(ward.is(EnchantmentTags.NON_TREASURE),
                        "chronofield:temporal_ward must be in #minecraft:non_treasure");
            });

            // 1. Player with Temporal Ward moves AND turns freely inside Stasis (ExemptionMode.NONE)
            standAt(Vec3.atBottomCenterOf(c));
            look(0.0f, 0.0f);
            server((level, player) -> {
                player.setItemSlot(EquipmentSlot.HEAD, enchantedItem(level, Items.DIAMOND_HELMET, ModEnchantments.TEMPORAL_WARD));
                ChronoField f = ChronoFieldManager.get(level)
                        .createSphereField("bt_ward_stasis", Vec3.atCenterOf(c), 12.0, TimeMode.STASIS, 0.0, true);
                f.setExemptionMode(ExemptionMode.NONE);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });
            context.waitTicks(4);
            AtomicReference<Vec3> startPos = new AtomicReference<>();
            AtomicReference<Float> startYaw = new AtomicReference<>(0.0f);
            server((level, player) -> {
                startPos.set(player.position());
                startYaw.set(player.getYRot());
            });
            context.runOnClient(client -> {
                check(!ClientFieldCache.isLocalPlayerLookLocked(client.player),
                        "Temporal Ward player must NOT be look-locked in Stasis");
                client.player.turn(120.0, 0.0);
                check(Math.abs(Mth.degreesDifference(client.player.getYRot(), startYaw.get())) > 10.0f,
                        "Temporal Ward player must turn freely in Stasis");
            });
            context.getInput().holdKeyFor(options -> options.keyUp, 15);
            context.waitTicks(2);
            server((level, player) -> {
                double moved = Math.hypot(player.getX() - startPos.get().x, player.getZ() - startPos.get().z);
                check(moved > 1.5, "Temporal Ward player must walk freely in Stasis, moved=" + moved);
            });

            // Dynamic unequip / re-equip inside Stasis must update immediately
            server((level, player) -> player.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY));
            context.waitTicks(3);
            context.runOnClient(client -> check(ClientFieldCache.isLocalPlayerLookLocked(client.player),
                    "removing Temporal Ward inside Stasis must immediately lock the player"));
            server((level, player) -> player.setItemSlot(EquipmentSlot.HEAD,
                    enchantedItem(level, Items.DIAMOND_HELMET, ModEnchantments.TEMPORAL_WARD)));
            context.waitTicks(3);
            context.runOnClient(client -> check(!ClientFieldCache.isLocalPlayerLookLocked(client.player),
                    "re-equipping Temporal Ward inside Stasis must immediately unlock the player"));

            // 2. Player with Temporal Ward walks at full speed in 0.05x Slow-Motion
            removeField("bt_ward_stasis");
            context.waitTicks(3);
            double wardWalk = measureWalkDistance(c, "bt_ward_slow05", 0.05, ExemptionMode.NONE);
            check(wardWalk > 3.0, "Temporal Ward player in 0.05x Slow-Motion must walk at full speed, got=" + wardWalk);

            // 3. Mobs wearing Temporal Ward (Zombie helmet & Horse body armor) are immune to all temporal systems
            server((level, player) -> {
                ChronoField f = ChronoFieldManager.get(level)
                        .createSphereField("bt_ward_mob_stasis", Vec3.atCenterOf(c), 12.0, TimeMode.STASIS, 0.0, true);
                f.setExemptionMode(ExemptionMode.NONE);
                ChronoFieldManager.get(level).markDirtyAndSync(f);

                Zombie zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
                zombie.snapTo(c.getX() + 2.5, c.getY(), c.getZ() + 0.5, 0.0f, 0.0f);
                zombie.setItemSlot(EquipmentSlot.HEAD, enchantedItem(level, Items.IRON_HELMET, ModEnchantments.TEMPORAL_WARD));
                level.addFreshEntity(zombie);
                wardZombieRef.set(zombie);

                Horse horse = EntityTypes.HORSE.create(level, EntitySpawnReason.COMMAND);
                horse.snapTo(c.getX() - 2.5, c.getY(), c.getZ() + 0.5, 0.0f, 0.0f);
                horse.setItemSlot(EquipmentSlot.BODY, enchantedItem(level, Items.IRON_HORSE_ARMOR, ModEnchantments.TEMPORAL_WARD));
                level.addFreshEntity(horse);
                wardHorseRef.set(horse);
            });
            context.waitTicks(4);

            server((level, player) -> {
                Zombie zombie = wardZombieRef.get();
                Horse horse = wardHorseRef.get();
                ChronoFieldManager mgr = ChronoFieldManager.get(level);

                check(TemporalTickScheduler.evaluateEntityTick(level, zombie) == 1,
                        "Temporal Ward zombie must tick normally inside Stasis");
                check(TemporalTickScheduler.evaluateEntityTick(level, horse) == 1,
                        "Temporal Ward horse (BODY slot) must tick normally inside Stasis");

                // Phase Caliper local stasis must refuse to freeze warded zombie
                mgr.applyLocalEntityStasis(zombie.getUUID(), 100);
                check(!mgr.isEntityInLocalStasis(zombie.getUUID()),
                        "local stasis must NOT freeze a Temporal Ward zombie");

                // Rewind Arrow mark must refuse warded zombie
                RewindMarks.mark(level, zombie, RewindMarks.Frame.of(zombie));
                check(!RewindMarks.isMarked(zombie.getUUID()),
                        "RewindMarks must NOT mark a Temporal Ward zombie");

                // Time Debt must treat warded zombie as NOT held
                check(!TimeDebts.isHeld(level, zombie),
                        "TimeDebts.isHeld must return false for a Temporal Ward zombie");

                // Paradox Echo must NOT schedule an echo on warded zombie
                ItemStack prevHand = player.getMainHandItem().copy();
                player.setItemInHand(InteractionHand.MAIN_HAND, enchantedItem(level, Items.IRON_SWORD, ModEnchantments.PARADOX));
                float hpBefore = zombie.getHealth();
                ParadoxEchoes.onDamaged(zombie, level.damageSources().playerAttack(player), 5.0f, false);
                player.setItemInHand(InteractionHand.MAIN_HAND, prevHand);
                zombie.setHealth(hpBefore);
            });
            context.runOnClient(client -> {
                Entity cz = client.level.getEntity(wardZombieRef.get().getId());
                Entity ch = client.level.getEntity(wardHorseRef.get().getId());
                check(cz != null && ClientFieldCache.evaluateClientEntityTick(cz).ticksToRun() == 1,
                        "client must tick Temporal Ward zombie normally inside Stasis");
                check(ch != null && ClientFieldCache.evaluateClientEntityTick(ch).ticksToRun() == 1,
                        "client must tick Temporal Ward horse normally inside Stasis");
            });
            // Confirm no Paradox echo hit lands after 25 ticks
            AtomicReference<Float> zHp = new AtomicReference<>(0.0f);
            server((level, player) -> zHp.set(wardZombieRef.get().getHealth()));
            context.waitTicks(25);
            server((level, player) -> check(Math.abs(wardZombieRef.get().getHealth() - zHp.get()) < 0.01f,
                    "Paradox echo must NOT damage a Temporal Ward zombie"));
        } finally {
            removeField("bt_ward_stasis");
            removeField("bt_ward_slow05");
            removeField("bt_ward_mob_stasis");
            server((level, player) -> {
                player.setItemSlot(EquipmentSlot.HEAD, savedHelmet.get());
                if (wardZombieRef.get() != null) wardZombieRef.get().discard();
                if (wardHorseRef.get() != null) wardHorseRef.get().discard();
            });
        }
    }

    private void v13FeaturesVerify(BlockPos unused) {
        BlockPos c = arena();
        BlockPos capPos = c.offset(-16, 0, 0);
        BlockPos relayPos = c.offset(-8, 0, 0);
        BlockPos anchorPos = c.offset(0, 0, 0);
        AtomicReference<Zombie> z1 = new AtomicReference<>();
        AtomicReference<Zombie> z2 = new AtomicReference<>();
        AtomicReference<Arrow> a1 = new AtomicReference<>();
        AtomicReference<String> riftId = new AtomicReference<>();
        AtomicReference<ItemStack> savedHelmet = new AtomicReference<>(ItemStack.EMPTY);
        try {
            // 1. Temporal Immunity Potion protects player & mob in Stasis
            standAt(Vec3.atBottomCenterOf(c));
            look(0.0f, 0.0f);
            server((level, player) -> {
                savedHelmet.set(player.getItemBySlot(EquipmentSlot.HEAD).copy());
                check(ModRegistry.TEMPORAL_IMMUNITY_EFFECT != null
                                && ModRegistry.TEMPORAL_IMMUNITY_POTION != null
                                && ModRegistry.LONG_TEMPORAL_IMMUNITY_POTION != null,
                        "Temporal Immunity effect & potions must be registered");
                player.addEffect(new net.minecraft.world.effect.MobEffectInstance(ModRegistry.TEMPORAL_IMMUNITY_EFFECT, 200));
                ChronoField f = ChronoFieldManager.get(level)
                        .createSphereField("bt_v13_stasis", Vec3.atCenterOf(c), 12.0, TimeMode.STASIS, 0.0, true);
                f.setExemptionMode(ExemptionMode.NONE);
                ChronoFieldManager.get(level).markDirtyAndSync(f);

                Zombie zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
                zombie.snapTo(c.getX() + 3.0, c.getY(), c.getZ() + 0.5, 0.0f, 0.0f);
                zombie.addEffect(new net.minecraft.world.effect.MobEffectInstance(ModRegistry.TEMPORAL_IMMUNITY_EFFECT, 200));
                level.addFreshEntity(zombie);
                z1.set(zombie);
            });
            context.waitTicks(4);
            context.runOnClient(client -> check(!ClientFieldCache.isLocalPlayerLookLocked(client.player),
                    "Temporal Immunity potion must prevent Stasis look lock"));
            server((level, player) -> {
                check(TemporalTickScheduler.evaluateEntityTick(level, z1.get()) == 1,
                        "Temporal Immunity mob must tick normally in Stasis");
                player.removeEffect(ModRegistry.TEMPORAL_IMMUNITY_EFFECT);
                z1.get().discard();
                z1.set(null);
            });
            removeField("bt_v13_stasis");
            context.waitTicks(3);

            // 2. Accelerated non-exempt player walks noticeably faster in 2.5x Dilation field
            double distNormal = measureWalkDistance(c, "bt_v13_norm", 1.0, ExemptionMode.NONE);
            double distAccel = measureWalkDistance(c, "bt_v13_accel", 2.5, ExemptionMode.NONE);
            ChronoFieldMod.LOGGER.info("[BugTest] accel walk distances (20t): 1.0x={}, 2.5x={}",
                    String.format(java.util.Locale.ROOT, "%.3f", distNormal),
                    String.format(java.util.Locale.ROOT, "%.3f", distAccel));
            check(distAccel > distNormal * 1.45,
                    "2.5x Dilation must accelerate non-exempt player! norm=" + distNormal + " accel=" + distAccel);

            // 3. Time Siphon slows victim + victim's arrow and accelerates attacker; blocked by Temporal Ward
            server((level, player) -> {
                Zombie victim = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
                victim.snapTo(c.getX() + 1.5, c.getY(), c.getZ() + 0.5, 0.0f, 0.0f);
                level.addFreshEntity(victim);
                z1.set(victim);

                Arrow arrow = new Arrow(level, victim, new ItemStack(Items.ARROW), null);
                arrow.setPos(c.getX() + 2.0, c.getY() + 1.5, c.getZ() + 0.5);
                level.addFreshEntity(arrow);
                a1.set(arrow);

                Zombie warded = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
                warded.snapTo(c.getX() - 2.0, c.getY(), c.getZ() + 0.5, 0.0f, 0.0f);
                warded.setItemSlot(EquipmentSlot.HEAD, enchantedItem(level, Items.IRON_HELMET, ModEnchantments.TEMPORAL_WARD));
                level.addFreshEntity(warded);
                z2.set(warded);

                ItemStack prev = player.getMainHandItem().copy();
                player.setItemInHand(InteractionHand.MAIN_HAND, enchantedItem(level, Items.IRON_SWORD, ModEnchantments.TIME_SIPHON));
                TimeSiphons.onDamaged(victim, level.damageSources().playerAttack(player), 4.0f, false);
                TimeSiphons.onDamaged(warded, level.damageSources().playerAttack(player), 4.0f, false);
                player.setItemInHand(InteractionHand.MAIN_HAND, prev);

                ChronoFieldManager mgr = ChronoFieldManager.get(level);
                var vDil = mgr.getEntityDilation(victim.getUUID());
                var aDil = mgr.getEntityDilation(arrow.getUUID());
                var pDil = mgr.getEntityDilation(player.getUUID());
                var wDil = mgr.getEntityDilation(warded.getUUID());
                check(vDil != null && vDil.scale < 0.5, "Time Siphon must slow victim");
                check(aDil != null && aDil.scale < 0.5, "Time Siphon must slow victim's projectile");
                check(pDil != null && pDil.scale > 1.2, "Time Siphon must accelerate attacker");
                check(wDil == null, "Temporal Ward must block Time Siphon slow");

                // Clean up before next section
                mgr.removeEntityDilation(victim.getUUID());
                mgr.removeEntityDilation(arrow.getUUID());
                mgr.removeEntityDilation(player.getUUID());
                victim.discard();
                arrow.discard();
                warded.discard();
                z1.set(null);
                z2.set(null);
                a1.set(null);
            });

            // 4. Flux Relay wirelessly powers a survival Chrono Anchor 16 blocks from a Temporal Capacitor
            server((level, player) -> {
                level.setBlock(capPos, ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
                level.setBlock(relayPos, ModRegistry.FLUX_RELAY_BLOCK.defaultBlockState(), 3);
                level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
                if (level.getBlockEntity(capPos) instanceof TemporalCapacitorBlockEntity cap) {
                    cap.addFlux(5000.0);
                }
                if (level.getBlockEntity(anchorPos) instanceof ChronoAnchorBlockEntity anchor) {
                    anchor.initializeField(level, null);
                    ChronoField f = ChronoFieldManager.get(level).getField(anchor.getFieldId());
                    check(f != null, "relay anchor field must exist");
                    f.setCreativeMode(false);
                    f.setMode(TimeMode.DILATION);
                    f.setConfiguredTimeScale(0.25);
                    f.setStarvedOfFlux(true);
                }
            });
            context.waitTicks(25);
            server((level, player) -> {
                ChronoAnchorBlockEntity anchor = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
                TemporalCapacitorBlockEntity cap = (TemporalCapacitorBlockEntity) level.getBlockEntity(capPos);
                ChronoField f = ChronoFieldManager.get(level).getField(anchor.getFieldId());
                check(f != null && !f.isStarvedOfFlux() && f.isOperational(),
                        "Flux Relay must wirelessly power survival Anchor 16 blocks away! starved=" + (f != null && f.isStarvedOfFlux()));
                check(cap.getStoredFlux() < 5100.0, "Capacitor must supply Flux through Relay");
                ChronoFieldManager.get(level).removeField(anchor.getFieldId());
                level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(relayPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(capPos, Blocks.AIR.defaultBlockState(), 3);
            });

            // 5. Chaotic Temporal Rift (TimeMode.ANOMALY)
            standAt(Vec3.atBottomCenterOf(c));
            server((level, player) -> {
                player.setGameMode(GameType.SURVIVAL);
                player.setItemSlot(EquipmentSlot.HEAD, enchantedItem(level, Items.DIAMOND_HELMET, ModEnchantments.TEMPORAL_WARD));
                player.addEffect(new net.minecraft.world.effect.MobEffectInstance(ModRegistry.TEMPORAL_IMMUNITY_EFFECT, 400));

                ChronoField rift = ChronoFieldManager.get(level).createTemporalRift(Vec3.atCenterOf(c), 8.0, 400);
                riftId.set(rift.getId());

                // Anchor cannot be configured to ANOMALY
                check(!rift.isPlayerExempt(player),
                        "ANOMALY must affect survival players even with Temporal Ward & Immunity potion");
                player.setGameMode(GameType.CREATIVE);
                check(rift.isPlayerExempt(player),
                        "ANOMALY must exempt creative players");
                player.setGameMode(GameType.SURVIVAL);

                // Verify per-entity chaotic variance & mode switching across 1..3s (20..60 ticks)
                long seed = rift.getAnomalySeed();
                java.util.Set<Double> distinctScalesAtT0 = new java.util.HashSet<>();
                for (int i = 0; i < 12; i++) {
                    java.util.UUID id = new java.util.UUID(i * 1337L + 1, i * 97L + 5);
                    distinctScalesAtT0.add(AnomalyChaos.evaluate(seed, id, 0).scale());
                }
                check(distinctScalesAtT0.size() >= 3,
                        "ANOMALY must place different entities in different modes simultaneously! got=" + distinctScalesAtT0);

                java.util.UUID sampleId = new java.util.UUID(42L, 99L);
                double initialScale = AnomalyChaos.evaluate(seed, sampleId, 0).scale();
                boolean switched = false;
                for (int t = 1; t <= 65; t++) {
                    if (AnomalyChaos.evaluate(seed, sampleId, t).scale() != initialScale) {
                        switched = true;
                        break;
                    }
                }
                check(switched, "ANOMALY entity must switch temporal mode within 65 ticks (1..3s)");
            });

            // Confirm radius actually pulses dynamically over server ticks
            AtomicReference<Double> minR = new AtomicReference<>(999.0);
            AtomicReference<Double> maxR = new AtomicReference<>(0.0);
            for (int step = 0; step < 6; step++) {
                context.waitTicks(8);
                server((level, player) -> {
                    ChronoField r = ChronoFieldManager.get(level).getField(riftId.get());
                    if (r != null) {
                        minR.set(Math.min(minR.get(), r.getRadius()));
                        maxR.set(Math.max(maxR.get(), r.getRadius()));
                    }
                });
            }
            check(minR.get() >= 6.5 - 1e-6 && maxR.get() <= 9.5 + 1e-6,
                    "ANOMALY radius must stay within ±1.5 of base 8.0! minR=" + minR.get() + " maxR=" + maxR.get());
            check(maxR.get() - minR.get() > 0.3,
                    "ANOMALY radius must pulse dynamically! minR=" + minR.get() + " maxR=" + maxR.get());

            // Confirm Phase Caliper collapses Rift and removes it
            server((level, player) -> {
                ChronoField r = ChronoFieldManager.get(level).getField(riftId.get());
                player.snapTo(r.getCenter().x, r.getCenter().y - 1.0, r.getCenter().z);
                check(TemporalRiftSpawner.tryCollapseRift(level, player),
                        "tryCollapseRift must collapse nearby ANOMALY Rift");
                check(ChronoFieldManager.get(level).getField(riftId.get()) == null,
                        "collapsed Rift must be removed from ChronoFieldManager");
                riftId.set(null);
            });
        } finally {
            removeField("bt_v13_stasis");
            removeField("bt_v13_norm");
            removeField("bt_v13_accel");
            if (riftId.get() != null) removeField(riftId.get());
            server((level, player) -> {
                player.setGameMode(GameType.SURVIVAL);
                player.removeEffect(ModRegistry.TEMPORAL_IMMUNITY_EFFECT);
                player.setItemSlot(EquipmentSlot.HEAD, savedHelmet.get());
                ChronoFieldManager.get(level).removeEntityDilation(player.getUUID());
                TemporalTickScheduler.clearPlayerAccelerationAttributes(player);
                if (z1.get() != null) z1.get().discard();
                if (z2.get() != null) z2.get().discard();
                if (a1.get() != null) a1.get().discard();
                level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(relayPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(capPos, Blocks.AIR.defaultBlockState(), 3);
            });
        }
    }

    private void chronophageV2Verify(BlockPos c) {
        BlockPos anchorPos = c.offset(0, 0, 6);
        BlockPos adjCapPos = anchorPos.below();
        BlockPos relayPos = anchorPos.offset(10, 0, 0);
        BlockPos farCapPos = anchorPos.offset(20, 0, 0);
        AtomicReference<ChronophageEntity> mobRef = new AtomicReference<>();
        AtomicReference<Cow> cowRef = new AtomicReference<>();
        AtomicReference<Cow> farCowRef = new AtomicReference<>();
        AtomicReference<Double> relayFluxBefore = new AtomicReference<>(0.0);
        AtomicReference<String> riftIdRef = new AtomicReference<>();

        try {
            // 1. Setup survival Anchor (radius 3.0 to test small-anchor fallback) with adjacent Capacitor
            standAt(Vec3.atBottomCenterOf(c));
            server((level, player) -> {
                player.setGameMode(GameType.SURVIVAL);
                level.setBlock(adjCapPos, ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
                ((TemporalCapacitorBlockEntity) level.getBlockEntity(adjCapPos)).addFlux(5000.0);
                level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
                ChronoAnchorBlockEntity anchor = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
                anchor.initializeField(level, player);
                ChronoField field = anchor.getOrCreateField(level);
                field.setCreativeMode(false);
                field.setSphereBounds(Vec3.atCenterOf(anchorPos), 3.0);
                field.setMode(TimeMode.DILATION);
                field.setConfiguredTimeScale(1.0);
                field.resetTemporalStress();
                field.resetRewindsSinceChronophage();
            });

            // 2. Verify 1.0x Dilation NEVER builds stress or spawns a Chronophage
            context.waitTicks(30);
            server((level, player) -> {
                ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
                check(field.getTemporalStress() == 0.0,
                        "1.0x Dilation must build 0 temporalStress, got=" + field.getTemporalStress());
                check(!ChronophageSpawner.isTimeDistorted(field), "1.0x Dilation must not be marked distorted");
                check(TemporalRiftSpawner.riftChance(field) == 0.0, "1.0x Dilation riftChance must be 0.0");
                check(TemporalRiftSpawner.evaluateForecast(level, field, 0).reason() == TemporalRiftSpawner.REASON_STABLE_TIME,
                        "1.0x Dilation Anchor forecast must report REASON_STABLE_TIME");
            });

            // 3. Verify stress builds on STASIS, Slow-Mo, Accel, and Rewind
            server((level, player) -> {
                ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
                field.setMode(TimeMode.STASIS);
            });
            context.waitTicks(20);
            server((level, player) -> {
                ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
                double afterStasis = field.getTemporalStress();
                check(afterStasis > 0.3, "STASIS must build temporalStress, got=" + afterStasis);

                field.setMode(TimeMode.DILATION);
                field.setConfiguredTimeScale(0.25);
                field.resetTemporalStress();
            });
            context.waitTicks(20);
            server((level, player) -> {
                ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
                double afterSlow = field.getTemporalStress();
                check(afterSlow > 0.1, "Slow-Motion must build temporalStress, got=" + afterSlow);

                field.setConfiguredTimeScale(2.5);
                field.resetTemporalStress();
            });
            context.waitTicks(20);
            server((level, player) -> {
                ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
                double afterAccel = field.getTemporalStress();
                check(afterAccel > 0.1, "Acceleration must build temporalStress, got=" + afterAccel);

                field.resetTemporalStress();
                field.startRewind(20, -1.0);
                check(field.getTemporalStress() >= 20.0, "startRewind must burst temporalStress, got=" + field.getTemporalStress());
                check(TemporalRiftSpawner.riftChance(field) > 0.0, "Distorted field must have >0 riftChance");
                check(TemporalRiftSpawner.computeRiftChance(true, 1) > TemporalRiftSpawner.computeRiftChance(true, 0),
                        "rewind stacks must increase Rift chance");

                // 4. Rift-only Chronophage spawn with 3-block headroom + Enderman dimensions + stress reset
                field.finishRewind();
                field.setMode(TimeMode.DILATION);
                field.setConfiguredTimeScale(2.0);
                ChronoField spawnRift = TemporalRiftSpawner.openRift(level, field.getCenter(), 5.0, 400, field);
                check(field.getTemporalStress() == 0.0 && field.getRewindsSinceChronophage() == 0,
                        "Opening a Rift must reset stress and rewind count");
                var spawnedMobs = level.getEntitiesOfClass(ChronophageEntity.class, spawnRift.getBoundingBox().inflate(6.0),
                        m -> spawnRift.getId().equals(m.getBoundFieldId()));
                check(!spawnedMobs.isEmpty(), "Opening a Rift must spawn a Chronophage");
                ChronophageEntity mob = spawnedMobs.getFirst();
                mobRef.set(mob);
                check(Math.abs(mob.getBbWidth() - 0.7f) < 0.05f, "Expected width ~0.7, got=" + mob.getBbWidth());
                check(Math.abs(mob.getBbHeight() - 2.9f) < 0.05f, "Expected height ~2.9, got=" + mob.getBbHeight());
                check(Math.abs(mob.getEyeHeight() - 2.55f) < 0.05f, "Expected eyeHeight ~2.55, got=" + mob.getEyeHeight());
                check(mob.getMaxHealth() == 80.0f, "Expected maxHealth 80.0, got=" + mob.getMaxHealth());
                check(anchorPos.equals(mob.getAnchor()), "Chronophage must bind to its origin Anchor");
                // Remove the temporary Rift so the remaining checks test direct Anchor binding behavior
                ChronoFieldManager.get(level).removeField(spawnRift.getId());
                mob.setBoundFieldId(field.getId());
                mob.snapTo(anchorPos.getX() + 1.5, anchorPos.getY(), anchorPos.getZ() + 0.5, 0.0f, 0.0f);

                // 5. Anchor lock while Chronophage is alive
                ChronoAnchorBlockEntity anchorBe = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
                check(!anchorBe.mayConfigure(player), "Anchor settings must be locked while bound Chronophage is alive");
                UpdateAnchorPayload lockedUpdate = new UpdateAnchorPayload(
                        anchorPos, TimeMode.STASIS, FieldShape.SPHERE, 10.0, 0.0,
                        ExemptionMode.LISTED_ONLY, 0, false, 60, 200, -1.0, false, 0, 2,
                        FieldVisibility.FULL, TargetFilterMode.ALL, List.of(),
                        0.0, 2.0, 60, net.minecraft.core.Vec3i.ZERO, UpdateAnchorPayload.Action.APPLY_SETTINGS);
                anchorBe.handleConfigUpdate(player, lockedUpdate);
                check(field.getMode() == TimeMode.DILATION && Math.abs(field.getRadius() - 3.0) < 0.01,
                        "handleConfigUpdate must be ignored while Chronophage is alive");
                // Multiplayer chain-link propagation must also respect the Chronophage lock
                ChronoFieldManager mgr = ChronoFieldManager.get(level);
                ChronoField dummyMaster = mgr.createSphereField("bt_chain_master", Vec3.atCenterOf(anchorPos.offset(30, 0, 0)), 4.0, TimeMode.STASIS, 0.0, true);
                field.setLinkedRedstoneFieldId(dummyMaster.getId());
                mgr.propagateChainModeAndStatus(dummyMaster);
                field.setLinkedRedstoneFieldId(null);
                mgr.removeField(dummyMaster.getId());
                check(field.getMode() == TimeMode.DILATION && Math.abs(field.getRadius() - 3.0) < 0.01,
                        "Chrono-Link propagation must not bypass Chronophage Anchor lock");

                // 6. Stasis freeze outside Anchor boundary (invulnerable + unlocks Anchor + re-locks when radius grows)
                double r = mob.getTetherRadius(field);
                check(Math.abs(r - 3.0) < 0.01, "Anchor tether radius must match actual field radius (3.0), got=" + r);
                mob.snapTo(anchorPos.getX() + 0.5 + r + 3.0, anchorPos.getY(), anchorPos.getZ() + 0.5, 0.0f, 0.0f);
            });
            context.waitTicks(5);
            server((level, player) -> {
                ChronophageEntity mob = mobRef.get();
                ChronoAnchorBlockEntity anchorBe = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
                ChronoField field = anchorBe.getOrCreateField(level);
                check(mob.isFrozenInStasis(), "Chronophage outside Anchor radius must freeze in Stasis");
                check(mob.getDeltaMovement().lengthSqr() < 1.0E-6, "Frozen Chronophage must have zero velocity");
                check(mob.getTarget() == null, "Frozen Chronophage must drop its target");
                check(!mob.hurtServer(level, level.damageSources().generic(), 10.0f),
                        "Frozen Chronophage must be invulnerable to normal damage");
                check(anchorBe.mayConfigure(player),
                        "Anchor must unlock when Chronophage is frozen outside its radius");

                // Expand Anchor radius to cover the frozen Chronophage -> must re-lock and unfreeze
                field.setSphereBounds(Vec3.atCenterOf(anchorPos), 8.0);
                ChronoFieldManager.get(level).reindexField(field);
                check(!anchorBe.mayConfigure(player),
                        "Anchor must re-lock when expanded radius covers the Chronophage");
            });
            context.waitTicks(3);
            server((level, player) -> {
                ChronophageEntity mob = mobRef.get();
                ChronoAnchorBlockEntity anchorBe = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
                ChronoField field = anchorBe.getOrCreateField(level);
                check(!mob.isFrozenInStasis(), "Chronophage covered by expanded Anchor radius must unfreeze");
                field.setSphereBounds(Vec3.atCenterOf(anchorPos), 3.0);
                ChronoFieldManager.get(level).reindexField(field);
                mob.snapTo(anchorPos.getX() + 1.5, anchorPos.getY(), anchorPos.getZ() + 0.5, 0.0f, 0.0f);
            });
            context.waitTicks(3);
            server((level, player) -> {
                ChronophageEntity mob = mobRef.get();
                check(!mob.isFrozenInStasis(), "Chronophage moved back inside Anchor radius must unfreeze");

                // 7. Wither-style targeting + Player priority + attack swing animation
                player.setGameMode(GameType.CREATIVE);
                Cow insideCow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
                insideCow.setPos(anchorPos.getX() + 2.5, anchorPos.getY(), anchorPos.getZ() + 0.5);
                level.addFreshEntity(insideCow);
                cowRef.set(insideCow);

                Cow outsideCow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
                outsideCow.setPos(anchorPos.getX() + 18.0, anchorPos.getY(), anchorPos.getZ() + 0.5);
                level.addFreshEntity(outsideCow);
                farCowRef.set(outsideCow);

                mob.doHurtTarget(level, insideCow);
                check(mob.isSwinging(), "Chronophage melee attack must trigger arm swing animation");
                // Restore cow inside the center of the 3.0m field so knockback/damage from the swing check
                // doesn't kill or evict it before verifying Wither-style target acquisition.
                insideCow.setHealth(insideCow.getMaxHealth());
                insideCow.setDeltaMovement(Vec3.ZERO);
                insideCow.snapTo(anchorPos.getX() + 0.5, anchorPos.getY(), anchorPos.getZ() + 0.5, 0.0f, 0.0f);
                insideCow.setNoAi(true);
                mob.setTarget(outsideCow);
            });
            context.waitTicks(20);
            server((level, player) -> {
                ChronophageEntity mob = mobRef.get();
                Cow insideCow = cowRef.get();
                Cow outsideCow = farCowRef.get();
                check(mob.getTarget() != outsideCow, "Chronophage must drop targets outside its tether radius");
                check(mob.getTarget() == insideCow,
                        "Chronophage must target living mobs inside its Anchor radius like a Wither! got=" + mob.getTarget()
                                + " cowAlive=" + insideCow.isAlive() + " cowPos=" + insideCow.position()
                                + " mobPos=" + mob.position() + " mobFrozen=" + mob.isFrozenInStasis());

                // Switch player to Survival inside the radius -> must switch priority to Player!
                player.setGameMode(GameType.SURVIVAL);
                player.setHealth(player.getMaxHealth());
                player.teleportTo(anchorPos.getX() - 2.0, anchorPos.getY(), anchorPos.getZ() + 0.5);
            });
            context.waitTicks(15);
            server((level, player) -> {
                ChronophageEntity mob = mobRef.get();
                check(mob.getTarget() == player,
                        "Chronophage must switch from mob to survival Player inside its Anchor radius! got=" + mob.getTarget());

                // 8. Relay Flux drain: remove adjacent capacitor and pause anchor consumption so 100% of drain is Chronophage via Flux Relay
                player.setGameMode(GameType.CREATIVE);
                if (cowRef.get() != null) cowRef.get().discard();
                if (farCowRef.get() != null) farCowRef.get().discard();
                cowRef.set(null);
                farCowRef.set(null);
                mob.setTarget(null);

                // Keep Anchor operational at 1.0x (0 flux cost) so Chronophage stays active while 100% of drain is Chronophage via Flux Relay
                ChronoField relayTestField = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
                relayTestField.setMode(TimeMode.DILATION);
                relayTestField.setConfiguredTimeScale(1.0);
                relayTestField.setActive(true);
                level.setBlock(adjCapPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(relayPos, ModRegistry.FLUX_RELAY_BLOCK.defaultBlockState(), 3);
                level.setBlock(farCapPos, ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
                TemporalCapacitorBlockEntity farCap = (TemporalCapacitorBlockEntity) level.getBlockEntity(farCapPos);
                farCap.addFlux(5000.0);
                relayFluxBefore.set(farCap.getStoredFlux());
                mob.snapTo(anchorPos.getX() + 1.5, anchorPos.getY(), anchorPos.getZ() + 0.5, 0.0f, 0.0f);
            });
            context.waitTicks(45);
            server((level, player) -> {
                TemporalCapacitorBlockEntity farCap = (TemporalCapacitorBlockEntity) level.getBlockEntity(farCapPos);
                double passiveGen = 45.0 * ChronoFieldConfig.get().capacitorPassiveChargePerTick;
                double drained = (relayFluxBefore.get() + passiveGen) - farCap.getStoredFlux();
                check(drained >= ChronophageEntity.FLUX_PER_SECOND,
                        "Chronophage must drain Flux from wirelessly relayed Capacitor! drained=" + drained);

                // Kill/discard Anchor Chronophage -> Anchor must unlock!
                ChronoAnchorBlockEntity anchorBe = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
                mobRef.get().discard();
                mobRef.set(null);
                check(anchorBe.mayConfigure(player), "Anchor settings must unlock after Chronophage is removed");

                // 9. Rift inside Anchor + override + Rift Chronophage stasis freeze + restoration on Rift close
                ChronoField anchorField = anchorBe.getOrCreateField(level);
                anchorField.setActive(true);
                anchorField.setSphereBounds(Vec3.atCenterOf(anchorPos), 10.0);
                ChronoField rift = TemporalRiftSpawner.openRift(level, anchorField.getCenter(), 6.0, 400, anchorField);
                check(rift.getCenter().distanceTo(anchorField.getCenter()) < 0.01, "Rift must spawn centered inside its Anchor");
                check(anchorField.isSuppressedByRift(), "Anchor must be suppressed while Rift is active on it");
                check(!anchorField.isOperational(), "Suppressed Anchor must not be operational");
                var syncPayload = FieldSyncPayload.fromField(level, anchorField, false, 0, 1);
                check(!syncPayload.active(), "FieldSyncPayload must hide suppressed Anchor boundary from client");
                check(syncPayload.isAnchorField(), "FieldSyncPayload must mark Anchor field");
                check(syncPayload.suppressedByRift(), "FieldSyncPayload must mark Anchor suppressedByRift");
                check(syncPayload.riftBlockedReason() == TemporalRiftSpawner.REASON_RIFT_ACTIVE,
                        "FieldSyncPayload must report REASON_RIFT_ACTIVE when suppressed");
                check(!anchorBe.mayConfigure(player), "Anchor settings must be locked while Rift overrides it");
                riftIdRef.set(rift.getId());

                var riftMobs = level.getEntitiesOfClass(ChronophageEntity.class, rift.getBoundingBox().inflate(6.0),
                        m -> rift.getId().equals(m.getBoundFieldId()));
                check(!riftMobs.isEmpty(), "Rift must spawn a Chronophage bound to the Rift");
                ChronophageEntity riftMob = riftMobs.getFirst();
                check(anchorPos.equals(riftMob.getAnchor()), "Rift Chronophage must stay bound to its origin Anchor for Flux drain");
                mobRef.set(riftMob);
                riftMob.snapTo(rift.getCenter().x + rift.getRadius() + 4.0, anchorPos.getY(), rift.getCenter().z, 0.0f, 0.0f);
            });
            context.waitTicks(4);
            server((level, player) -> {
                ChronophageEntity riftMob = mobRef.get();
                check(riftMob.isFrozenInStasis(), "Rift Chronophage outside Rift radius must freeze in Stasis");
                String riftId = riftIdRef.get();
                riftMob.discard();
                mobRef.set(null);
                ChronoFieldManager.get(level).removeField(riftId);
                riftIdRef.set(null);
                ChronoAnchorBlockEntity anchorBe = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
                ChronoField anchorField = anchorBe.getOrCreateField(level);
                check(!anchorField.isSuppressedByRift(), "Closing Rift must restore Anchor suppression state");
                check(anchorBe.mayConfigure(player), "Anchor must be configurable again after Rift and Chronophage are gone");
            });
        } finally {
            server((level, player) -> {
                player.setGameMode(GameType.SURVIVAL);
                if (mobRef.get() != null) mobRef.get().discard();
                if (cowRef.get() != null) cowRef.get().discard();
                if (farCowRef.get() != null) farCowRef.get().discard();
                if (riftIdRef.get() != null) {
                    ChronoFieldManager.get(level).removeField(riftIdRef.get());
                    riftIdRef.set(null);
                }
                if (level.getBlockEntity(anchorPos) instanceof ChronoAnchorBlockEntity anchor && anchor.getFieldId() != null) {
                    ChronoFieldManager.get(level).removeField(anchor.getFieldId());
                }
                level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(adjCapPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(relayPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(farCapPos, Blocks.AIR.defaultBlockState(), 3);
            });
        }
    }
}
