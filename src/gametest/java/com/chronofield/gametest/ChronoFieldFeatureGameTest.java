package com.chronofield.gametest;

import com.chronofield.ChronoFieldMod;
import com.chronofield.block.ChronoRecorderBlock;
import com.chronofield.block.RestorationSealBlockEntity;
import com.chronofield.block.TemporalSensorBlock;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.HourglassBubbles;
import com.chronofield.item.AgingWandItem;
import com.chronofield.loop.WorkerExecutor;
import com.chronofield.registry.ModRegistry;
import com.chronofield.watch.BlockHistoryLog;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * The seven newer features, each used the way a player would, plus the edge cases found while fixing them.
 */
@SuppressWarnings("UnstableApiUsage")
public class ChronoFieldFeatureGameTest implements FabricClientGameTest {
    private final List<String> failures = new ArrayList<>();
    private final String testFilter = System.getProperty("chronofield.testFilter", "").trim().toLowerCase(java.util.Locale.ROOT);
    private ClientGameTestContext context;
    private TestSingleplayerContext sp;
    private BlockPos origin;
    private int arenas;

    private interface Scenario {
        void run() throws Exception;
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        this.context = context;
        TestWorldSave save;
        AtomicReference<BlockPos> sealAt = new AtomicReference<>();
        AtomicReference<BlockPos> recorderAt = new AtomicReference<>();
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            this.sp = world;
            context.waitTicks(30);
            server((level, player) -> origin = player.blockPosition().offset(-200, 0, 200));

            scenario("hourglass slows the world around its user", this::hourglassSlows);
            scenario("hourglass bubble follows and then ends", this::hourglassFollowsAndEnds);
            scenario("hourglass ends when its user dies", this::hourglassEndsOnDeath);
            scenario("hourglass bubbles survive many orb bubbles", this::hourglassSurvivesOrbs);
            scenario("right-clicking the hourglass starts it", this::hourglassRealClick);

            scenario("aging wand grows crops", this::wandGrowsCrops);
            scenario("aging wand turns time back for blocks", this::wandTurnsBack);
            scenario("aging wand grows and shrinks animals", this::wandAnimals);
            scenario("aging wand leaves containers and anchors alone", this::wandSparesContainers);

            scenario("restoration seal rebuilds an explosion without drops", this::sealRebuilds);
            scenario("restoration seal waits for whoever stands in the way", this::sealWaitsForPlayer);
            scenario("restoration seal gives blocks back when broken mid-repair", this::sealBrokenMidRepair);
            scenario("wind charges near a seal do not delete blocks", this::sealIgnoresWindCharge);
            scenario("seal keeps its work over a restart", c -> sealAt.set(sealBeforeRestart()));

            scenario("chrono recorder records and plays a signal", this::recorderPlays);
            scenario("chrono recorder plays twice as fast in a 2x field", this::recorderFollowsTime);
            scenario("recorder keeps its tape over a restart", c -> recorderAt.set(recorderBeforeRestart()));

            scenario("temporal sensor reads the flow of time", this::sensorReads);

            scenario("chrono arrow freezes what it hits", this::arrowFreezesMob);
            scenario("chrono arrow opens a bubble where it lands", this::arrowOpensBubble);
            scenario("regression: a chrono arrow an enderman dodges freezes nothing", this::arrowDodged);
            scenario("a bow shoots chrono arrows", this::bowShootsChronoArrows);
            scenario("worker arrows never hurt players", this::echoArrowSparesPlayer);

            scenario("chrono lens remembers breaking, placing and explosions", this::lensHistory);
            scenario("visual: anchor screen tabs and the new blocks", this::visualCheck);
            scenario("real clicks: wand, lens and recorder", this::realClicks);
            scenario("soak: ten seconds of chaos leaves nothing broken", this::soak);

            scenario("regression: observer pulse in a 2x field", this::observerInFastField);
            scenario("regression: repeater line timing in dilation", this::repeaterLineTiming);
            scenario("regression: dispensers shoot chrono arrows and throw orbs", this::dispensers);
            scenario("regression: a rewind and a seal never give a block back twice", this::sealAndRewind);
            scenario("regression: a seal hands back a block whose spot was built over", this::sealSpotBuiltOver);
            scenario("regression: an exempt rider's horse is not frozen", this::exemptRider);
            scenario("regression: sneak-feeding a capacitor feeds a whole stack", this::capacitorBulkFeed);
            scenario("watchtowers: frozen stasis, angled arrows, jockeys, rotation, exploit guard, and loot", this::watchtowers);
            save = world.getWorldSave();
        }
        try (TestSingleplayerContext world = save.open()) {
            this.sp = world;
            context.waitTicks(20);
            scenario("seal finishes its work after a restart", c -> sealAfterRestart(sealAt.get()));
            scenario("recorder plays its tape after a restart", c -> recorderAfterRestart(recorderAt.get()));
        }
        if (testFilter.isEmpty() || testFilter.contains("watchtower") || testFilter.contains("locate")) {
            try (TestSingleplayerContext overworld = context.worldBuilder()
                    .adjustSettings(s -> {
                        s.setGenerateStructures(true);
                        for (var entry : s.getNormalPresetList()) {
                            if (entry.preset() != null && entry.preset().is(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL)) {
                                s.setWorldType(entry);
                                break;
                            }
                        }
                    }).create()) {
                this.sp = overworld;
                context.waitTicks(20);
                scenario("locate watchtower in normal overworld", this::locateWatchtowerInOverworld);
            }
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("ChronoFieldFeatureGameTest FAILED:\n - " + String.join("\n - ", failures));
        }
        ChronoFieldMod.LOGGER.info("[FeatureTest] ALL SCENARIOS PASSED");
    }

    // ---- Framework ----

    private interface Body {
        void run(Object unused) throws Exception;
    }

    private void scenario(String name, Scenario body) {
        scenario(name, c -> body.run());
    }

    private void scenario(String name, Body body) {
        if (!testFilter.isEmpty() && !name.toLowerCase(java.util.Locale.ROOT).contains(testFilter)) return;
        try {
            body.run(null);
            ChronoFieldMod.LOGGER.info("[FeatureTest] PASS {}", name);
        } catch (Throwable t) {
            failures.add(name + ": " + t.getMessage());
            ChronoFieldMod.LOGGER.error("[FeatureTest] FAIL {}", name, t);
        }
    }

    private void server(BiConsumer<ServerLevel, ServerPlayer> action) {
        sp.getServer().runOnServer(server -> {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            action.accept(player.level(), player);
        });
    }

    private <T> T compute(java.util.function.BiFunction<ServerLevel, ServerPlayer, T> action) {
        return sp.getServer().computeOnServer(server -> {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            return action.apply(player.level(), player);
        });
    }

    /** A fresh stone floor with air above; the player stands south of it in survival. */
    private BlockPos arena() {
        int index = arenas++;
        BlockPos c = origin.offset((index % 6) * 32, 0, (index / 6) * 32);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 10.5);
        });
        context.waitTicks(10);
        server((level, player) -> {
            for (int dx = -12; dx <= 12; dx++) {
                for (int dz = -12; dz <= 12; dz++) {
                    level.setBlock(c.offset(dx, -1, dz), Blocks.STONE.defaultBlockState(), 3);
                    for (int dy = 0; dy <= 8; dy++) {
                        level.setBlock(c.offset(dx, dy, dz), Blocks.AIR.defaultBlockState(), 3);
                    }
                }
            }
            level.getEntitiesOfClass(Entity.class, new AABB(c).inflate(14.0), e -> !(e instanceof ServerPlayer))
                    .forEach(Entity::discard);
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().clearContent();
            clearCooldown(player, ModRegistry.HOURGLASS_ITEM.getDefaultInstance());
            player.setHealth(20.0f);
            player.getFoodData().setFoodLevel(20);
            player.setDeltaMovement(Vec3.ZERO);
        });
        context.waitTicks(3);
        return c;
    }

    private static void clearCooldown(ServerPlayer player, ItemStack stack) {
        player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(stack));
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static ChronoField hourglassField(ServerLevel level) {
        for (ChronoField f : ChronoFieldManager.get(level).getAllFields()) {
            if (f.getId().startsWith(ChronoFieldManager.HOURGLASS_PREFIX)) return f;
        }
        return null;
    }

    private static int items(ServerLevel level, BlockPos c, double range) {
        return level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(range)).stream()
                .mapToInt(e -> e.getItem().getCount()).sum();
    }

    private static BlockHitResult hitTop(BlockPos pos) {
        return new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0.5, 0), Direction.UP, pos, false);
    }

    // ---- Hourglass ----

    private void hourglassSlows() {
        BlockPos c = arena();
        AtomicReference<Arrow> inside = new AtomicReference<>();
        AtomicReference<Arrow> outside = new AtomicReference<>();
        server((level, player) -> {
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModRegistry.HOURGLASS_ITEM));
            check(player.getMainHandItem().use(level, player, InteractionHand.MAIN_HAND).consumesAction(), "the hourglass refused");
            check(hourglassField(level) != null, "no bubble opened");
            check(player.getCooldowns().isOnCooldown(player.getMainHandItem()), "no cooldown in survival");
            check(!player.getMainHandItem().use(level, player, InteractionHand.MAIN_HAND).consumesAction(), "a second bubble opened");
        });
        context.waitTicks(2);
        server((level, player) -> {
            for (int i = 0; i < 2; i++) {
                Arrow arrow = EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND);
                double z = i == 0 ? c.getZ() + 0.5 : c.getZ() + 0.5;
                double x = i == 0 ? c.getX() + 2.5 : c.getX() + 11.5;
                arrow.setPos(x, c.getY() + 4.0, z);
                arrow.setNoGravity(true);
                arrow.setDeltaMovement(0.0, 0.0, 0.4);
                level.addFreshEntity(arrow);
                (i == 0 ? inside : outside).set(arrow);
            }
        });
        double[] start = compute((level, player) -> new double[]{inside.get().getZ(), outside.get().getZ()});
        context.waitTicks(8);
        server((level, player) -> {
            double slow = inside.get().getZ() - start[0];
            double fast = outside.get().getZ() - start[1];
            check(fast > 2.5, "the arrow outside did not move normally: " + fast);
            check(slow < fast * 0.5 && slow > 0.1, "the arrow inside was not slowed: " + slow + " vs " + fast);
            check(Math.abs(player.getDeltaMovement().horizontalDistance()) < 1.0, "player moved oddly");
            inside.get().discard();
            outside.get().discard();
        });
    }

    private void hourglassFollowsAndEnds() {
        BlockPos c = arena();
        server((level, player) -> {
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModRegistry.HOURGLASS_ITEM));
            clearCooldown(player, player.getMainHandItem());
            HourglassBubbles.stop(level.getServer(), player.getUUID());
            check(player.getMainHandItem().use(level, player, InteractionHand.MAIN_HAND).consumesAction(), "refused");
            player.teleportTo(c.getX() + 6.5, c.getY(), c.getZ() + 3.5);
        });
        context.waitTicks(3);
        server((level, player) -> {
            ChronoField field = hourglassField(level);
            check(field != null, "bubble missing");
            check(field.getCenter().distanceTo(player.position()) < 1.5, "the bubble did not follow: " + field.getCenter() + " vs " + player.position());
            check(field.isPlayerExempt(player), "user is not exempt");
        });
        context.waitTicks(ChronoFieldConfig.get().hourglassDurationTicks + 5);
        server((level, player) -> {
            check(hourglassField(level) == null, "the bubble outlived its time");
            check(!HourglassBubbles.isActive(player.getUUID()), "still marked active");
        });
    }

    private void hourglassEndsOnDeath() {
        BlockPos c = arena();
        server((level, player) -> {
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModRegistry.HOURGLASS_ITEM));
            clearCooldown(player, player.getMainHandItem());
            check(player.getMainHandItem().use(level, player, InteractionHand.MAIN_HAND).consumesAction(), "refused");
            player.kill(level);
        });
        context.waitTicks(3);
        server((level, player) -> {
            check(hourglassField(level) == null, "the bubble survived its user's death");
            check(!HourglassBubbles.isActive(player.getUUID()), "still marked active after death");
        });
        server((level, player) -> player.connection.handleClientCommand(
                new net.minecraft.network.protocol.game.ServerboundClientCommandPacket(
                        net.minecraft.network.protocol.game.ServerboundClientCommandPacket.Action.PERFORM_RESPAWN)));
        context.waitTicks(20);
        context.runOnClient(client -> {
            if (client.gui.screen() instanceof net.minecraft.client.gui.screens.DeathScreen) client.gui.setScreen(null);
        });
        context.waitTicks(5);
        server((level, player) -> check(player.isAlive(), "the player did not respawn"));
    }

    private void hourglassSurvivesOrbs() {
        BlockPos c = arena();
        server((level, player) -> {
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModRegistry.HOURGLASS_ITEM));
            clearCooldown(player, player.getMainHandItem());
            check(player.getMainHandItem().use(level, player, InteractionHand.MAIN_HAND).consumesAction(), "refused");
            for (int i = 0; i < 12; i++) {
                ChronoFieldManager.get(level).createTemporarySphereField(Vec3.atCenterOf(c.offset(i - 6, 2, 6)),
                        1.0, TimeMode.STASIS, 0.0, 200, null);
            }
            check(hourglassField(level) != null, "orb bubbles pushed the hourglass out");
            HourglassBubbles.stop(level.getServer(), player.getUUID());
            for (ChronoField f : List.copyOf(ChronoFieldManager.get(level).getAllFields())) {
                if (f.isTemporary()) ChronoFieldManager.get(level).removeField(f.getId());
            }
        });
    }

    private void hourglassRealClick() {
        BlockPos c = arena();
        server((level, player) -> {
            player.getInventory().setSelectedSlot(0);
            player.getInventory().setItem(0, new ItemStack(ModRegistry.HOURGLASS_ITEM));
            clearCooldown(player, player.getInventory().getItem(0));
            player.teleportTo(level, c.getX() + 0.5, c.getY(), c.getZ() + 0.5, java.util.Set.of(), 0.0f, -60.0f, true);
        });
        context.waitTicks(5);
        context.getInput().holdKeyFor(options -> options.keyUse, 2);
        context.waitTicks(4);
        context.takeScreenshot("feature_hourglass");
        server((level, player) -> {
            check(hourglassField(level) != null, "the click opened no bubble");
            HourglassBubbles.stop(level.getServer(), player.getUUID());
        });
        context.waitTicks(3);
        check(context.computeOnClient(client -> com.chronofield.client.ClientFieldCache.getFields().stream()
                .noneMatch(f -> f.id.startsWith(ChronoFieldManager.HOURGLASS_PREFIX))), "the client still shows the bubble");
    }

    // ---- Aging Wand ----

    private ItemStack wand(ServerPlayer player) {
        ItemStack wand = new ItemStack(ModRegistry.AGING_WAND_ITEM);
        player.setItemInHand(InteractionHand.MAIN_HAND, wand);
        return wand;
    }

    private static boolean useWand(ServerLevel level, ServerPlayer player, BlockPos pos, boolean sneak) {
        player.setShiftKeyDown(sneak);
        clearCooldown(player, player.getMainHandItem());
        boolean used = player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hitTop(pos))).consumesAction();
        player.setShiftKeyDown(false);
        return used;
    }

    private void wandGrowsCrops() {
        BlockPos c = arena();
        server((level, player) -> {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    level.setBlock(c.offset(dx, -1, dz), Blocks.FARMLAND.defaultBlockState().setValue(FarmlandBlock.MOISTURE, 7), 3);
                    level.setBlock(c.offset(dx, 0, dz), Blocks.WHEAT.defaultBlockState(), 3);
                }
            }
            level.setBlock(c.offset(2, -1, 0), Blocks.WATER.defaultBlockState(), 3);
            ItemStack wand = wand(player);
            check(useWand(level, player, c, false), "the wand refused a crop");
            int age = level.getBlockState(c).getValue(CropBlock.AGE);
            check(age >= 2, "the wheat barely grew: age " + age);
            check(wand.getDamageValue() == 1, "no durability spent: " + wand.getDamageValue());
            check(!useWand(level, player, c.offset(0, -1, 5), false), "the wand aged plain stone");
            check(wand.getDamageValue() == 1, "durability spent on nothing");
        });
    }

    private void wandTurnsBack() {
        BlockPos c = arena();
        server((level, player) -> {
            wand(player);
            BlockState anvil = Blocks.DAMAGED_ANVIL.defaultBlockState().setValue(net.minecraft.world.level.block.AnvilBlock.FACING, Direction.EAST);
            level.setBlock(c, Blocks.CRACKED_STONE_BRICKS.defaultBlockState(), 3);
            level.setBlock(c.east(2), anvil, 3);
            level.setBlock(c.west(2), Blocks.COPPER_BLOCK.weathering().oxidized().defaultBlockState(), 3);
            level.setBlock(c.north(2), Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 5), 3);
            level.setBlock(c.north(2).below(), Blocks.FARMLAND.defaultBlockState(), 3);
            check(useWand(level, player, c, true), "refused cracked bricks");
            check(level.getBlockState(c).is(Blocks.STONE_BRICKS), "bricks: " + level.getBlockState(c));
            check(useWand(level, player, c.east(2), true), "refused the anvil");
            BlockState mended = level.getBlockState(c.east(2));
            check(mended.is(Blocks.CHIPPED_ANVIL) && mended.getValue(net.minecraft.world.level.block.AnvilBlock.FACING) == Direction.EAST,
                    "anvil: " + mended);
            check(useWand(level, player, c.west(2), true), "refused copper");
            check(level.getBlockState(c.west(2)).is(Blocks.COPPER_BLOCK.weathering().weathered()), "copper: " + level.getBlockState(c.west(2)));
            check(useWand(level, player, c.north(2), true), "refused wheat");
            check(level.getBlockState(c.north(2)).getValue(CropBlock.AGE) == 4, "wheat: " + level.getBlockState(c.north(2)));
            check(!useWand(level, player, c.south(3).below(), true), "turned plain stone back");
            check(items(level, c, 6) == 0, "turning back dropped items");
        });
    }

    private void wandAnimals() {
        BlockPos c = arena();
        server((level, player) -> {
            ItemStack wand = wand(player);
            Cow calf = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
            calf.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            calf.setAge(-24000);
            level.addFreshEntity(calf);
            check(wand.interactLivingEntity(player, calf, InteractionHand.MAIN_HAND).consumesAction(), "refused the calf");
            check(!calf.isBaby(), "the calf did not grow up");
            player.setShiftKeyDown(true);
            clearCooldown(player, wand);
            check(wand.interactLivingEntity(player, calf, InteractionHand.MAIN_HAND).consumesAction(), "refused the cow");
            check(calf.isBaby(), "the cow did not become a calf");
            clearCooldown(player, wand);
            check(!wand.interactLivingEntity(player, calf, InteractionHand.MAIN_HAND).consumesAction(), "a calf was made younger still");
            player.setShiftKeyDown(false);
            check(wand.getDamageValue() == 2, "durability: " + wand.getDamageValue());
            calf.discard();
        });
    }

    private void wandSparesContainers() {
        BlockPos c = arena();
        server((level, player) -> {
            wand(player);
            level.setBlock(c, Blocks.CHEST.defaultBlockState(), 3);
            ((Container) level.getBlockEntity(c)).setItem(0, new ItemStack(Items.DIAMOND));
            level.setBlock(c.east(2), ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            check(!useWand(level, player, c, false) && !useWand(level, player, c, true), "the wand worked on a chest");
            check(!useWand(level, player, c.east(2), true), "the wand worked on an anchor");
            check(((Container) level.getBlockEntity(c)).getItem(0).is(Items.DIAMOND), "the chest lost its diamond");
            level.setBlock(c, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(c.east(2), Blocks.AIR.defaultBlockState(), 3);
            ChronoFieldManager.get(level).removeField(com.chronofield.block.ChronoAnchorBlockEntity.defaultFieldId(c.east(2)));
        });
    }

    // ---- Restoration Seal ----

    /** A little stone house with a chest of diamonds and a torch on its wall. */
    private void buildHouse(ServerLevel level, BlockPos c) {
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = 0; dy <= 2; dy++) {
                    boolean wall = Math.abs(dx) == 2 || Math.abs(dz) == 2 || dy == 2;
                    if (wall) level.setBlock(c.offset(dx, dy, dz), Blocks.COBBLESTONE.defaultBlockState(), 3);
                }
            }
        }
        level.setBlock(c.offset(-1, 0, -1), Blocks.CHEST.defaultBlockState(), 3);
        ((Container) level.getBlockEntity(c.offset(-1, 0, -1))).setItem(0, new ItemStack(Items.DIAMOND, 5));
        level.setBlock(c.offset(0, 1, -3), Blocks.WALL_TORCH.defaultBlockState().setValue(WallTorchBlock.FACING, Direction.NORTH), 3);
    }

    private static int count(ServerLevel level, BlockPos c, Block block, int r) {
        int n = 0;
        for (BlockPos p : BlockPos.betweenClosed(c.offset(-r, 0, -r), c.offset(r, r, r))) {
            if (level.getBlockState(p).is(block)) n++;
        }
        return n;
    }

    private void sealRebuilds() {
        BlockPos c = arena();
        int[] before = new int[1];
        server((level, player) -> {
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 11.5);
            buildHouse(level, c);
            level.setBlock(c.below(2), ModRegistry.RESTORATION_SEAL_BLOCK.defaultBlockState(), 3);
            before[0] = count(level, c, Blocks.COBBLESTONE, 3);
            level.explode(null, c.getX() + 0.5, c.getY() + 1.0, c.getZ() + 0.5, 5.0f, Level.ExplosionInteraction.TNT);
        });
        context.waitTicks(2);
        server((level, player) -> {
            int left = count(level, c, Blocks.COBBLESTONE, 3);
            check(left < before[0] - 10, "precondition: the explosion took too little (" + left + "/" + before[0] + ")");
            check(items(level, c, 10) == 0, "the explosion dropped items near the seal: " + items(level, c, 10));
            var chest = (Container) level.getBlockEntity(c.offset(-1, 0, -1));
            check(chest != null && chest.getItem(0).getCount() == 5, "the chest was not spared");
            var seal = (RestorationSealBlockEntity) level.getBlockEntity(c.below(2));
            check(seal.pendingCount() > 10, "the seal kept " + seal.pendingCount());
        });
        context.waitTicks(ChronoFieldConfig.get().restorationSealDelayTicks + 60);
        server((level, player) -> {
            check(count(level, c, Blocks.COBBLESTONE, 3) == before[0],
                    "rebuilt " + count(level, c, Blocks.COBBLESTONE, 3) + " of " + before[0]);
            check(level.getBlockState(c.offset(0, 1, -3)).is(Blocks.WALL_TORCH), "the torch is gone");
            check(items(level, c, 10) == 0, "rebuilding dropped items: " + items(level, c, 10));
            check(((RestorationSealBlockEntity) level.getBlockEntity(c.below(2))).pendingCount() == 0, "work left");
        });
    }

    private void sealWaitsForPlayer() {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(c.above(), Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(c.offset(4, 0, 0), ModRegistry.RESTORATION_SEAL_BLOCK.defaultBlockState(), 3);
            player.setGameMode(GameType.CREATIVE);
            level.explode(null, c.getX() + 0.5, c.getY() + 0.5, c.getZ() + 0.5, 2.0f, Level.ExplosionInteraction.TNT);
        });
        context.waitTicks(2);
        server((level, player) -> {
            check(level.getBlockState(c).isAir(), "precondition: the block was not blown up");
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
        });
        context.waitTicks(ChronoFieldConfig.get().restorationSealDelayTicks + 20);
        server((level, player) -> {
            check(level.noCollision(player, player.getBoundingBox().deflate(0.01)), "a block was rebuilt inside the player");
            check(!level.getBlockState(c).is(Blocks.STONE) || !level.getBlockState(c.above()).is(Blocks.STONE),
                    "precondition: everything was rebuilt although the player stands there");
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 6.5);
        });
        context.waitTicks(10);
        server((level, player) -> {
            check(level.getBlockState(c).is(Blocks.STONE) && level.getBlockState(c.above()).is(Blocks.STONE),
                    "not rebuilt after the player left");
            player.setGameMode(GameType.SURVIVAL);
        });
    }

    private void sealBrokenMidRepair() {
        BlockPos c = arena();
        BlockPos sealPos = c.offset(5, 0, 0);
        server((level, player) -> {
            for (int dx = -1; dx <= 1; dx++) level.setBlock(c.offset(dx, 0, 0), Blocks.OAK_PLANKS.defaultBlockState(), 3);
            level.setBlock(sealPos, ModRegistry.RESTORATION_SEAL_BLOCK.defaultBlockState(), 3);
            level.explode(null, c.getX() + 0.5, c.getY() + 0.5, c.getZ() + 0.5, 3.0f, Level.ExplosionInteraction.TNT);
        });
        context.waitTicks(2);
        server((level, player) -> {
            check(count(level, c, Blocks.OAK_PLANKS, 2) < 3, "precondition: no planks were blown up");
            level.destroyBlock(sealPos, true);
        });
        context.waitTicks(2);
        server((level, player) -> {
            check(count(level, c, Blocks.OAK_PLANKS, 2) == 3, "the planks were lost with the seal");
            check(level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(8), e -> e.getItem().is(Items.OAK_PLANKS)).isEmpty(),
                    "planks were both put back and dropped");
        });
    }

    private void sealIgnoresWindCharge() {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(c.offset(0, 0, 1), Blocks.OAK_BUTTON.defaultBlockState(), 3);
            level.setBlock(c.offset(4, 0, 0), ModRegistry.RESTORATION_SEAL_BLOCK.defaultBlockState(), 3);
            level.explode(null, c.getX() + 0.5, c.getY() + 1.5, c.getZ() + 0.5, 3.0f, Level.ExplosionInteraction.TRIGGER);
        });
        context.waitTicks(2);
        server((level, player) -> {
            check(level.getBlockState(c).is(Blocks.STONE), "a wind charge removed a block near the seal");
            check(((RestorationSealBlockEntity) level.getBlockEntity(c.offset(4, 0, 0))).pendingCount() == 0, "the seal took work");
        });
    }

    private BlockPos sealBeforeRestart() {
        BlockPos c = arena();
        server((level, player) -> {
            for (int dx = -1; dx <= 1; dx++) level.setBlock(c.offset(dx, 0, 0), Blocks.BRICKS.defaultBlockState(), 3);
            level.setBlock(c.offset(5, 0, 0), ModRegistry.RESTORATION_SEAL_BLOCK.defaultBlockState(), 3);
            level.explode(null, c.getX() + 0.5, c.getY() + 0.5, c.getZ() + 0.5, 3.0f, Level.ExplosionInteraction.TNT);
            check(((RestorationSealBlockEntity) level.getBlockEntity(c.offset(5, 0, 0))).pendingCount() > 0, "nothing kept");
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 8.5);
        });
        return c;
    }

    private void sealAfterRestart(BlockPos c) {
        check(c != null, "no seal from before the restart");
        context.waitTicks(ChronoFieldConfig.get().restorationSealDelayTicks + 40);
        server((level, player) -> check(count(level, c, Blocks.BRICKS, 2) == 3,
                "the seal forgot its work: " + count(level, c, Blocks.BRICKS, 2) + " bricks"));
    }

    // ---- Chrono Recorder ----

    /** Recorder facing north: input from the north (z-1), output to the south (z+1) into a lamp. */
    private BlockPos placeRecorder(ServerLevel level, BlockPos at) {
        level.setBlock(at, ModRegistry.CHRONO_RECORDER_BLOCK.defaultBlockState().setValue(ChronoRecorderBlock.FACING, Direction.NORTH), 3);
        level.setBlock(at.south(), Blocks.REDSTONE_LAMP.defaultBlockState(), 3);
        return at;
    }

    private static void click(ServerLevel level, ServerPlayer player, BlockPos pos, boolean sneak) {
        player.setShiftKeyDown(sneak);
        level.getBlockState(pos).useWithoutItem(level, player, hitTop(pos));
        player.setShiftKeyDown(false);
    }

    private void recordPattern(BlockPos rec) {
        server((level, player) -> click(level, player, rec, false));
        for (int i = 0; i < 2; i++) {
            server((level, player) -> level.setBlock(rec.north(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3));
            context.waitTicks(10);
            server((level, player) -> level.setBlock(rec.north(), Blocks.AIR.defaultBlockState(), 3));
            context.waitTicks(10);
        }
        server((level, player) -> {
            check(level.getBlockState(rec).getValue(ChronoRecorderBlock.MODE) == ChronoRecorderBlock.RECORDING, "not recording");
            click(level, player, rec, false);
            check(level.getBlockState(rec).getValue(ChronoRecorderBlock.MODE) == ChronoRecorderBlock.PLAYING, "not playing");
        });
    }

    private int[] watchLamp(BlockPos rec, int ticks) {
        int[] litTicks = new int[2];
        for (int t = 0; t < ticks; t++) {
            context.waitTicks(1);
            boolean lit = compute((level, player) -> level.getBlockState(rec.south()).getValue(RedstoneLampBlock.LIT));
            litTicks[lit ? 1 : 0]++;
        }
        return litTicks;
    }

    private void recorderPlays() {
        BlockPos c = arena();
        BlockPos rec = c;
        server((level, player) -> placeRecorder(level, rec));
        recordPattern(rec);
        int[] lamp = watchLamp(rec, 40);
        check(lamp[1] >= 10 && lamp[0] >= 6, "the lamp did not follow the tape: lit " + lamp[1] + ", dark " + lamp[0]);
        server((level, player) -> {
            click(level, player, rec, false);
            check(level.getBlockState(rec).getValue(ChronoRecorderBlock.MODE) == ChronoRecorderBlock.IDLE, "did not stop");
        });
        context.waitTicks(6);
        server((level, player) -> {
            check(!level.getBlockState(rec.south()).getValue(RedstoneLampBlock.LIT), "the lamp stayed lit after stopping");
            check(level.getBlockState(rec).getValue(ChronoRecorderBlock.POWER) == 0, "power left on");
            click(level, player, rec, true);
            check(level.getBlockState(rec).getValue(ChronoRecorderBlock.MODE) == ChronoRecorderBlock.PLAYING, "replay refused");
            click(level, player, rec, false);
            level.setBlock(rec, Blocks.AIR.defaultBlockState(), 3);
        });
        context.waitTicks(4);
        server((level, player) -> check(!level.getBlockState(rec.south()).getValue(RedstoneLampBlock.LIT), "lamp lit after removal"));
    }

    private void recorderFollowsTime() {
        BlockPos c = arena();
        BlockPos rec = c;
        server((level, player) -> placeRecorder(level, rec));
        recordPattern(rec);
        AtomicInteger toggles = new AtomicInteger();
        server((level, player) -> ChronoFieldManager.get(level).createSphereField("ft_fast", Vec3.atCenterOf(rec), 4.0, TimeMode.DILATION, 2.0, true)
                .setExemptionMode(ExemptionMode.ALL_PLAYERS));
        context.waitTicks(2);
        boolean last = compute((level, player) -> level.getBlockState(rec).getValue(ChronoRecorderBlock.POWER) > 0);
        for (int t = 0; t < 40; t++) {
            context.waitTicks(1);
            boolean now = compute((level, player) -> level.getBlockState(rec).getValue(ChronoRecorderBlock.POWER) > 0);
            if (now != last) toggles.incrementAndGet();
            last = now;
        }
        server((level, player) -> {
            ChronoFieldManager.get(level).removeField("ft_fast");
            level.setBlock(rec, Blocks.AIR.defaultBlockState(), 3);
        });
        // 40 ticks at 2x is 80 ticks of tape: 8 changes (normal speed would give 4)
        check(toggles.get() >= 7, "the recorder ignored the 2x field: " + toggles.get() + " changes");
    }

    private BlockPos recorderBeforeRestart() {
        BlockPos c = arena();
        server((level, player) -> placeRecorder(level, c));
        recordPattern(c);
        server((level, player) -> player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 6.5));
        return c;
    }

    private void recorderAfterRestart(BlockPos rec) {
        check(rec != null, "no recorder from before the restart");
        int[] lamp = watchLamp(rec, 40);
        check(lamp[1] >= 10 && lamp[0] >= 6, "the tape was lost on restart: lit " + lamp[1] + ", dark " + lamp[0]);
    }

    // ---- Temporal Sensor ----

    private void sensorReads() {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, ModRegistry.TEMPORAL_SENSOR_BLOCK.defaultBlockState(), 3);
            level.setBlock(c.east(), Blocks.REDSTONE_LAMP.defaultBlockState(), 3);
        });
        context.waitTicks(4);
        check(compute((level, player) -> level.getBlockState(c).getValue(TemporalSensorBlock.POWER)) == 0, "signal without a field");
        Object[][] cases = {
                {TimeMode.STASIS, 0.0, 15},
                {TimeMode.DILATION, 2.0, 6},
                {TimeMode.DILATION, 0.25, 2},
                {TimeMode.DILATION, 1.0, 3},
        };
        for (Object[] row : cases) {
            server((level, player) -> ChronoFieldManager.get(level).createSphereField("ft_sensor", Vec3.atCenterOf(c), 4.0,
                    (TimeMode) row[0], (double) row[1], true));
            context.waitTicks(4);
            int power = compute((level, player) -> level.getBlockState(c).getValue(TemporalSensorBlock.POWER));
            check(power == (int) row[2], row[0] + " " + row[1] + " read " + power + ", expected " + row[2]);
        }
        check(compute((level, player) -> level.getBlockState(c.east()).getValue(RedstoneLampBlock.LIT)), "the lamp next to it is dark");
        server((level, player) -> ChronoFieldManager.get(level).removeField("ft_sensor"));
        context.waitTicks(4);
        check(compute((level, player) -> level.getBlockState(c).getValue(TemporalSensorBlock.POWER)) == 0, "signal stayed on");
    }

    // ---- Chrono Arrow ----

    private Arrow chronoArrow(ServerLevel level, Vec3 at, Vec3 velocity) {
        Arrow arrow = new Arrow(level, at.x, at.y, at.z, new ItemStack(ModRegistry.CHRONO_ARROW_ITEM), null);
        arrow.setDeltaMovement(velocity);
        level.addFreshEntity(arrow);
        return arrow;
    }

    private void arrowFreezesMob() {
        BlockPos c = arena();
        AtomicReference<Cow> cow = new AtomicReference<>();
        server((level, player) -> {
            Cow entity = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
            entity.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            entity.setNoAi(true);
            level.addFreshEntity(entity);
            cow.set(entity);
            chronoArrow(level, new Vec3(c.getX() + 0.5, c.getY() + 0.8, c.getZ() - 3.5), new Vec3(0, 0, 1.5));
        });
        context.waitTicks(6);
        server((level, player) -> {
            check(cow.get().getHealth() < cow.get().getMaxHealth(), "precondition: the arrow missed");
            check(ChronoFieldManager.get(level).isEntityInLocalStasis(cow.get().getUUID()), "the cow is not frozen");
        });
        context.waitTicks(ChronoFieldConfig.get().chronoArrowStasisTicks + 5);
        server((level, player) -> {
            check(!ChronoFieldManager.get(level).isEntityInLocalStasis(cow.get().getUUID()), "the cow stayed frozen");
            cow.get().discard();
        });
    }

    private void arrowDodged() {
        BlockPos c = arena();
        AtomicReference<Entity> enderman = new AtomicReference<>();
        server((level, player) -> {
            var entity = EntityTypes.ENDERMAN.create(level, EntitySpawnReason.COMMAND);
            entity.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            entity.setNoAi(true);
            level.addFreshEntity(entity);
            enderman.set(entity);
            chronoArrow(level, new Vec3(c.getX() + 0.5, c.getY() + 1.5, c.getZ() - 3.5), new Vec3(0, 0, 1.5));
        });
        context.waitTicks(6);
        server((level, player) -> {
            var entity = (net.minecraft.world.entity.LivingEntity) enderman.get();
            check(entity.getHealth() == entity.getMaxHealth(), "precondition: the enderman was hurt");
            check(!ChronoFieldManager.get(level).isEntityInLocalStasis(entity.getUUID()), "a dodged arrow froze the enderman");
            entity.discard();
            level.getEntitiesOfClass(AbstractArrow.class, new AABB(c).inflate(12)).forEach(Entity::discard);
            for (ChronoField f : List.copyOf(ChronoFieldManager.get(level).getAllFields())) {
                if (f.isTemporary()) ChronoFieldManager.get(level).removeField(f.getId());
            }
        });
    }

    private void arrowOpensBubble() {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, Blocks.STONE.defaultBlockState(), 3);
            chronoArrow(level, new Vec3(c.getX() + 0.5, c.getY() + 3.5, c.getZ() + 0.5), new Vec3(0, -1.5, 0));
        });
        context.waitTicks(5);
        server((level, player) -> {
            long bubbles = ChronoFieldManager.get(level).getAllFields().stream()
                    .filter(f -> f.isTemporary() && f.getMode() == TimeMode.STASIS && f.contains(c.above())).count();
            check(bubbles == 1, "bubbles at the impact: " + bubbles);
        });
        context.waitTicks(15);
        server((level, player) -> {
            long bubbles = ChronoFieldManager.get(level).getAllFields().stream()
                    .filter(f -> f.isTemporary() && f.getMode() == TimeMode.STASIS && f.contains(c.above())).count();
            check(bubbles == 1, "the arrow opened more bubbles while stuck: " + bubbles);
            level.getEntitiesOfClass(AbstractArrow.class, new AABB(c).inflate(4)).forEach(Entity::discard);
        });
        context.waitTicks(60);
        server((level, player) -> check(ChronoFieldManager.get(level).getAllFields().stream().noneMatch(ChronoField::isTemporary),
                "the bubble did not expire"));
    }

    private void bowShootsChronoArrows() {
        BlockPos c = arena();
        server((level, player) -> {
            player.getInventory().setSelectedSlot(0);
            player.getInventory().setItem(0, new ItemStack(Items.BOW));
            player.getInventory().setItem(5, new ItemStack(ModRegistry.CHRONO_ARROW_ITEM, 3));
            player.teleportTo(level, c.getX() + 0.5, c.getY(), c.getZ() - 6.5, java.util.Set.of(), 0.0f, 25.0f, true);
        });
        context.waitTicks(5);
        context.getInput().holdKeyFor(options -> options.keyUse, 25);
        context.waitTicks(10);
        server((level, player) -> {
            check(player.getInventory().countItem(ModRegistry.CHRONO_ARROW_ITEM) == 2, "no chrono arrow was used: "
                    + player.getInventory().countItem(ModRegistry.CHRONO_ARROW_ITEM));
            List<AbstractArrow> arrows = level.getEntitiesOfClass(AbstractArrow.class, new AABB(c).inflate(40));
            check(arrows.size() == 1 && arrows.getFirst().getPickupItemStackOrigin().is(ModRegistry.CHRONO_ARROW_ITEM),
                    "the bow did not shoot a chrono arrow: " + arrows.size());
            arrows.forEach(Entity::discard);
            for (ChronoField f : List.copyOf(ChronoFieldManager.get(level).getAllFields())) {
                if (f.isTemporary()) ChronoFieldManager.get(level).removeField(f.getId());
            }
        });
    }

    private void echoArrowSparesPlayer() {
        BlockPos c = arena();
        AtomicReference<Arrow> arrow = new AtomicReference<>();
        server((level, player) -> {
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            Arrow shot = new Arrow(level, c.getX() + 0.5, c.getY() + 1.0, c.getZ() - 3.5, new ItemStack(Items.ARROW), new ItemStack(Items.BOW));
            shot.addTag(WorkerExecutor.ECHO_ARROW_TAG);
            shot.setDeltaMovement(0, 0, 2.0);
            level.addFreshEntity(shot);
            arrow.set(shot);
        });
        context.waitTicks(6);
        server((level, player) -> {
            check(player.getHealth() == 20.0f, "a worker arrow hurt the player: " + player.getHealth());
            check(arrow.get().getZ() > c.getZ() + 1.0 || arrow.get().isRemoved(), "the arrow stopped at the player");
            arrow.get().discard();
        });
    }

    // ---- Regressions found while bug hunting ----

    /** Ticks the observer at c (watching c.east) stays powered after the watched block changes. */
    private int observerPulse(BlockPos c) {
        server((level, player) -> level.setBlock(c.east(), level.getBlockState(c.east()).is(Blocks.STONE)
                ? Blocks.DIRT.defaultBlockState() : Blocks.STONE.defaultBlockState(), 3));
        int powered = 0;
        for (int t = 0; t < 12; t++) {
            context.waitTicks(1);
            if (compute((level, player) -> level.getBlockState(c).getValue(net.minecraft.world.level.block.ObserverBlock.POWERED))) {
                powered++;
            }
        }
        return powered;
    }

    private void observerInFastField() {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, Blocks.OBSERVER.defaultBlockState().setValue(net.minecraft.world.level.block.ObserverBlock.FACING, Direction.EAST), 3);
            level.setBlock(c.east(), Blocks.STONE.defaultBlockState(), 3);
        });
        context.waitTicks(10);
        int normal = observerPulse(c);
        server((level, player) -> ChronoFieldManager.get(level).createSphereField("ft_obs", Vec3.atCenterOf(c), 4.0,
                TimeMode.DILATION, 2.0, true).setExemptionMode(ExemptionMode.ALL_PLAYERS));
        context.waitTicks(10);
        int fast = observerPulse(c);
        server((level, player) -> ChronoFieldManager.get(level).removeField("ft_obs"));
        ChronoFieldMod.LOGGER.info("[FeatureTest] observer pulse: normal {} ticks, 2x {} ticks", normal, fast);
        check(normal == 2, "normal pulse " + normal);
        check(fast == 1, "the observer pulse in a 2x field lasted " + fast + " ticks");
    }

    /** Ticks a line of four 1-delay repeaters needs to carry a signal from c to the lamp at its end. */
    private int repeaterLine(BlockPos c) {
        server((level, player) -> level.setBlock(c, Blocks.REDSTONE_BLOCK.defaultBlockState(), 3));
        int t = 0;
        while (t < 60 && !compute((level, player) -> level.getBlockState(c.east(5)).getValue(RedstoneLampBlock.LIT))) {
            context.waitTicks(1);
            t++;
        }
        server((level, player) -> level.setBlock(c, Blocks.AIR.defaultBlockState(), 3));
        context.waitTicks(40);
        return t;
    }

    private void repeaterLineTiming() {
        BlockPos c = arena();
        server((level, player) -> {
            for (int i = 1; i <= 4; i++) {
                level.setBlock(c.east(i), Blocks.REPEATER.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.RepeaterBlock.FACING, Direction.WEST), 3);
            }
            level.setBlock(c.east(5), Blocks.REDSTONE_LAMP.defaultBlockState(), 3);
        });
        context.waitTicks(5);
        int normal = repeaterLine(c);
        int[] results = new int[2];
        double[] scales = {0.5, 2.0};
        for (int i = 0; i < 2; i++) {
            double scale = scales[i];
            server((level, player) -> ChronoFieldManager.get(level).createSphereField("ft_rep", Vec3.atCenterOf(c.east(3)), 5.0,
                    TimeMode.DILATION, scale, true).setExemptionMode(ExemptionMode.ALL_PLAYERS));
            context.waitTicks(5);
            results[i] = repeaterLine(c);
            server((level, player) -> ChronoFieldManager.get(level).removeField("ft_rep"));
            context.waitTicks(5);
        }
        ChronoFieldMod.LOGGER.info("[FeatureTest] repeater line: normal {} ticks, 0.5x {} ticks, 2x {} ticks", normal, results[0], results[1]);
        check(normal >= 7 && normal <= 9, "normal " + normal);
        check(results[0] >= normal * 2 - 2 && results[0] <= normal * 2 + 2, "0.5x took " + results[0] + " ticks");
        check(results[1] >= normal / 2 - 1 && results[1] <= normal / 2 + 1, "2x took " + results[1] + " ticks");
    }

    private void dispensers() {
        BlockPos c = arena();
        server((level, player) -> {
            for (int i = 0; i < 2; i++) {
                BlockPos at = c.offset(i * 6 - 3, 0, -6);
                level.setBlock(at, Blocks.DISPENSER.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.DispenserBlock.FACING, Direction.SOUTH), 3);
                ((Container) level.getBlockEntity(at)).setItem(0, new ItemStack(i == 0 ? ModRegistry.CHRONO_ARROW_ITEM : ModRegistry.CHRONO_ORB_ITEM));
                level.setBlock(at.below(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
            }
        });
        context.waitTicks(4);
        server((level, player) -> {
            List<AbstractArrow> arrows = level.getEntitiesOfClass(AbstractArrow.class, new AABB(c).inflate(16));
            check(arrows.size() == 1 && arrows.getFirst().getPickupItemStackOrigin().is(ModRegistry.CHRONO_ARROW_ITEM),
                    "the dispenser did not shoot the chrono arrow (" + arrows.size() + " arrows, "
                            + items(level, c, 16) + " items lying around)");
            check(((Container) level.getBlockEntity(c.offset(-3, 0, -6))).isEmpty(), "the arrow is still in the dispenser");
        });
        context.waitTicks(30);
        server((level, player) -> {
            check(((Container) level.getBlockEntity(c.offset(3, 0, -6))).isEmpty(), "the orb is still in the dispenser");
            long orbFields = ChronoFieldManager.get(level).getAllFields().stream()
                    .filter(f -> f.isTemporary() && f.getCenter().distanceTo(Vec3.atCenterOf(c)) < 16).count();
            check(orbFields >= 2, "bubbles from the dispensed arrow and orb: " + orbFields);
            level.getEntitiesOfClass(AbstractArrow.class, new AABB(c).inflate(16)).forEach(Entity::discard);
            for (ChronoField f : List.copyOf(ChronoFieldManager.get(level).getAllFields())) {
                if (f.isTemporary()) ChronoFieldManager.get(level).removeField(f.getId());
            }
        });
    }

    private void sealAndRewind() {
        BlockPos c = arena();
        int[] before = new int[1];
        server((level, player) -> {
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 11.5);
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = 0; dy <= 2; dy++) level.setBlock(c.offset(dx, dy, 0), Blocks.COBBLESTONE.defaultBlockState(), 3);
            }
            level.setBlock(c.offset(0, -1, 5), ModRegistry.RESTORATION_SEAL_BLOCK.defaultBlockState(), 3);
            before[0] = count(level, c, Blocks.COBBLESTONE, 3);
            ChronoFieldManager.get(level).createSphereField("ft_rew", Vec3.atCenterOf(c), 6.0, TimeMode.DILATION, 1.0, true)
                    .setExemptionMode(ExemptionMode.ALL_PLAYERS);
        });
        context.waitTicks(20);
        server((level, player) -> level.explode(null, c.getX() + 0.5, c.getY() + 1.0, c.getZ() - 0.5, 4.0f,
                Level.ExplosionInteraction.TNT));
        context.waitTicks(5);
        String after = compute((level, player) -> count(level, c, Blocks.COBBLESTONE, 3) + " of " + before[0] + ", held "
                + ((RestorationSealBlockEntity) level.getBlockEntity(c.offset(0, -1, 5))).pendingCount() + ", items " + items(level, c, 12));
        check(compute((level, player) -> count(level, c, Blocks.COBBLESTONE, 3)) < before[0] - 5, "precondition: nothing blew up: " + after);
        server((level, player) -> {
            ChronoField field = ChronoFieldManager.get(level).getField("ft_rew");
            field.startRewind(15, -1.0);
            ChronoFieldManager.get(level).markDirtyAndSync(field);
        });
        context.waitTicks(25);
        server((level, player) -> {
            check(count(level, c, Blocks.COBBLESTONE, 3) == before[0], "the rewind did not put the wall back");
            ChronoFieldManager.get(level).removeField("ft_rew");
            // Mine one of the blocks the rewind put back: the seal must not put it back once more
            level.destroyBlock(c.offset(0, 2, 0), true);
        });
        context.waitTicks(ChronoFieldConfig.get().restorationSealDelayTicks + 40);
        server((level, player) -> {
            int cobble = level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(12), e -> e.getItem().is(Items.COBBLESTONE))
                    .stream().mapToInt(e -> e.getItem().getCount()).sum();
            check(cobble == 1, "cobblestone lying around: " + cobble + " (only the mined block should be)");
            check(level.getBlockState(c.offset(0, 2, 0)).isAir(), "the seal put the mined block back");
            check(count(level, c, Blocks.COBBLESTONE, 3) == before[0] - 1, "wall: " + count(level, c, Blocks.COBBLESTONE, 3));
            check(((RestorationSealBlockEntity) level.getBlockEntity(c.offset(0, -1, 5))).pendingCount() == 0, "the seal still holds blocks");
        });
    }

    private void sealSpotBuiltOver() {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, Blocks.BRICKS.defaultBlockState(), 3);
            level.setBlock(c.offset(4, 0, 0), ModRegistry.RESTORATION_SEAL_BLOCK.defaultBlockState(), 3);
            level.explode(null, c.getX() + 0.5, c.getY() + 0.5, c.getZ() + 0.5, 2.0f, Level.ExplosionInteraction.TNT);
        });
        context.waitTicks(2);
        server((level, player) -> {
            check(level.getBlockState(c).isAir(), "precondition: the bricks were not blown up");
            level.setBlock(c, Blocks.WATER.defaultBlockState(), 3);
            level.setBlock(c.above(), Blocks.DIRT.defaultBlockState(), 3);
        });
        context.waitTicks(ChronoFieldConfig.get().restorationSealDelayTicks + 20);
        server((level, player) -> {
            check(level.getBlockState(c).is(Blocks.BRICKS), "the bricks were not put back over the water: " + level.getBlockState(c));
            check(level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(6), e -> e.getItem().is(Items.BRICKS)).isEmpty(),
                    "bricks were also dropped");
            level.setBlock(c, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(c.above(), Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(c, Blocks.BRICKS.defaultBlockState(), 3);
            level.explode(null, c.getX() + 0.5, c.getY() + 0.5, c.getZ() + 0.5, 2.0f, Level.ExplosionInteraction.TNT);
            check(level.getBlockState(c).isAir(), "precondition: the bricks were not blown up again");
            level.setBlock(c, Blocks.DIRT.defaultBlockState(), 3);
        });
        context.waitTicks(3);
        server((level, player) -> {
            int bricks = level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(6), e -> e.getItem().is(Items.BRICKS))
                    .stream().mapToInt(e -> e.getItem().getCount()).sum();
            check(bricks == 1, "bricks handed back: " + bricks);
            check(level.getBlockState(c).is(Blocks.DIRT), "the dirt was replaced");
            check(((RestorationSealBlockEntity) level.getBlockEntity(c.offset(4, 0, 0))).pendingCount() == 0, "still held");
        });
    }

    private void exemptRider() {
        BlockPos c = arena();
        AtomicReference<Entity> horse = new AtomicReference<>();
        server((level, player) -> {
            var entity = EntityTypes.HORSE.create(level, EntitySpawnReason.COMMAND);
            entity.setPos(c.getX() + 0.5, c.getY(), c.getZ() - 6.5);
            entity.setTamed(true);
            entity.setItemSlot(net.minecraft.world.entity.EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
            entity.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED).setBaseValue(0.3);
            level.addFreshEntity(entity);
            horse.set(entity);
            ChronoFieldManager.get(level).createSphereField("ft_ride", Vec3.atCenterOf(c), 9.0, TimeMode.STASIS, 0.0, true)
                    .setExemptionMode(ExemptionMode.ALL_PLAYERS);
            player.teleportTo(level, c.getX() + 0.5, c.getY(), c.getZ() - 6.5, java.util.Set.of(), 0.0f, 0.0f, true);
            check(player.startRiding(entity), "could not mount");
        });
        context.waitTicks(10);
        Vec3 start = compute((level, player) -> horse.get().position());
        context.getInput().holdKeyFor(options -> options.keyUp, 30);
        context.waitTicks(5);
        server((level, player) -> {
            // Distance, not direction: the client may still face the way the last scenario left it
            double moved = horse.get().position().subtract(start).horizontalDistance();
            check(moved > 2.0, "the exempt rider's horse moved " + moved + " blocks in Stasis");
            player.stopRiding();
            horse.get().discard();
            ChronoFieldManager.get(level).removeField("ft_ride");
        });
        context.waitTicks(5);
    }

    private void capacitorBulkFeed() {
        BlockPos c = arena();
        server((level, player) -> {
            level.setBlock(c, ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
            player.getInventory().setSelectedSlot(0);
            player.getInventory().setItem(0, new ItemStack(Items.REDSTONE, 64));
            // Stand south of the capacitor looking down at its top
            player.teleportTo(level, c.getX() + 0.5, c.getY(), c.getZ() + 1.8, java.util.Set.of(), 180.0f, 50.0f, true);
        });
        context.waitTicks(5);
        context.getInput().holdKey(options -> options.keyShift);
        context.waitTicks(3);
        check(compute((level, player) -> player.isShiftKeyDown()), "precondition: the server does not see the sneak");
        context.getInput().holdKeyFor(options -> options.keyUse, 2);
        context.waitTicks(3);
        context.getInput().releaseKey(options -> options.keyShift);
        context.waitTicks(3);
        server((level, player) -> {
            int left = player.getInventory().countItem(Items.REDSTONE);
            var cap = (com.chronofield.block.TemporalCapacitorBlockEntity) level.getBlockEntity(c);
            check(!level.getBlockState(c.above()).is(Blocks.REDSTONE_WIRE), "the sneak click placed redstone on the capacitor");
            check(left == 0, "sneak-feeding took " + (64 - left) + " redstone, flux " + cap.getStoredFlux() + "/" + cap.getMaxFlux());
            check(level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(4)).isEmpty(), "redstone was dropped");
            level.setBlock(c.above(), Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(c, Blocks.AIR.defaultBlockState(), 3);
        });
    }

    private void look(float yRot, float xRot) {
        context.runOnClient(client -> {
            client.player.setYRot(yRot);
            client.player.setXRot(xRot);
        });
        context.waitTicks(3);
    }

    private void anchorTabs(BlockPos anchorPos, String suffix, String... labels) {
        look(0.0f, 30.0f);
        context.getInput().holdKeyFor(options -> options.keyUse, 2);
        context.waitForScreen(com.chronofield.client.screen.ChronoAnchorScreen.class);
        context.waitTicks(3);
        context.takeScreenshot("visual_anchor_" + labels[0].toLowerCase(java.util.Locale.ROOT) + suffix);
        for (int i = 1; i < 3; i++) {
            context.clickScreenButton(labels[i]);
            context.waitTicks(3);
            context.takeScreenshot("visual_anchor_" + i + suffix);
        }
        context.clickScreenButton(labels[3]);
        context.waitTicks(5);
    }

    private void visualCheck() {
        BlockPos c = arena();
        BlockPos anchorPos = c.offset(0, 0, 0);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            ((com.chronofield.block.ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).initializeField(level, player);
            player.teleportTo(level, c.getX() + 0.5, c.getY(), c.getZ() - 1.6, java.util.Set.of(), 0.0f, 30.0f, true);
        });
        context.waitTicks(10);
        anchorTabs(anchorPos, "_en", "General", "Rewind", "Loop", "Done");
        context.runOnClient(client -> {
            client.getLanguageManager().setSelected("tr_tr");
            client.options.languageCode = "tr_tr";
            client.reloadResourcePacks();
        });
        context.waitTicks(60);
        anchorTabs(anchorPos, "_tr", "Genel", "Geri Sarma", "Döngü", "Tamam");
        // The new blocks and items in the world
        server((level, player) -> {
            ChronoFieldManager.get(level).removeField(com.chronofield.block.ChronoAnchorBlockEntity.defaultFieldId(anchorPos));
            level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
            BlockPos row = c.offset(-3, 0, 3);
            level.setBlock(row, ModRegistry.RESTORATION_SEAL_BLOCK.defaultBlockState(), 3);
            level.setBlock(row.east(2), ModRegistry.CHRONO_RECORDER_BLOCK.defaultBlockState()
                    .setValue(ChronoRecorderBlock.MODE, ChronoRecorderBlock.PLAYING), 3);
            level.setBlock(row.east(4), ModRegistry.TEMPORAL_SENSOR_BLOCK.defaultBlockState(), 3);
            level.setBlock(row.east(6), ModRegistry.TEMPORAL_SENSOR_BLOCK.defaultBlockState()
                    .setValue(com.chronofield.block.TemporalSensorBlock.POWER, 15), 3);
            player.getInventory().setItem(0, new ItemStack(ModRegistry.HOURGLASS_ITEM));
            player.getInventory().setItem(1, new ItemStack(ModRegistry.AGING_WAND_ITEM));
            player.getInventory().setItem(2, new ItemStack(ModRegistry.CHRONO_LENS_ITEM));
            player.getInventory().setItem(3, new ItemStack(ModRegistry.CHRONO_ARROW_ITEM, 16));
            player.getInventory().setItem(4, new ItemStack(ModRegistry.RESTORATION_SEAL_ITEM));
            player.getInventory().setItem(5, new ItemStack(ModRegistry.CHRONO_RECORDER_ITEM));
            player.getInventory().setItem(6, new ItemStack(ModRegistry.TEMPORAL_SENSOR_ITEM));
            player.getInventory().setSelectedSlot(1);
            player.teleportTo(level, c.getX() + 0.5, c.getY() + 1.5, c.getZ() - 2.5, java.util.Set.of(), 0.0f, 25.0f, true);
        });
        context.waitTicks(20);
        context.takeScreenshot("visual_blocks_tr");
        context.runOnClient(client -> {
            client.getLanguageManager().setSelected("en_us");
            client.options.languageCode = "en_us";
            client.reloadResourcePacks();
        });
        context.waitTicks(60);
    }

    /** Puts the item in the hotbar and looks straight down at the block in front of the player's feet. */
    private void holdAndFace(Item item, BlockPos target) {
        server((level, player) -> {
            player.getInventory().setSelectedSlot(0);
            player.getInventory().setItem(0, item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item));
            if (item != Items.AIR) clearCooldown(player, player.getInventory().getItem(0));
            player.teleportTo(level, target.getX() + 0.5, target.getY(), target.getZ() - 1.6, java.util.Set.of(), 0.0f, 45.0f, true);
        });
        context.waitTicks(5);
    }

    /** A real right-click (optionally sneaking) aimed at the top of {@code target}. */
    private void click(BlockPos target, boolean sneak) {
        if (sneak) {
            context.getInput().holdKey(options -> options.keyShift);
            context.waitTicks(3);
        }
        context.runOnClient(client -> {
            Vec3 eye = client.player.getEyePosition();
            Vec3 to = Vec3.atBottomCenterOf(target).add(0, 0.08, 0).subtract(eye);
            client.player.setYRot((float) Math.toDegrees(Math.atan2(-to.x, to.z)));
            client.player.setXRot((float) Math.toDegrees(-Math.atan2(to.y, to.horizontalDistance())));
        });
        context.waitTicks(2);
        String aim = context.computeOnClient(client -> String.valueOf(client.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit
                ? hit.getBlockPos().immutable() : client.hitResult));
        check(aim.equals(String.valueOf(target)), "precondition: aimed at " + aim + " instead of " + target);
        context.getInput().holdKeyFor(options -> options.keyUse, 2);
        context.waitTicks(3);
        if (sneak) {
            context.getInput().releaseKey(options -> options.keyShift);
            context.waitTicks(3);
        }
    }

    private void realClicks() {
        BlockPos c = arena();
        BlockPos wheat = c.offset(0, 0, 0);
        server((level, player) -> {
            level.setBlock(wheat.below(), Blocks.FARMLAND.defaultBlockState().setValue(FarmlandBlock.MOISTURE, 7), 3);
            level.setBlock(wheat, Blocks.WHEAT.defaultBlockState(), 3);
            level.setBlock(wheat.east(4), Blocks.CRACKED_STONE_BRICKS.defaultBlockState(), 3);
        });
        holdAndFace(ModRegistry.AGING_WAND_ITEM, wheat);
        click(wheat, false);
        server((level, player) -> {
            check(level.getBlockState(wheat).getValue(CropBlock.AGE) >= 2, "a real click did not grow the wheat: "
                    + level.getBlockState(wheat));
            check(player.getMainHandItem().getDamageValue() == 1, "durability after a real click: " + player.getMainHandItem().getDamageValue());
        });
        holdAndFace(ModRegistry.AGING_WAND_ITEM, wheat.east(4));
        click(wheat.east(4), true);
        server((level, player) -> check(level.getBlockState(wheat.east(4)).is(Blocks.STONE_BRICKS),
                "a real sneak click did not mend the bricks: " + level.getBlockState(wheat.east(4))));

        // Lens: a real click reads the history of the clicked block
        holdAndFace(ModRegistry.CHRONO_LENS_ITEM, wheat.east(4));
        click(wheat.east(4), false);
        check(compute((level, player) -> player.getCooldowns().isOnCooldown(player.getMainHandItem())),
                "a real click did not use the lens");

        // Recorder: empty-hand clicks cycle idle -> recording -> playing -> idle
        BlockPos rec = c.offset(-4, 0, 0);
        server((level, player) -> level.setBlock(rec, ModRegistry.CHRONO_RECORDER_BLOCK.defaultBlockState(), 3));
        holdAndFace(Items.AIR, rec);
        click(rec, false);
        check(compute((level, player) -> level.getBlockState(rec).getValue(ChronoRecorderBlock.MODE)) == ChronoRecorderBlock.RECORDING,
                "a real click did not start recording");
        context.waitTicks(5);
        click(rec, false);
        check(compute((level, player) -> level.getBlockState(rec).getValue(ChronoRecorderBlock.MODE)) == ChronoRecorderBlock.PLAYING,
                "a second click did not start playing");
        click(rec, false);
        check(compute((level, player) -> level.getBlockState(rec).getValue(ChronoRecorderBlock.MODE)) == ChronoRecorderBlock.IDLE,
                "a third click did not stop");
        click(rec, true);
        check(compute((level, player) -> level.getBlockState(rec).getValue(ChronoRecorderBlock.MODE)) == ChronoRecorderBlock.PLAYING,
                "a sneak click did not replay");
        server((level, player) -> level.setBlock(rec, Blocks.AIR.defaultBlockState(), 3));
    }

    private void soak() {
        BlockPos c = arena();
        java.util.Random random = new java.util.Random(1234);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.teleportTo(c.getX() + 0.5, c.getY() + 10, c.getZ() - 14.5);
            for (int dx = -10; dx <= 10; dx++) {
                for (int dz = -10; dz <= 10; dz++) {
                    for (int dy = 0; dy <= 3; dy++) {
                        if ((dx + dz + dy) % 3 == 0) level.setBlock(c.offset(dx, dy, dz), Blocks.COBBLESTONE.defaultBlockState(), 3);
                    }
                }
            }
            level.setBlock(c.offset(-6, -1, -6), ModRegistry.RESTORATION_SEAL_BLOCK.defaultBlockState(), 3);
            level.setBlock(c.offset(6, -1, 6), ModRegistry.RESTORATION_SEAL_BLOCK.defaultBlockState(), 3);
            level.setBlock(c.offset(0, 5, 0), ModRegistry.TEMPORAL_SENSOR_BLOCK.defaultBlockState(), 3);
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            manager.createSphereField("soak_a", Vec3.atCenterOf(c.offset(-4, 1, 0)), 5.0, TimeMode.DILATION, 1.0, true)
                    .setExemptionMode(ExemptionMode.ALL_PLAYERS);
            manager.createSphereField("soak_b", Vec3.atCenterOf(c.offset(4, 1, 0)), 5.0, TimeMode.DILATION, 2.0, true)
                    .setExemptionMode(ExemptionMode.ALL_PLAYERS);
            for (int i = 0; i < 30; i++) {
                Mob mob = (i % 2 == 0 ? EntityTypes.ZOMBIE : EntityTypes.COW).create(level, EntitySpawnReason.COMMAND);
                mob.setPos(c.getX() + random.nextInt(18) - 9 + 0.5, c.getY() + 5, c.getZ() + random.nextInt(18) - 9 + 0.5);
                level.addFreshEntity(mob);
            }
        });
        context.waitTicks(20);
        TimeMode[] modes = TimeMode.values();
        for (int round = 0; round < 120; round++) {
            int r = round;
            server((level, player) -> {
                ChronoFieldManager manager = ChronoFieldManager.get(level);
                double x = c.getX() + random.nextInt(18) - 9 + 0.5, z = c.getZ() + random.nextInt(18) - 9 + 0.5;
                switch (random.nextInt(9)) {
                    case 0 -> level.explode(null, x, c.getY() + 1, z, 2.0f + random.nextInt(3), Level.ExplosionInteraction.TNT);
                    case 1 -> {
                        ChronoField f = manager.getField(random.nextBoolean() ? "soak_a" : "soak_b");
                        if (f != null && f.getMode() != TimeMode.REWIND) {
                            TimeMode mode = modes[random.nextInt(modes.length)];
                            if (mode == TimeMode.REWIND) f.startRewind(10 + random.nextInt(20), -1.0);
                            else if (mode != TimeMode.LOOP) f.setMode(mode);
                            manager.markDirtyAndSync(f);
                        }
                    }
                    case 2 -> chronoArrow(level, new Vec3(x, c.getY() + 6, z), new Vec3(random.nextGaussian() * 0.3, -1.2, random.nextGaussian() * 0.3));
                    case 3 -> {
                        var orb = new com.chronofield.entity.ChronoOrbEntity(level, x, c.getY() + 6, z,
                                new ItemStack(ModRegistry.CHRONO_ORB_ITEM), com.chronofield.item.ChronoOrbItem.OrbMode.values()[random.nextInt(3)]);
                        orb.setDeltaMovement(0, -0.8, 0);
                        level.addFreshEntity(orb);
                    }
                    case 4 -> level.setBlock(BlockPos.containing(x, c.getY() + random.nextInt(4), z),
                            random.nextBoolean() ? Blocks.SAND.defaultBlockState() : Blocks.AIR.defaultBlockState(), 3);
                    case 5 -> {
                        var tnt = new net.minecraft.world.entity.item.PrimedTnt(level, x, c.getY() + 3, z, null);
                        tnt.setFuse(20 + random.nextInt(30));
                        level.addFreshEntity(tnt);
                    }
                    case 6 -> level.setBlock(BlockPos.containing(x, c.getY(), z), Blocks.WATER.defaultBlockState(), 3);
                    case 7 -> {
                        if (r % 30 == 7) {
                            player.setGameMode(GameType.SURVIVAL);
                            player.teleportTo(x, c.getY() + 4, z);
                            HourglassBubbles.stop(level.getServer(), player.getUUID());
                            HourglassBubbles.start(player);
                        }
                    }
                    default -> {
                        Mob mob = EntityTypes.SKELETON.create(level, EntitySpawnReason.COMMAND);
                        mob.setPos(x, c.getY() + 5, z);
                        level.addFreshEntity(mob);
                    }
                }
            });
            context.waitTicks(5);
        }
        // Let everything settle: rewinds finish, bubbles expire, seals rebuild
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            HourglassBubbles.stop(level.getServer(), player.getUUID());
            level.getEntitiesOfClass(net.minecraft.world.entity.item.PrimedTnt.class, new AABB(c).inflate(30)).forEach(Entity::discard);
            // A seal waits for whoever stands in a hole; the mobs would keep it waiting at random
            level.getEntitiesOfClass(Mob.class, new AABB(c).inflate(30)).forEach(Entity::discard);
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            manager.removeField("soak_a");
            manager.removeField("soak_b");
        });
        context.waitTicks(ChronoFieldConfig.get().restorationSealDelayTicks + 300);
        server((level, player) -> {
            check(player.isAlive(), "the player died");
            for (BlockPos seal : List.of(c.offset(-6, -1, -6), c.offset(6, -1, 6))) {
                var be = level.getBlockEntity(seal);
                check(be instanceof RestorationSealBlockEntity, "a seal is gone");
                if (be instanceof RestorationSealBlockEntity s) {
                    StringBuilder why = new StringBuilder();
                    for (BlockPos p : s.pendingPositions()) {
                        why.append(' ').append(p.toShortString()).append('=').append(level.getBlockState(p))
                                .append(level.getEntities((Entity) null, new AABB(p)).stream().map(e -> e.getType().toShortString()).toList());
                    }
                    check(s.pendingCount() == 0, "a seal still holds " + s.pendingCount() + ":" + why);
                }
            }
            check(ChronoFieldManager.get(level).getAllFields().stream().noneMatch(ChronoField::isTemporary), "bubbles left over");
            check(level.getServer().getTickTimesNanos().length > 0, "");
            level.getEntitiesOfClass(Entity.class, new AABB(c).inflate(30), e -> !(e instanceof ServerPlayer)).forEach(Entity::discard);
        });
    }

    // ---- Chrono Lens ----

    private void lensHistory() {
        BlockPos c = arena();
        server((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            level.setBlock(c, Blocks.DIRT.defaultBlockState(), 3);
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 2.5);
            check(player.gameMode.destroyBlock(c), "could not break the dirt");
            List<BlockHistoryLog.Entry> broken = BlockHistoryLog.history(level, c);
            check(broken.size() == 1 && broken.getFirst().kind() == BlockHistoryLog.Kind.BROKEN
                    && broken.getFirst().block() == Blocks.DIRT
                    && player.getGameProfile().name().equals(broken.getFirst().actor()), "break not logged: " + broken);

            ItemStack planks = new ItemStack(Items.OAK_PLANKS);
            player.setItemInHand(InteractionHand.MAIN_HAND, planks);
            planks.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(c.below()).add(0, 0.5, 0), Direction.UP, c.below(), false)));
            check(level.getBlockState(c).is(Blocks.OAK_PLANKS), "precondition: the planks were not placed");
            List<BlockHistoryLog.Entry> placed = BlockHistoryLog.history(level, c);
            check(placed.size() == 2 && placed.getFirst().kind() == BlockHistoryLog.Kind.PLACED
                    && placed.getFirst().block() == Blocks.OAK_PLANKS, "place not logged: " + placed);

            level.explode(null, c.getX() + 0.5, c.getY() + 0.5, c.getZ() + 0.5, 2.0f, Level.ExplosionInteraction.TNT);
            List<BlockHistoryLog.Entry> exploded = BlockHistoryLog.history(level, c);
            check(exploded.getFirst().kind() == BlockHistoryLog.Kind.EXPLODED, "explosion not logged: " + exploded);

            ItemStack lens = new ItemStack(ModRegistry.CHRONO_LENS_ITEM);
            player.setItemInHand(InteractionHand.MAIN_HAND, lens);
            check(lens.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hitTop(c.below()))).consumesAction(), "the lens refused");
        });
    }

    // ---- Watchtower Structures ----

    private void watchtowers() {
        BlockPos c = arena();
        BlockPos frozenPos = c.offset(-6, 0, -6);
        BlockPos ruinedPos = c.offset(12, 0, -6);

        // 1. Place unrotated watchtower_frozen and verify Anchor stasis, entities, angled arrows, and loot
        java.util.Map<java.util.UUID, Vec3> arrowStart = new java.util.HashMap<>();
        BlockPos anchorPos = frozenPos.offset(5, 7, 5);
        server((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            var tpl = level.getStructureTemplateManager().getOrEmpty(ModRegistry.id("watchtower_frozen"));
            check(tpl.getSize().getX() == 11 && tpl.getSize().getY() == 16 && tpl.getSize().getZ() == 11,
                    "unexpected watchtower_frozen size: " + tpl.getSize());
            var settings = new net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings();
            check(tpl.placeInWorld(level, frozenPos, frozenPos, settings, level.getRandom(), 2), "failed to place watchtower_frozen");

            var be = level.getBlockEntity(anchorPos);
            check(be instanceof com.chronofield.block.ChronoAnchorBlockEntity, "missing anchor BE at " + anchorPos);
            var anchor = (com.chronofield.block.ChronoAnchorBlockEntity) be;
            check(anchor.isStructureStasis(), "anchor missing StructureStasis flag");
            ChronoField field = ChronoFieldManager.get(level).getField(anchor.getFieldId());
            check(field != null && field.isOperational() && field.getMode() == TimeMode.STASIS
                    && field.isStructurePowered() && field.getExemptionMode() == ExemptionMode.ALL_PLAYERS
                    && field.isPlayerFieldExempt(player), "structure Stasis field invalid: " + field);

            AABB box = new AABB(frozenPos).expandTowards(12, 16, 12).inflate(2.0);
            var arrows = level.getEntitiesOfClass(Arrow.class, box);
            check(arrows.size() == 8, "expected 8 arrows, got " + arrows.size());
            for (Arrow a : arrows) {
                float absPitch = Math.abs(a.getXRot());
                check(absPitch >= 11.5f && absPitch <= 36.0f, "arrow pitch out of range: " + absPitch);
                arrowStart.put(a.getUUID(), a.position());
            }
            var spiders = level.getEntitiesOfClass(net.minecraft.world.entity.monster.spider.Spider.class, box);
            check(spiders.size() == 2, "expected 2 spider jockeys, got " + spiders.size());
            for (var sp : spiders) {
                check(!sp.getPassengers().isEmpty()
                        && sp.getPassengers().getFirst() instanceof net.minecraft.world.entity.monster.skeleton.Skeleton rider
                        && !rider.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).isEmpty(),
                        "spider jockey missing helmeted skeleton rider");
            }
            var skeletons = level.getEntitiesOfClass(net.minecraft.world.entity.monster.skeleton.Skeleton.class, box);
            check(skeletons.size() == 5, "expected 5 total skeletons (3 battlement + 2 riders), got " + skeletons.size());
            for (var sk : skeletons) {
                check(!sk.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).isEmpty(), "skeleton missing helmet");
            }
            var zombies = level.getEntitiesOfClass(net.minecraft.world.entity.monster.zombie.Zombie.class, box);
            check(zombies.size() == 5, "expected 5 zombies, got " + zombies.size());
            for (var z : zombies) {
                check(!z.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).isEmpty(), "zombie missing helmet");
            }

            // Unpack all 3 chests and confirm loot rolls non-empty cleanly
            int chests = 0;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 11; z++) {
                    for (int x = 0; x < 11; x++) {
                        BlockPos bp = frozenPos.offset(x, y, z);
                        if (level.getBlockEntity(bp) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
                            chest.unpackLootTable(player);
                            int nonEmpty = 0;
                            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                                if (!chest.getItem(slot).isEmpty()) nonEmpty++;
                            }
                            check(nonEmpty > 0, "frozen chest rolled empty at " + bp);
                            chests++;
                        }
                    }
                }
            }
            check(chests == 3, "expected 3 frozen chests, got " + chests);
        });

        // Wait 25 ticks and confirm frozen arrows stay suspended in Stasis
        context.waitTicks(25);
        server((level, player) -> {
            for (var entry : arrowStart.entrySet()) {
                Entity e = level.getEntity(entry.getKey());
                check(e != null, "frozen arrow vanished during Stasis");
                check(e.position().distanceTo(entry.getValue()) < 0.05,
                        "frozen arrow drifted during Stasis: " + entry.getValue() + " -> " + e.position());
            }

            // Reconfiguring the Anchor must clear structurePowered (no infinite flux exploit)
            var anchor = (com.chronofield.block.ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
            var field = ChronoFieldManager.get(level).getField(anchor.getFieldId());
            var payload = new com.chronofield.network.UpdateAnchorPayload(
                    anchorPos, TimeMode.STASIS, field.getShape(), field.getRadius(), 0.0,
                    ExemptionMode.ALL_PLAYERS, 0, true, 200, 600, -1.0, false, 0, 1,
                    com.chronofield.core.FieldVisibility.FULL, com.chronofield.core.TargetFilterMode.ALL, List.of(),
                    com.chronofield.network.UpdateAnchorPayload.Action.APPLY_SETTINGS
            );
            anchor.handleConfigUpdate(player, payload);
            check(!anchor.isStructureStasis() && !field.isStructurePowered(),
                    "reconfiguring structure anchor must clear structurePowered");
            check(field.computeFluxCostPerTick() > 0.0, "reconfigured anchor must require flux");

            // Break the anchor -> field removed, arrows released!
            level.removeBlock(anchorPos, false);
            check(ChronoFieldManager.get(level).getField(anchor.getFieldId()) == null, "anchor removal left field behind");
        });

        context.waitTicks(15);
        server((level, player) -> {
            int moved = 0;
            for (var entry : arrowStart.entrySet()) {
                Entity e = level.getEntity(entry.getKey());
                if (e == null || e.position().distanceTo(entry.getValue()) > 0.1) moved++;
            }
            check(moved >= 6, "arrows did not resume motion after breaking anchor: moved=" + moved);
        });

        // 2. Rotated CLOCKWISE_90 watchtower_frozen: verify arrow Motion aligns with rotated facing
        BlockPos rotPos = c.offset(-6, 0, 14);
        server((level, player) -> {
            var tpl = level.getStructureTemplateManager().getOrEmpty(ModRegistry.id("watchtower_frozen"));
            var settings = new net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings()
                    .setRotation(net.minecraft.world.level.block.Rotation.CLOCKWISE_90);
            check(tpl.placeInWorld(level, rotPos, rotPos, settings, level.getRandom(), 2), "failed rotated watchtower_frozen");
            AABB box = AABB.encapsulatingFullBlocks(rotPos.offset(-14, 0, -2), rotPos.offset(4, 18, 14));
            var arrows = level.getEntitiesOfClass(Arrow.class, box);
            check(arrows.size() == 8, "expected 8 rotated arrows, got " + arrows.size());
            for (Arrow a : arrows) {
                var vel = a.getDeltaMovement();
                if (vel.lengthSqr() > 1e-4) {
                    double yr = Math.toRadians(a.getYRot());
                    double xr = Math.toRadians(a.getXRot());
                    double ch = Math.cos(xr);
                    Vec3 facing = new Vec3(Math.sin(yr) * ch, Math.sin(xr), Math.cos(yr) * ch);
                    check(vel.normalize().dot(facing) > 0.98, "rotated arrow velocity misaligned with facing");
                }
            }
            // Clean up rotated tower's anchor so no field lingers
            for (int y = 0; y < 16; y++) {
                for (int z = -2; z < 14; z++) {
                    for (int x = -14; x < 4; x++) {
                        BlockPos bp = rotPos.offset(x, y, z);
                        if (level.getBlockEntity(bp) instanceof com.chronofield.block.ChronoAnchorBlockEntity) {
                            level.removeBlock(bp, false);
                        }
                    }
                }
            }
        });

        // 3. Place watchtower_ruined: verify NO anchor/field and both chests roll valid loot
        server((level, player) -> {
            var tpl = level.getStructureTemplateManager().getOrEmpty(ModRegistry.id("watchtower_ruined"));
            var settings = new net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings();
            check(tpl.placeInWorld(level, ruinedPos, ruinedPos, settings, level.getRandom(), 2), "failed to place watchtower_ruined");
            int anchors = 0;
            int chests = 0;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 11; z++) {
                    for (int x = 0; x < 11; x++) {
                        BlockPos bp = ruinedPos.offset(x, y, z);
                        var be = level.getBlockEntity(bp);
                        if (be instanceof com.chronofield.block.ChronoAnchorBlockEntity) anchors++;
                        if (be instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
                            chest.unpackLootTable(player);
                            int nonEmpty = 0;
                            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                                if (!chest.getItem(slot).isEmpty()) nonEmpty++;
                            }
                            check(nonEmpty > 0, "ruined chest rolled empty at " + bp);
                            chests++;
                        }
                    }
                }
            }
            check(anchors == 0, "ruined watchtower must not contain a chrono anchor");
            check(chests == 2, "expected 2 ruined chests, got " + chests);
            level.getEntitiesOfClass(Entity.class, new AABB(c).inflate(32), e -> !(e instanceof ServerPlayer)).forEach(Entity::discard);
        });
    }

    private void locateWatchtowerInOverworld() {
        server((level, player) -> {
            var structureReg = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
            var key = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.STRUCTURE, ModRegistry.id("watchtower"));
            var holder = structureReg.getOrThrow(key);
            var found = level.getChunkSource().getGenerator().findNearestMapStructure(
                    level, net.minecraft.core.HolderSet.direct(holder), player.blockPosition(), 100, false);
            check(found != null, "/locate structure chronofield:watchtower returned null in normal overworld");
            ChronoFieldMod.LOGGER.info("[FeatureTest] Located watchtower at {}", found.getFirst());
        });
    }
}
