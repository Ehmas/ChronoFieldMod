package com.chronofield.gametest;

import com.chronofield.ChronoFieldMod;
import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.ChronoGateBlock;
import com.chronofield.block.ChronoGateBlockEntity;
import com.chronofield.block.EraShifterBlockEntity;
import com.chronofield.block.PhaseBlock;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.EraRegion;
import com.chronofield.core.EraRules;
import com.chronofield.core.FieldShape;
import com.chronofield.core.GateRecording;
import com.chronofield.core.GateSettings;
import com.chronofield.core.TimeMode;
import com.chronofield.entity.ReturnPearlEntity;
import com.chronofield.feature.ChronoGates;
import com.chronofield.feature.SyncLinks;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.network.EchoStepPayload;
import com.chronofield.network.ModNetworking;
import com.chronofield.network.ReleaseDelayedPayload;
import com.chronofield.network.UpdateAnchorPayload;
import com.chronofield.network.UpdateEraPayload;
import com.chronofield.network.UpdateGatePayload;
import com.chronofield.registry.ModRegistry;
import com.chronofield.watch.PocketWatchRewinder;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;

/** Edge cases of the v1.8 features that were only checked by reading so far. */
@SuppressWarnings("UnstableApiUsage")
public class ChronoFieldV18EdgeGameTest implements FabricClientGameTest {
    private ClientGameTestContext context;
    private TestSingleplayerContext sp;
    private final List<String> failures = new ArrayList<>();
    private String section = "";

    @Override
    public void runTest(ClientGameTestContext context) {
        String filter = System.getProperty("chronofield.testFilter", "").trim().toLowerCase(Locale.ROOT);
        if (!filter.isEmpty() && !filter.contains("edge") && !filter.contains("v18")) return;
        this.context = context;
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            sp = world;
            context.waitTicks(30);
            run("pearl", this::testPearl);
            run("sync", this::testSync);
            run("gate", this::testGate);
            run("era", this::testEra);
            run("phase", this::testPhase);
            run("offset", this::testOffset);
            run("payload", this::testPayloads);
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("ChronoFieldV18EdgeGameTest FAILED:\n - " + String.join("\n - ", failures));
        }
        ChronoFieldMod.LOGGER.info("[V18Edge] ALL CHECKS PASSED");
    }

    private void run(String name, Runnable body) {
        section = name;
        long started = System.currentTimeMillis();
        try {
            body.run();
        } catch (Throwable t) {
            failures.add(name + ": " + t);
            ChronoFieldMod.LOGGER.error("[V18Edge] {} crashed", name, t);
        }
        ChronoFieldMod.LOGGER.info("[V18Edge] section {} took {} ms", name, System.currentTimeMillis() - started);
    }

    private void server(BiConsumer<ServerLevel, ServerPlayer> action) {
        sp.getServer().runOnServer(server -> {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            action.accept(server.overworld(), player);
        });
    }

    private <T> T compute(BiFunction<ServerLevel, ServerPlayer, T> action) {
        return sp.getServer().computeOnServer(server ->
                action.apply(server.overworld(), server.getPlayerList().getPlayers().getFirst()));
    }

    private void check(boolean ok, String msg) {
        if (!ok) {
            failures.add(section + ": " + msg);
            ChronoFieldMod.LOGGER.error("[V18Edge] FAIL {}: {}", section, msg);
        }
    }

    /** Waits tick by tick; false if it never came true. */
    private boolean await(BooleanSupplier done, int ticks) {
        for (int i = 0; i < ticks; i++) {
            if (done.getAsBoolean()) return true;
            context.waitTicks(1);
        }
        return done.getAsBoolean();
    }

    private static void place(ServerPlayer player, ServerLevel level, double x, double y, double z, float yRot, float xRot) {
        player.teleportTo(level, x, y, z, Set.of(), yRot, xRot, true);
    }

    private void stand(BlockPos pos, float yRot, float xRot) {
        server((level, player) -> place(player, level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, yRot, xRot));
    }

    /** Takes the player there, lets the chunks load and builds a smooth stone floor with air above it. */
    private void arena(BlockPos base, int west, int north, int east, int south, int height) {
        stand(base.above(), 0.0f, 0.0f);
        context.waitTicks(20);
        server((level, player) -> floor(level, base, west, north, east, south, height));
        stand(base, 0.0f, 0.0f);
        context.waitTicks(3);
    }

    private static void floor(ServerLevel level, BlockPos base, int west, int north, int east, int south, int height) {
        for (BlockPos p : BlockPos.betweenClosed(base.offset(-west, -1, -north), base.offset(east, height, south))) {
            put(level, p, p.getY() == base.getY() - 1 ? Blocks.SMOOTH_STONE.defaultBlockState()
                    : Blocks.AIR.defaultBlockState());
        }
    }

    private static void put(ServerLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE);
    }

    private static boolean chunkLoaded(ServerLevel level, BlockPos pos) {
        return level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4);
    }

    private <T extends Mob> UUID spawn(EntityType<T> type, double x, double y, double z, boolean noAi) {
        return compute((level, player) -> {
            T mob = type.create(level, EntitySpawnReason.COMMAND);
            mob.setNoAi(noAi);
            mob.setPersistenceRequired();
            mob.snapTo(x, y, z);
            level.addFreshEntity(mob);
            return mob.getUUID();
        });
    }

    private int ticksRun(UUID id, int serverTicks) {
        int before = compute((level, player) -> level.getEntity(id).tickCount);
        context.waitTicks(serverTicks);
        return compute((level, player) -> level.getEntity(id).tickCount) - before;
    }

    private void discardMobs(BlockPos around) {
        server((level, player) -> level.getEntitiesOfClass(Mob.class, new AABB(around).inflate(40))
                .forEach(Entity::discard));
        context.waitTicks(2);
    }

    // ---- F3: Return Pearl ----

    private static final BlockPos PEARL = new BlockPos(1000, 80, 1000);
    private static final Vec3 ORIGIN = Vec3.atBottomCenterOf(PEARL);

    private void arm(float pitch) {
        server((level, player) -> {
            player.getInventory().clearContent();
            player.setHealth(player.getMaxHealth());
            player.getCooldowns().removeCooldown(player.getCooldowns()
                    .getCooldownGroup(new ItemStack(ModRegistry.RETURN_PEARL_ITEM)));
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModRegistry.RETURN_PEARL_ITEM));
            place(player, level, ORIGIN.x, ORIGIN.y, ORIGIN.z, 0.0f, pitch);
        });
        context.waitTicks(5);
    }

    private static void use(ServerPlayer player, InteractionHand hand, boolean sneak) {
        player.setShiftKeyDown(sneak);
        player.gameMode.useItem(player, player.level(), player.getItemInHand(hand), hand);
        player.setShiftKeyDown(false);
    }

    private Vec3 position() {
        return compute((level, player) -> player.position());
    }

    private int pearls() {
        return compute((level, player) -> level.getEntitiesOfClass(ReturnPearlEntity.class,
                new AABB(PEARL).inflate(64)).size());
    }

    private boolean onCooldown() {
        return compute((level, player) -> player.getCooldowns()
                .isOnCooldown(new ItemStack(ModRegistry.RETURN_PEARL_ITEM)));
    }

    private void throwAway(String what) {
        arm(10.0f);
        server((level, player) -> use(player, InteractionHand.MAIN_HAND, false));
        check(await(() -> position().distanceTo(ORIGIN) > 3.0, 30), what + ": the throw did not teleport");
    }

    private void expectBack(String what, int within) {
        check(await(() -> position().distanceTo(ORIGIN) < 0.1, within), what + ": not back, at " + position());
    }

    /** A new throw works, so no run is left over. */
    private void expectIdle(String what) {
        arm(-80.0f);
        server((level, player) -> use(player, InteractionHand.MAIN_HAND, false));
        context.waitTicks(2);
        check(pearls() == 1, what + ": the run is stuck, no new throw");
        server((level, player) -> use(player, InteractionHand.MAIN_HAND, true));
        context.waitTicks(2);
    }

    private void testPearl() {
        ChronoFieldConfig config = ChronoFieldConfig.get();
        int cooldown = config.returnPearlCooldownTicks;
        int delay = config.returnPearlDelayTicks;
        config.returnPearlCooldownTicks = 20;
        config.returnPearlDelayTicks = 40;
        try {
            server((level, player) -> player.setGameMode(GameType.CREATIVE));
            arena(PEARL, 6, 6, 6, 30, 8);

            // Creative, thrown from the offhand: no wear, no cooldown
            arm(10.0f);
            server((level, player) -> {
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
                player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(ModRegistry.RETURN_PEARL_ITEM));
                use(player, InteractionHand.OFF_HAND, false);
            });
            check(await(() -> position().distanceTo(ORIGIN) > 3.0, 30), "an offhand throw did not teleport");
            expectBack("offhand throw", 60);
            check(!onCooldown(), "Creative got a cooldown");
            server((level, player) -> check(player.getOffhandItem().getDamageValue() == 0, "Creative wore the pearl"));

            // A real nether portal while away
            config.returnPearlDelayTicks = 200;
            throwAway("portal");
            BlockPos portal = compute((level, player) -> player.blockPosition());
            server((level, player) -> put(level, portal, Blocks.NETHER_PORTAL.defaultBlockState()));
            check(await(() -> compute((level, player) -> player.level().dimension() == Level.NETHER), 100),
                    "the portal did not take the player to the nether");
            context.waitTicks(10);
            server((level, player) -> put(level, portal, Blocks.AIR.defaultBlockState()));
            stand(PEARL.offset(3, 0, 3), 0.0f, 0.0f);
            Vec3 elsewhere = Vec3.atBottomCenterOf(PEARL.offset(3, 0, 3));
            context.waitTicks(20);
            config.returnPearlDelayTicks = 40;
            context.waitTicks(30);
            check(position().distanceTo(elsewhere) < 0.1, "returned after a portal: " + position());
            expectIdle("after a portal");

            // The return point's chunk unloads while the player is away
            server((level, player) -> player.setGameMode(GameType.SURVIVAL));
            config.returnPearlDelayTicks = 240;
            throwAway("unloaded");
            BlockPos far = PEARL.offset(640, 0, 0);
            server((level, player) -> {
                level.getChunk(far);
                floor(level, far, 2, 2, 2, 2, 3);
                place(player, level, far.getX() + 0.5, far.getY(), far.getZ() + 0.5, 0.0f, 0.0f);
            });
            boolean unloaded = await(() -> compute((level, player) -> !chunkLoaded(level, PEARL)), 200);
            check(unloaded, "precondition: the return chunk stayed loaded");
            expectBack("unloaded return point", 260);
            context.waitTicks(20);
            check(position().distanceTo(ORIGIN) < 0.1, "fell out of the unloaded return point: " + position());
            config.returnPearlDelayTicks = 40;
            server((level, player) -> floor(level, far, 2, 2, 2, 2, 3));

            // Nowhere to go back to: the player stays, and can throw again
            throwAway("buried");
            server((level, player) -> {
                for (BlockPos p : BlockPos.betweenClosed(PEARL.offset(-1, 0, -1), PEARL.offset(1, 5, 1))) {
                    put(level, p, Blocks.STONE.defaultBlockState());
                }
            });
            Vec3 stays = position();
            context.waitTicks(60);
            check(position().distanceTo(stays) < 0.6, "a buried return point still moved the player: " + position());
            check(!onCooldown(), "a refused return left a long cooldown");
            server((level, player) -> floor(level, PEARL, 1, 1, 1, 1, 5));
            expectIdle("after a refused return");

            // One durability left: the pearl breaks on the throw, the run goes on
            arm(10.0f);
            server((level, player) -> {
                ItemStack stack = player.getMainHandItem();
                stack.setDamageValue(stack.getMaxDamage() - 1);
                use(player, InteractionHand.MAIN_HAND, false);
                check(player.getMainHandItem().isEmpty(), "the pearl did not break: " + player.getMainHandItem());
            });
            check(await(() -> position().distanceTo(ORIGIN) > 3.0, 30), "the last throw did not teleport");
            expectBack("last durability", 60);

            // Pocket Watch while away: the countdown waits, then the player still goes back
            throwAway("watch");
            server((level, player) -> check(PocketWatchRewinder.start(player) == PocketWatchRewinder.Result.STARTED,
                    "the watch did not start"));
            context.waitTicks(3);
            check(await(() -> compute((level, player) -> !PocketWatchRewinder.isRewinding(player.getUUID())), 100),
                    "the rewind never ended");
            expectBack("after a watch rewind", 80);
            context.waitTicks(25);
            expectIdle("after a watch rewind");

            // Death Insurance while away
            throwAway("insurance");
            server((level, player) -> {
                player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(ModRegistry.DEATH_INSURANCE_ITEM));
                player.hurtServer(level, level.damageSources().magic(), 1000.0f);
                check(player.isAlive() && PocketWatchRewinder.isRewinding(player.getUUID()),
                        "precondition: the insurance did not trigger");
            });
            check(await(() -> compute((level, player) -> !PocketWatchRewinder.isRewinding(player.getUUID())), 150),
                    "the insurance rewind never ended");
            expectBack("after the insurance", 80);
            server((level, player) -> player.getCooldowns().removeCooldown(player.getCooldowns()
                    .getCooldownGroup(new ItemStack(ModRegistry.DEATH_INSURANCE_ITEM))));
            context.waitTicks(25);
            expectIdle("after the insurance");

            // Death while away, seen from a second player
            MockPlayer[] mock = new MockPlayer[1];
            server((level, player) -> {
                mock[0] = MockPlayer.join(level.getServer(), UUID.randomUUID());
                mock[0].player.setGameMode(GameType.SURVIVAL);
                mock[0].player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModRegistry.RETURN_PEARL_ITEM));
                place(mock[0].player, level, ORIGIN.x, ORIGIN.y, ORIGIN.z, 0.0f, 10.0f);
            });
            context.waitTicks(10);
            server((level, player) -> use(mock[0].player, InteractionHand.MAIN_HAND, false));
            context.waitTicks(20);
            server((level, player) -> {
                check(mock[0].player.position().distanceTo(ORIGIN) > 3.0, "the second player's throw did not land");
                mock[0].player.kill(level);
            });
            context.waitTicks(3);
            server((level, player) -> mock[0].respawn());
            context.waitTicks(60);
            server((level, player) -> {
                check(mock[0].player.isAlive() && mock[0].player.position().distanceTo(ORIGIN) > 1.0,
                        "teleported back after death: " + mock[0].player.position());
                mock[0].leave();
            });

            // Thrown inside a Stasis field by someone it leaves alone: the pearl hangs, then flies on
            arm(10.0f);
            String[] field = new String[1];
            server((level, player) -> {
                field[0] = ChronoFieldManager.get(level).createTemporarySphereField("v18e_pearl_", ORIGIN, 8.0,
                        TimeMode.STASIS, 0.0, 1200, player.getUUID()).getId();
                use(player, InteractionHand.MAIN_HAND, false);
            });
            context.waitTicks(80);
            check(pearls() == 1 && position().distanceTo(ORIGIN) < 0.1, "a frozen pearl landed or vanished: " + pearls());
            server((level, player) -> ChronoFieldManager.get(level).removeField(field[0]));
            check(await(() -> position().distanceTo(ORIGIN) > 3.0, 60), "the pearl did not land after the Stasis");
            expectBack("thrown in Stasis", 80);
            context.waitTicks(25);
            arm(10.0f);
            server((level, player) -> {
                field[0] = ChronoFieldManager.get(level).createTemporarySphereField("v18e_pearl_", ORIGIN, 8.0,
                        TimeMode.STASIS, 0.0, 1200, player.getUUID()).getId();
                use(player, InteractionHand.MAIN_HAND, false);
            });
            context.waitTicks(5);
            server((level, player) -> use(player, InteractionHand.MAIN_HAND, true));
            context.waitTicks(3);
            check(pearls() == 0, "sneak-use did not take back a frozen pearl");
            server((level, player) -> ChronoFieldManager.get(level).removeField(field[0]));
        } finally {
            config.returnPearlCooldownTicks = cooldown;
            config.returnPearlDelayTicks = delay;
        }
    }

    // ---- F4: Sync Arrow ----

    private static final BlockPos SYNC = new BlockPos(2000, 80, 2000);

    private UUID husk(int x, int z, boolean noAi) {
        return spawn(EntityTypes.HUSK, SYNC.getX() + x + 0.5, SYNC.getY(), SYNC.getZ() + z + 0.5, noAi);
    }

    private void link(UUID first, UUID second) {
        server((level, player) -> {
            SyncLinks.hit(level, null, (LivingEntity) level.getEntity(first));
            SyncLinks.hit(level, null, (LivingEntity) level.getEntity(second));
        });
        context.waitTicks(2);
    }

    private void freeze(UUID id, int ticks) {
        server((level, player) -> ChronoFieldManager.get(level).applyLocalEntityStasis(id, ticks));
        context.waitTicks(3);
    }

    private boolean borrows(UUID id) {
        return compute((level, player) -> ChronoFieldManager.get(level).getLinkedTime(id) != null);
    }

    private void clearLinks() {
        server((level, player) -> SyncLinks.clearAll());
        discardMobs(SYNC);
    }

    private String bubble(Vec3 at, double scale, TimeMode mode, UUID exempt) {
        return compute((level, player) -> ChronoFieldManager.get(level).createTemporarySphereField(
                "v18e_sync_", at, 2.5, mode, scale, 2000, exempt).getId());
    }

    private void removeField(String id) {
        server((level, player) -> ChronoFieldManager.get(level).removeField(id));
        context.waitTicks(3);
    }

    private void testSync() {
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.getInventory().clearContent();
        });
        arena(SYNC, 16, 8, 16, 8, 4);
        stand(SYNC.offset(0, 0, -7), 0.0f, 0.0f);

        // Two dispensers: their arrows have no owner and share one mark
        UUID a = husk(-4, 2, true);
        UUID b = husk(4, 2, true);
        server((level, player) -> {
            for (int x : new int[] {-4, 4}) {
                BlockPos pos = SYNC.offset(x, 1, 0);
                level.setBlockAndUpdate(pos, Blocks.DISPENSER.defaultBlockState()
                        .setValue(DispenserBlock.FACING, Direction.SOUTH));
                ((DispenserBlockEntity) level.getBlockEntity(pos)).setItem(0, new ItemStack(ModRegistry.SYNC_ARROW_ITEM));
            }
        });
        for (int x : new int[] {-4, 4}) {
            server((level, player) -> level.setBlockAndUpdate(SYNC.offset(x, 1, -1), Blocks.REDSTONE_BLOCK.defaultBlockState()));
            context.waitTicks(8);
        }
        server((level, player) -> {
            for (UUID id : new UUID[] {a, b}) {
                LivingEntity mob = (LivingEntity) level.getEntity(id);
                check(mob.getHealth() < mob.getMaxHealth(), "a dispensed sync arrow did not hit");
            }
        });
        freeze(a, 100);
        check(ticksRun(b, 5) == 0, "dispensed arrows did not link");
        clearLinks();

        // Two fields: both abnormal keep their own time
        UUID slow = husk(-8, 0, true);
        UUID other = husk(8, 0, true);
        link(slow, other);
        String left = bubble(Vec3.atCenterOf(SYNC.offset(-8, 0, 0)), 0.25, TimeMode.DILATION, null);
        String right = bubble(Vec3.atCenterOf(SYNC.offset(8, 0, 0)), 2.0, TimeMode.DILATION, null);
        context.waitTicks(4);
        int first = ticksRun(slow, 20);
        int second = ticksRun(other, 20);
        check(first >= 4 && first <= 6 && second >= 36 && second <= 44, "slow + fast: ran " + first + " and " + second);
        check(!borrows(slow) && !borrows(other), "slow + fast: one borrowed time");
        removeField(right);
        right = bubble(Vec3.atCenterOf(SYNC.offset(8, 0, 0)), 0.0, TimeMode.STASIS, null);
        context.waitTicks(4);
        first = ticksRun(slow, 20);
        second = ticksRun(other, 20);
        check(first >= 4 && first <= 6 && second == 0, "stasis + slow: ran " + first + " and " + second);
        removeField(left);
        context.waitTicks(3);
        check(ticksRun(slow, 10) == 0, "the normal one did not take over the Stasis");
        removeField(right);
        check(ticksRun(slow, 10) >= 9, "the partner stayed frozen");
        clearLinks();

        // A linked mob changes dimension, from either end, with its flags intact
        for (boolean sourceLeaves : new boolean[] {true, false}) {
            UUID source = husk(-4, 0, false);
            UUID partner = husk(4, 0, false);
            link(source, partner);
            freeze(source, 100);
            check(borrows(partner), "precondition: no borrowed time");
            server((level, player) -> {
                Entity leaving = level.getEntity(sourceLeaves ? source : partner);
                leaving.teleport(new net.minecraft.world.level.portal.TeleportTransition(
                        level.getServer().getLevel(Level.NETHER), new Vec3(0.5, 100.0, 0.5), Vec3.ZERO, 0.0f, 0.0f,
                        net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
            });
            context.waitTicks(3);
            check(!borrows(partner), "borrowed time outlived a dimension change, source left=" + sourceLeaves);
            if (sourceLeaves) {
                check(ticksRun(partner, 10) >= 9, "the partner of a mob that left stayed frozen");
                server((level, player) -> check(!((Mob) level.getEntity(partner)).isNoAi()
                        && !level.getEntity(partner).isNoGravity(), "the freed mob kept NoAI or no gravity"));
            }
            clearLinks();
        }

        // A linked mob's chunk unloads, from either end
        BlockPos far = SYNC.offset(400, 0, 0);
        for (boolean sourceUnloads : new boolean[] {true, false}) {
            server((level, player) -> {
                level.setChunkForced(far.getX() >> 4, far.getZ() >> 4, true);
                level.getChunk(far);
                floor(level, far, 2, 2, 2, 2, 3);
            });
            context.waitTicks(10);
            UUID near = husk(0, 0, false);
            UUID away = spawn(EntityTypes.HUSK, far.getX() + 0.5, far.getY(), far.getZ() + 0.5, false);
            context.waitTicks(5);
            link(near, away);
            UUID source = sourceUnloads ? away : near;
            UUID partner = sourceUnloads ? near : away;
            freeze(source, 600);
            check(borrows(partner), "precondition: no link across 400 blocks");
            server((level, player) -> level.setChunkForced(far.getX() >> 4, far.getZ() >> 4, false));
            if (sourceUnloads) {
                check(await(() -> compute((level, player) -> level.getEntity(away) == null), 100), "the far mob stayed");
                context.waitTicks(3);
                check(!borrows(near) && ticksRun(near, 10) >= 9, "still frozen after the source unloaded");
            } else {
                check(await(() -> compute((level, player) -> level.getEntity(away) == null), 100), "the far mob stayed");
                context.waitTicks(3);
                server((level, player) -> {
                    level.setChunkForced(far.getX() >> 4, far.getZ() >> 4, true);
                    level.getChunk(far);
                });
                check(await(() -> compute((level, player) -> level.getEntity(away) != null), 60), "the far mob is gone");
                context.waitTicks(5);
                check(!borrows(away) && ticksRun(away, 10) >= 9, "came back still frozen");
                server((level, player) -> {
                    check(!((Mob) level.getEntity(away)).isNoAi() && !level.getEntity(away).isNoGravity(),
                            "came back with NoAI or no gravity");
                    level.getEntity(away).discard();
                    level.setChunkForced(far.getX() >> 4, far.getZ() >> 4, false);
                });
            }
            clearLinks();
        }

        testSyncSecondPlayer();
        testSyncEnchantments();
    }

    private void testSyncSecondPlayer() {
        MockPlayer[] mock = new MockPlayer[1];
        Vec3 spot = Vec3.atBottomCenterOf(SYNC.offset(10, 0, 0));
        server((level, player) -> {
            mock[0] = MockPlayer.join(level.getServer(), UUID.randomUUID());
            mock[0].player.setGameMode(GameType.SURVIVAL);
            place(mock[0].player, level, spot.x, spot.y, spot.z, 0.0f, 0.0f);
        });
        context.waitTicks(20);
        UUID id = compute((level, player) -> mock[0].player.getUUID());

        for (boolean dies : new boolean[] {true, false}) {
            // The player is held, the mob borrows
            UUID mob = husk(-6, 0, true);
            server((level, player) -> {
                SyncLinks.hit(level, null, mock[0].player);
                SyncLinks.hit(level, null, (LivingEntity) level.getEntity(mob));
            });
            String field = bubble(spot.add(0.0, 1.0, 0.0), 0.0, TimeMode.STASIS, null);
            context.waitTicks(5);
            check(borrows(mob) && ticksRun(mob, 5) == 0, "the mob did not borrow the player's Stasis");
            server((level, player) -> {
                if (dies) {
                    mock[0].player.kill(level);
                } else {
                    ServerLevel nether = level.getServer().getLevel(Level.NETHER);
                    place(mock[0].player, nether, 0.5, 100.0, 0.5, 0.0f, 0.0f);
                }
            });
            context.waitTicks(5);
            check(!borrows(mob) && ticksRun(mob, 10) >= 9, "the mob stayed frozen, player died=" + dies);
            removeField(field);
            server((level, player) -> {
                if (dies) mock[0].respawn();
                place(mock[0].player, level, spot.x, spot.y, spot.z, 0.0f, 0.0f);
                SyncLinks.clearAll();
            });
            discardMobs(SYNC);
            context.waitTicks(10);

            // The other way round: the player borrows and then dies or leaves
            UUID source = husk(-6, 0, true);
            server((level, player) -> {
                SyncLinks.hit(level, null, (LivingEntity) level.getEntity(source));
                SyncLinks.hit(level, null, mock[0].player);
            });
            freeze(source, 300);
            server((level, player) -> check(ChronoFieldManager.get(level).isStasisFrozen(id),
                    "precondition: the player is not held, died=" + dies));
            server((level, player) -> {
                if (dies) {
                    mock[0].player.kill(level);
                } else {
                    place(mock[0].player, level.getServer().getLevel(Level.NETHER), 0.5, 100.0, 0.5, 0.0f, 0.0f);
                }
            });
            context.waitTicks(3);
            server((level, player) -> {
                if (dies) mock[0].respawn();
                ServerLevel where = mock[0].player.level();
                check(!ChronoFieldManager.get(where).isStasisFrozen(id)
                        && !ChronoFieldManager.get(level).isStasisFrozen(id)
                        && ChronoFieldManager.get(level).getLinkedTime(id) == null,
                        "the player stayed held, died=" + dies);
                Vec3 to = mock[0].player.position().add(0.0, 0.0, 1.0);
                place(mock[0].player, where, to.x, to.y, to.z, 0.0f, 0.0f);
            });
            Vec3 moved = compute((level, player) -> mock[0].player.position());
            context.waitTicks(5);
            server((level, player) -> {
                check(mock[0].player.position().distanceTo(moved) < 0.1,
                        "the freed player is put back, died=" + dies);
                place(mock[0].player, level, spot.x, spot.y, spot.z, 0.0f, 0.0f);
                SyncLinks.clearAll();
            });
            discardMobs(SYNC);
            context.waitTicks(10);
        }
        server((level, player) -> mock[0].leave());
    }

    private void testSyncEnchantments() {
        for (boolean crossbow : new boolean[] {false, true}) {
            server((level, player) -> {
                player.setGameMode(GameType.SURVIVAL);
                player.getInventory().clearContent();
                level.getEntitiesOfClass(AbstractArrow.class, new AABB(SYNC).inflate(48)).forEach(Entity::discard);
                place(player, level, SYNC.getX() + 0.5, SYNC.getY(), SYNC.getZ() - 5.5, 0.0f, 20.0f);
                ItemStack weapon = new ItemStack(crossbow ? Items.CROSSBOW : Items.BOW);
                weapon.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                        .getOrThrow(crossbow ? Enchantments.MULTISHOT : Enchantments.INFINITY), 1);
                player.setItemInHand(InteractionHand.MAIN_HAND, weapon);
                player.getInventory().setItem(9, new ItemStack(ModRegistry.SYNC_ARROW_ITEM, 3));
            });
            context.waitTicks(5);
            server((level, player) -> {
                ItemStack weapon = player.getMainHandItem();
                int held = weapon.getUseDuration(player) - 40;
                if (crossbow) {
                    // A crossbow loads while it is drawn and fires on the next use
                    weapon.onUseTick(level, player, held);
                    weapon.use(level, player, InteractionHand.MAIN_HAND);
                } else {
                    weapon.releaseUsing(level, player, held);
                }
            });
            context.waitTicks(20);
            server((level, player) -> {
                List<AbstractArrow> shot = level.getEntitiesOfClass(AbstractArrow.class, new AABB(SYNC).inflate(48));
                long pickable = shot.stream().filter(arrow -> arrow.pickup == AbstractArrow.Pickup.ALLOWED
                        && arrow.getPickupItemStackOrigin().is(ModRegistry.SYNC_ARROW_ITEM)).count();
                int held = player.getInventory().countItem(ModRegistry.SYNC_ARROW_ITEM);
                String what = (crossbow ? "Multishot" : "Infinity") + ": " + shot.size() + " shot, " + pickable
                        + " can be picked up, " + held + " kept";
                check(shot.size() == (crossbow ? 3 : 1), "precondition, " + what);
                check(held == 2 && pickable == 1, "the arrow was duplicated or kept, " + what);
                shot.forEach(Entity::discard);
            });
        }
        server((level, player) -> {
            SyncLinks.clearAll();
            player.getInventory().clearContent();
            player.setGameMode(GameType.CREATIVE);
        });
    }

    // ---- F5: Chronometer Gate ----

    private static final BlockPos START = new BlockPos(3000, 80, 3000);
    private static final BlockPos FINISH = START.east(12);

    private static ChronoGateBlockEntity gateAt(ServerLevel level, BlockPos pos) {
        return (ChronoGateBlockEntity) level.getBlockEntity(pos);
    }

    private static BlockState gateState() {
        return ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState().setValue(ChronoGateBlock.FACING, Direction.EAST);
    }

    private void buildTrack(BlockPos finish) {
        server((level, player) -> {
            level.setBlock(START, gateState(), Block.UPDATE_ALL);
            level.setBlock(finish, gateState(), Block.UPDATE_ALL);
            ChronoGateBlockEntity.pair(gateAt(level, START), gateAt(level, finish));
        });
        context.waitTicks(2);
    }

    private void standAtTrack(double x, double z) {
        server((level, player) -> place(player, level, START.getX() + x, START.getY(), START.getZ() + 0.5 + z, -90.0f, 0.0f));
    }

    private void walkTrack(double from, double to, double step) {
        int steps = (int) Math.ceil(Math.abs(to - from) / step);
        for (int i = 1; i <= steps; i++) {
            standAtTrack(from + (to - from) * i / steps, 0.0);
            context.waitTicks(1);
        }
    }

    /** From before the start gate to {@code to} blocks east of it. */
    private void startWalking(double to) {
        standAtTrack(-2.0, 0.0);
        context.waitTicks(3);
        walkTrack(-2.0, to, 0.5);
    }

    private boolean running() {
        return compute((level, player) -> ChronoGates.hasRuns(level, START));
    }

    private int ghosts() {
        return compute((level, player) -> level.getEntitiesOfClass(EchoPhantomEntity.class,
                new AABB(START).inflate(24), ghost -> ghost.isGateGhost() && !ghost.isRemoved()).size());
    }

    private int stored() {
        return compute((level, player) -> {
            GateRecording last = gateAt(level, START).last();
            return last == null ? 0 : last.duration();
        });
    }

    private static Object field(Object target, Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** The runs of the only track, to count them and to age one instead of waiting ten minutes. */
    private static Map<?, ?> runs() {
        Map<?, ?> tracks = (Map<?, ?>) field(null, ChronoGates.class, "TRACKS");
        if (tracks.isEmpty()) return Map.of();
        Object track = tracks.values().iterator().next();
        return (Map<?, ?>) field(track, track.getClass(), "runs");
    }

    private static void age(Object run, int ticks) {
        try {
            Field start = run.getClass().getDeclaredField("start");
            start.setAccessible(true);
            start.setLong(run, start.getLong(run) - ticks);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private void testGate() {
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.getInventory().clearContent();
            ChronoGates.clearAll();
        });
        arena(START, 8, 8, 24, 8, 4);

        // The Phase Caliper pairs two loose gates, the first one picked being the start
        server((level, player) -> {
            level.setBlock(START, gateState(), Block.UPDATE_ALL);
            level.setBlock(FINISH, gateState(), Block.UPDATE_ALL);
            ItemStack caliper = new ItemStack(ModRegistry.PHASE_CALIPER_ITEM);
            player.setItemInHand(InteractionHand.MAIN_HAND, caliper);
            player.setShiftKeyDown(true);
            for (BlockPos pos : new BlockPos[] {START, FINISH}) {
                place(player, level, pos.getX() + 0.5, pos.getY(), pos.getZ() - 1.5, 0.0f, 30.0f);
                player.gameMode.useItemOn(player, level, caliper, InteractionHand.MAIN_HAND,
                        new BlockHitResult(Vec3.atBottomCenterOf(pos), Direction.UP, pos, false));
            }
            player.setShiftKeyDown(false);
            player.getInventory().clearContent();
            check(gateAt(level, START).role() == ChronoGateBlock.Role.START && FINISH.equals(gateAt(level, START).partner())
                    && gateAt(level, FINISH).role() == ChronoGateBlock.Role.FINISH, "the Phase Caliper did not pair");
        });

        // Elytra speed: five blocks a tick cannot skip either plane
        standAtTrack(-3.0, 0.0);
        context.waitTicks(3);
        walkTrack(-3.0, 17.0, 5.0);
        check(stored() > 0 && stored() <= 6 && !running(), "a fast pass was missed: " + stored());

        // Comparator on the finish gate
        server((level, player) -> level.setBlock(FINISH.south(), Blocks.COMPARATOR.defaultBlockState()
                .setValue(ComparatorBlock.FACING, Direction.NORTH), Block.UPDATE_ALL));
        context.waitTicks(3);
        startWalking(13.0);
        check(await(() -> compute((level, player) -> level.getBlockState(FINISH.south())
                .getValue(BlockStateProperties.POWERED)), 8), "the comparator did not pulse");
        check(await(() -> compute((level, player) -> !level.getBlockState(FINISH.south())
                .getValue(BlockStateProperties.POWERED)), 20), "the comparator stayed on");
        server((level, player) -> level.setBlock(FINISH.south(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL));

        // Clear recordings in the middle of a run that is racing, against a best long enough to be seen
        server((level, player) -> gateAt(level, START).apply(gateAt(level, START).settings(), true));
        startWalking(14.0);
        startWalking(4.0);
        check(running() && ghosts() >= 1, "precondition: no racing run");
        server((level, player) -> gateAt(level, START).apply(gateAt(level, START).settings(), true));
        context.waitTicks(2);
        check(running() && ghosts() == 0 && stored() == 0, "clearing: running " + running() + ", ghosts " + ghosts());
        walkTrack(4.0, 14.0, 0.5);
        check(!running() && stored() > 0, "the run did not survive clearing the recordings");

        // Switched off in the middle of a run
        startWalking(4.0);
        int before = stored();
        server((level, player) -> gateAt(level, START).apply(
                new GateSettings(false, false, false, true, true, 3), false));
        context.waitTicks(2);
        check(!running() && ghosts() == 0, "switching off left a run or a ghost");
        walkTrack(4.0, 14.0, 0.5);
        check(stored() == before, "a switched off track still recorded");
        server((level, player) -> gateAt(level, START).apply(GateSettings.DEFAULT, false));

        // The 8-run limit, and runners who leave take their runs with them
        List<MockPlayer> mocks = new ArrayList<>();
        server((level, player) -> {
            for (int i = 0; i < 8; i++) {
                MockPlayer mock = MockPlayer.join(level.getServer(), UUID.randomUUID());
                mocks.add(mock);
                place(mock.player, level, START.getX() + 2.5, START.getY(), START.getZ() + 4.5, 0.0f, 0.0f);
                ChronoGates.startRun(level, gateAt(level, START), mock.player);
            }
            ChronoGates.startRun(level, gateAt(level, START), player);
            check(runs().size() == 8 && !runs().containsKey(player.getUUID()), "the ninth runner got in: " + runs().size());
        });
        context.waitTicks(5);
        server((level, player) -> {
            mocks.get(0).player.kill(level);
        });
        context.waitTicks(3);
        server((level, player) -> {
            check(runs().size() == 7, "death did not abort the run: " + runs().size());
            mocks.forEach(MockPlayer::leave);
        });
        context.waitTicks(3);
        check(!running(), "runs outlived their runners");

        // The ten minute limit
        before = stored();
        standAtTrack(2.0, 0.0);
        context.waitTicks(3);
        server((level, player) -> {
            ChronoGates.startRun(level, gateAt(level, START), player);
            age(runs().get(player.getUUID()), GateRecording.MAX_TICKS - 30);
        });
        context.waitTicks(10);
        check(running(), "a run just under ten minutes was aborted");
        context.waitTicks(30);
        check(!running() && stored() == before, "a run over ten minutes was not aborted");

        // Pocket Watch in the middle of a run
        context.waitTicks(30);
        startWalking(6.0);
        Object run = compute((level, player) -> runs().get(player.getUUID()));
        long began = compute((level, player) -> (long) level.getServer().getTickCount());
        server((level, player) -> check(PocketWatchRewinder.start(player) == PocketWatchRewinder.Result.STARTED,
                "the watch did not start"));
        context.waitTicks(3);
        check(await(() -> compute((level, player) -> !PocketWatchRewinder.isRewinding(player.getUUID())), 100),
                "the rewind never ended");
        check(compute((level, player) -> runs().get(player.getUUID()) == run), "the rewind ended or restarted the run");
        // Back to the track around the start plane, not through it
        double x = position().x - START.getX();
        standAtTrack(x, 6.0);
        context.waitTicks(1);
        standAtTrack(3.0, 6.0);
        context.waitTicks(1);
        standAtTrack(3.0, 0.0);
        context.waitTicks(1);
        walkTrack(3.0, 14.0, 0.5);
        int least = (int) (compute((level, player) -> (long) level.getServer().getTickCount()) - began);
        check(!running() && stored() >= least, "no honest finish after a rewind: " + stored() + " < " + least);
        server((level, player) -> {
            GateRecording last = gateAt(level, START).last();
            check(GateRecording.decode(last.encode()) != null, "the rewound recording does not load");
        });

        // Nobody near: the ghost goes, the clock runs, and it comes back
        server((level, player) -> {
            level.setChunkForced(START.getX() >> 4, START.getZ() >> 4, true);
            level.setChunkForced(FINISH.getX() >> 4, FINISH.getZ() >> 4, true);
        });
        standAtTrack(4.0, -6.0);
        check(await(() -> ghosts() > 0, 100), "precondition: no replay");
        standAtTrack(4.0, 300.0);
        context.waitTicks(10);
        server((level, player) -> check(chunkLoaded(level, START), "precondition: the track is not loaded"));
        check(ghosts() == 0, "a ghost ran with nobody within 128 blocks");
        standAtTrack(4.0, -6.0);
        check(await(() -> ghosts() > 0, 150), "the replay did not resume");
        server((level, player) -> {
            level.setChunkForced(START.getX() >> 4, START.getZ() >> 4, false);
            level.setChunkForced(FINISH.getX() >> 4, FINISH.getZ() >> 4, false);
        });

        // Either gate broken in the middle of a run
        for (BlockPos broken : new BlockPos[] {START, FINISH}) {
            buildTrack(FINISH);
            startWalking(14.0);
            startWalking(4.0);
            check(running(), "precondition: no run");
            server((level, player) -> level.destroyBlock(broken, false));
            context.waitTicks(3);
            check(!running() && ghosts() == 0, "breaking a gate left a run or " + ghosts() + " ghosts");
            BlockPos left = broken.equals(START) ? FINISH : START;
            server((level, player) -> check(gateAt(level, left).partner() == null
                    && gateAt(level, left).role() == ChronoGateBlock.Role.UNPAIRED, "the other gate stayed paired"));
            walkTrack(4.0, 14.0, 0.5);
            server((level, player) -> {
                level.destroyBlock(START, false);
                level.destroyBlock(FINISH, false);
            });
        }

        // The finish 250 blocks away: the start is unloaded when the runner arrives
        BlockPos far = START.east(250);
        server((level, player) -> level.getChunk(far));
        standAtTrack(250.0, 0.0);
        context.waitTicks(20);
        server((level, player) -> floor(level, far, 4, 4, 4, 4, 4));
        standAtTrack(2.0, 0.0);
        context.waitTicks(20);
        buildTrack(far);
        standAtTrack(2.0, 0.0);
        context.waitTicks(3);
        server((level, player) -> ChronoGates.startRun(level, gateAt(level, START), player));
        standAtTrack(247.0, 0.0);
        boolean unloaded = await(() -> compute((level, player) -> !chunkLoaded(level, START)), 200);
        ChronoFieldMod.LOGGER.info("[V18Edge] start gate chunk unloaded before the finish: {}", unloaded);
        check(unloaded, "precondition: the start stayed loaded");
        walkTrack(247.0, 253.0, 0.5);
        context.waitTicks(3);
        server((level, player) -> {
            level.getChunk(START);
            GateRecording last = gateAt(level, START).last();
            check(!ChronoGates.hasRuns(level, START) && last != null, "the finish with an unloaded start was lost");
        });
        standAtTrack(2.0, 0.0);
        context.waitTicks(20);
        server((level, player) -> {
            level.destroyBlock(START, false);
            level.getChunk(far);
            level.destroyBlock(far, false);
            ChronoGates.clearAll();
        });
    }

    // ---- F6: Era Shifter ----

    private static final BlockPos ERA = new BlockPos(4000, 80, 4000);
    private static final EraRegion REGION = new EraRegion(2, 4, 0);
    private static final BlockPos SHIFTER = ERA;
    /** The depot of the single shifter at {@link #SHIFTER}. */
    private static final BlockPos CHEST = SHIFTER.north();
    private static final BlockPos SHARED_CHEST = ERA.north(3);
    private static final BlockPos WEST = SHARED_CHEST.west();
    private static final BlockPos EAST = SHARED_CHEST.east();

    private static BlockPos at(int x, int y, int z) {
        return ERA.offset(x, y, z);
    }

    private static EraShifterBlockEntity shifterAt(ServerLevel level, BlockPos pos) {
        return (EraShifterBlockEntity) level.getBlockEntity(pos);
    }

    private void resetEra() {
        server((level, player) -> {
            place(player, level, ERA.getX() + 0.5, ERA.getY(), ERA.getZ() + 4.5, 180.0f, 20.0f);
            player.getInventory().clearContent();
            for (BlockPos p : BlockPos.betweenClosed(at(-8, -1, -8), at(8, 17, 8))) {
                if (level.getBlockEntity(p) instanceof Container container) container.clearContent();
                if (level.getBlockEntity(p) instanceof EraShifterBlockEntity shifter) shifter.credit().clear();
                put(level, p, p.getY() == ERA.getY() - 1 ? Blocks.SMOOTH_STONE.defaultBlockState()
                        : Blocks.AIR.defaultBlockState());
            }
            level.getEntitiesOfClass(ItemEntity.class, new AABB(ERA).inflate(20)).forEach(Entity::discard);
        });
        context.waitTicks(2);
    }

    private static void shifter(ServerLevel level, ServerPlayer player, BlockPos pos, GameType placedIn, EraRegion region) {
        GameType mode = player.gameMode();
        player.setGameMode(placedIn);
        level.setBlockAndUpdate(pos, ModRegistry.ERA_SHIFTER_BLOCK.defaultBlockState());
        shifterAt(level, pos).setPlacer(player);
        shifterAt(level, pos).apply(region, false);
        player.setGameMode(mode);
    }

    private static void build(ServerLevel level, BlockPos center, EraRegion region, Map<BlockPos, BlockState> blocks) {
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int i = 0; i < region.volume(); i++) {
            region.position(center, i, p);
            if (!level.getBlockState(p).hasBlockEntity()) {
                put(level, p, blocks.getOrDefault(p, Blocks.AIR.defaultBlockState()));
            }
        }
    }

    private static Map<BlockPos, BlockState> layer(int y, Block block) {
        Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) blocks.put(at(x, y, z), block.defaultBlockState());
        }
        return blocks;
    }

    private static void stock(ServerLevel level, BlockPos pos, ItemStack stack) {
        put(level, pos, Blocks.CHEST.defaultBlockState());
        ((Container) level.getBlockEntity(pos)).setItem(0, stack);
    }

    private static void add(Map<Item, Integer> count, Item item, int amount) {
        if (amount > 0 && item != Items.AIR) count.merge(item, amount, Integer::sum);
    }

    /** Every item around the shifters: as blocks, in containers, loose, carried and in their ledgers. */
    private Map<Item, Integer> materials() {
        return compute((level, player) -> {
            Map<Item, Integer> count = new HashMap<>();
            for (BlockPos p : BlockPos.betweenClosed(at(-8, -1, -8), at(8, 17, 8))) {
                BlockState state = level.getBlockState(p);
                if (!state.isAir()) add(count, state.getBlock().asItem(), EraRules.count(state));
                if (level.getBlockEntity(p) instanceof Container container) {
                    for (int i = 0; i < container.getContainerSize(); i++) {
                        add(count, container.getItem(i).getItem(), container.getItem(i).getCount());
                    }
                }
                if (level.getBlockEntity(p) instanceof EraShifterBlockEntity shifter) {
                    shifter.credit().entries().forEach((item, amount) -> add(count, item, amount));
                }
            }
            level.getEntitiesOfClass(ItemEntity.class, new AABB(ERA).inflate(24))
                    .forEach(item -> add(count, item.getItem().getItem(), item.getItem().getCount()));
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                ItemStack stack = player.getInventory().getItem(i);
                add(count, stack.getItem(), stack.getCount());
            }
            return count;
        });
    }

    private void shift(BlockPos pos) {
        server((level, player) -> shifterAt(level, pos).shift(level));
    }

    private void finishSweep(BlockPos pos) {
        check(await(() -> compute((level, player) -> !shifterAt(level, pos).sweeping()), 100), "the sweep never ended");
        context.waitTicks(2);
    }

    private int count(BlockPos center, EraRegion region, Block block) {
        return compute((level, player) -> {
            int found = 0;
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            for (int i = 0; i < region.volume(); i++) {
                if (level.getBlockState(region.position(center, i, p)).is(block)) found++;
            }
            return found;
        });
    }

    /** A Survival shifter whose era is a floor of stone bricks, with a floor of planks standing. */
    private Map<Item, Integer> bricksForPlanks() {
        resetEra();
        server((level, player) -> {
            shifter(level, player, SHIFTER, GameType.SURVIVAL, REGION);
            build(level, SHIFTER, REGION, layer(1, Blocks.STONE_BRICKS));
            shifterAt(level, SHIFTER).save(player);
            build(level, SHIFTER, REGION, layer(2, Blocks.OAK_PLANKS));
            stock(level, CHEST, new ItemStack(Items.STONE_BRICKS, 64));
        });
        context.waitTicks(2);
        return materials();
    }

    private void testEra() {
        // The chest two blocks further north than the shifter's neighbour in the shared-chest case
        server((level, player) -> player.setGameMode(GameType.CREATIVE));
        arena(ERA, 8, 8, 8, 8, 10);
        testEraDelicate();
        testEraDepot();
        testEraDisturbed();
        testEraUnloaded();
    }

    private void testEraDelicate() {
        resetEra();
        stand(ERA.offset(6, 0, 3), 90.0f, 20.0f);
        Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
        BlockState door = Blocks.OAK_DOOR.defaultBlockState();
        blocks.put(at(2, 0, 2), door);
        blocks.put(at(2, 1, 2), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        BlockState bed = Blocks.BED.red().defaultBlockState().setValue(BedBlock.FACING, Direction.EAST);
        blocks.put(at(-1, 0, -2), bed);
        blocks.put(at(0, 0, -2), bed.setValue(BedBlock.PART, BedPart.HEAD));
        blocks.put(at(-2, 0, 0), Blocks.STONE.defaultBlockState());
        blocks.put(at(-2, 1, 0), Blocks.TORCH.defaultBlockState());
        blocks.put(at(-1, 0, 0), Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.EAST));
        blocks.put(at(1, 0, 0), Blocks.RAIL.defaultBlockState());
        blocks.put(at(0, 2, 0), Blocks.SAND.defaultBlockState());
        blocks.put(at(0, 0, 2), Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true));
        server((level, player) -> {
            shifter(level, player, SHIFTER.south(3), GameType.CREATIVE, new EraRegion(3, 4, 0));
            shifterAt(level, SHIFTER.south(3)).save(player);
        });
        BlockPos center = SHIFTER.south(3);
        // Shifter outside the built area's centre, so the region has to reach back to it
        Map<BlockPos, BlockState> moved = new LinkedHashMap<>();
        blocks.forEach((pos, state) -> moved.put(pos.south(3), state));
        server((level, player) -> build(level, center, new EraRegion(3, 4, 0), moved));
        context.waitTicks(3);
        for (int i = 0; i < 2; i++) {
            shift(center);
            finishSweep(center);
            context.waitTicks(10);
            boolean restored = i == 1;
            server((level, player) -> {
                for (Map.Entry<BlockPos, BlockState> entry : moved.entrySet()) {
                    BlockState expected = !restored ? Blocks.AIR.defaultBlockState()
                            : entry.getValue().hasProperty(BlockStateProperties.WATERLOGGED)
                            ? entry.getValue().setValue(BlockStateProperties.WATERLOGGED, false) : entry.getValue();
                    BlockState found = level.getBlockState(entry.getKey());
                    // A ladder or rail may have no property to lose: compare the whole state
                    check(found == expected, "after shift, " + entry.getKey().subtract(center) + " is " + found
                            + " instead of " + expected);
                }
                AABB area = new AABB(center).inflate(8);
                check(level.getEntitiesOfClass(ItemEntity.class, area).isEmpty(), "a shift dropped items");
                for (BlockPos p : BlockPos.betweenClosed(center.offset(-4, 0, -4), center.offset(4, 4, 4))) {
                    check(level.getFluidState(p).isEmpty(), "water appeared at " + p.subtract(center));
                }
            });
        }
        server((level, player) -> level.setBlockAndUpdate(center, Blocks.AIR.defaultBlockState()));
    }

    private void testEraDepot() {
        // Two shifters on one chest with bricks enough for only one of them
        resetEra();
        EraRegion low = new EraRegion(2, 2, 2);
        EraRegion high = new EraRegion(2, 2, 6);
        server((level, player) -> {
            shifter(level, player, WEST, GameType.SURVIVAL, low);
            shifter(level, player, EAST, GameType.SURVIVAL, high);
            for (BlockPos pos : new BlockPos[] {WEST, EAST}) {
                EraRegion region = pos.equals(WEST) ? low : high;
                Map<BlockPos, BlockState> floor = new LinkedHashMap<>();
                for (int x = -2; x <= 2; x++) {
                    for (int z = -2; z <= 2; z++) {
                        floor.put(pos.offset(x, region.offset(), z), Blocks.STONE_BRICKS.defaultBlockState());
                    }
                }
                build(level, pos, region, floor);
                shifterAt(level, pos).save(player);
                build(level, pos, region, Map.of());
            }
            stock(level, SHARED_CHEST, new ItemStack(Items.STONE_BRICKS, 30));
        });
        Map<Item, Integer> total = materials();
        server((level, player) -> {
            shifterAt(level, WEST).shift(level);
            shifterAt(level, EAST).shift(level);
        });
        finishSweep(WEST);
        finishSweep(EAST);
        check(count(WEST, low, Blocks.STONE_BRICKS) == 25 && count(EAST, high, Blocks.STONE_BRICKS) == 0,
                "shared chest: " + count(WEST, low, Blocks.STONE_BRICKS) + " and " + count(EAST, high, Blocks.STONE_BRICKS));
        check(materials().equals(total), "shared chest changed the materials: " + total + " -> " + materials());

        // A full chest: what does not fit is dropped
        resetEra();
        server((level, player) -> {
            shifter(level, player, SHIFTER, GameType.SURVIVAL, REGION);
            shifterAt(level, SHIFTER).save(player);
            build(level, SHIFTER, REGION, layer(2, Blocks.OAK_PLANKS));
            level.setBlockAndUpdate(SHIFTER.north(), Blocks.CHEST.defaultBlockState());
            Container chest = (Container) level.getBlockEntity(SHIFTER.north());
            for (int i = 0; i < chest.getContainerSize(); i++) chest.setItem(i, new ItemStack(Items.DIRT, 64));
        });
        total = materials();
        shift(SHIFTER);
        finishSweep(SHIFTER);
        check(materials().equals(total), "a full chest lost or made items: " + total + " -> " + materials());
        server((level, player) -> check(level.getEntitiesOfClass(ItemEntity.class, new AABB(ERA).inflate(12)).stream()
                .filter(item -> item.getItem().is(Items.OAK_PLANKS)).mapToInt(item -> item.getItem().getCount()).sum()
                >= 24, "the overflow was not dropped"));

        // A hopper draining the chest while the sweep runs
        bricksForPlanks();
        sp.getServer().runCommand("tick freeze");
        context.waitTicks(2);
        server((level, player) -> level.setBlockAndUpdate(CHEST.below(), Blocks.HOPPER.defaultBlockState()));
        total = materials();
        shift(SHIFTER);
        sp.getServer().runCommand("tick unfreeze");
        finishSweep(SHIFTER);
        context.waitTicks(20);
        check(count(SHIFTER, REGION, Blocks.STONE_BRICKS) == 25, "the drained sweep did not build");
        Map<Item, Integer> now = materials();
        check(now.equals(total), "a draining hopper changed the materials: " + total + " -> " + now);
    }

    private void testEraDisturbed() {
        // Pocket Watch undo after a shift
        bricksForPlanks();
        context.waitTicks(30);
        server((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().setItem(0, new ItemStack(Items.GLASS, 8));
            player.getInventory().setItem(1, new ItemStack(Items.IRON_PICKAXE));
        });
        context.waitTicks(3);
        Map<Item, Integer> total = materials();
        server((level, player) -> {
            player.getInventory().setSelectedSlot(0);
            player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(at(0, -1, 2)).add(0.0, 0.5, 0.0), Direction.UP, at(0, -1, 2), false));
            check(level.getBlockState(at(0, 0, 2)).is(Blocks.GLASS), "precondition: glass not placed");
        });
        context.waitTicks(3);
        server((level, player) -> {
            player.getInventory().setSelectedSlot(1);
            check(player.gameMode.destroyBlock(at(0, 2, 2)), "precondition: planks not mined");
        });
        context.waitTicks(20);
        shift(SHIFTER);
        finishSweep(SHIFTER);
        server((level, player) -> check(PocketWatchRewinder.start(player) == PocketWatchRewinder.Result.STARTED,
                "the watch did not start"));
        context.waitTicks(3);
        check(await(() -> compute((level, player) -> !PocketWatchRewinder.isRewinding(player.getUUID())), 100),
                "the rewind never ended");
        context.waitTicks(10);
        server((level, player) -> check(level.getBlockState(at(0, 2, 2)).is(Blocks.OAK_PLANKS),
                "precondition: the watch undid nothing"));
        Map<Item, Integer> now = materials();
        check(now.equals(total), "a watch undo after a shift changed the materials: " + total + " -> " + now);
        server((level, player) -> player.setGameMode(GameType.CREATIVE));

        // TNT takes the shifter and half the region in the middle of a sweep
        total = bricksForPlanks();
        sp.getServer().runCommand("tick freeze");
        context.waitTicks(2);
        shift(SHIFTER);
        sp.getServer().runCommand("tick step 1");
        context.waitTicks(6);
        server((level, player) -> {
            check(shifterAt(level, SHIFTER).sweeping() && !shifterAt(level, SHIFTER).credit().isEmpty(),
                    "precondition: not in the middle of a sweep");
            level.explode(null, ERA.getX() + 0.5, ERA.getY() + 1.5, ERA.getZ() + 0.5, 4.0f, Level.ExplosionInteraction.TNT);
            check(level.getBlockState(SHIFTER).isAir(), "precondition: the shifter survived");
        });
        sp.getServer().runCommand("tick unfreeze");
        context.waitTicks(5);
        now = materials();
        for (Item item : new Item[] {Items.STONE_BRICKS, Items.OAK_PLANKS}) {
            check(now.getOrDefault(item, 0).equals(total.get(item)),
                    "TNT mid-sweep: " + item + " " + total.get(item) + " -> " + now.get(item));
        }

        // The whole region inside a Stasis field
        total = bricksForPlanks();
        String[] field = new String[1];
        server((level, player) -> field[0] = ChronoFieldManager.get(level).createTemporarySphereField(
                "v18e_era_", Vec3.atCenterOf(ERA), 8.0, TimeMode.STASIS, 0.0, 1200, null).getId());
        context.waitTicks(5);
        shift(SHIFTER);
        finishSweep(SHIFTER);
        check(count(SHIFTER, REGION, Blocks.STONE_BRICKS) == 25 && count(SHIFTER, REGION, Blocks.OAK_PLANKS) == 0,
                "a shifter in Stasis did not finish");
        check(materials().equals(total), "a sweep in Stasis changed the materials: " + total + " -> " + materials());
        removeField(field[0]);

        // Switched off in the config
        total = bricksForPlanks();
        MockPlayer[] mock = new MockPlayer[1];
        server((level, player) -> {
            mock[0] = MockPlayer.join(level.getServer(), UUID.randomUUID());
            mock[0].player.setGameMode(GameType.CREATIVE);
            place(mock[0].player, level, ERA.getX() + 4.5, ERA.getY(), ERA.getZ() + 0.5, 0.0f, 0.0f);
        });
        context.waitTicks(10);
        ChronoFieldConfig.get().enableEraShifter = false;
        try {
            server((level, player) -> {
                mock[0].forget();
                shifterAt(level, SHIFTER).shift(level);
                check(!shifterAt(level, SHIFTER).sweeping(), "a disabled shifter swept");
            });
            context.waitTicks(3);
            server((level, player) -> {
                mock[0].received(EchoStepPayload.class);
                check(mock[0].chat.stream().anyMatch(message -> message.getContents() instanceof TranslatableContents text
                        && text.getKey().equals("message.chronofield.era_disabled")), "no message: " + mock[0].chat);
                mock[0].leave();
            });
        } finally {
            ChronoFieldConfig.get().enableEraShifter = true;
        }
        check(materials().equals(total), "a disabled shifter changed the materials");
    }

    private void testEraUnloaded() {
        // Unloaded in the middle of a sweep, then loaded again. The blocks to swap are high up, so the sweep
        // is still far below them when the chunk goes.
        resetEra();
        EraRegion tall = new EraRegion(2, 16, 0);
        server((level, player) -> {
            shifter(level, player, SHIFTER, GameType.SURVIVAL, tall);
            build(level, SHIFTER, tall, layer(13, Blocks.STONE_BRICKS));
            shifterAt(level, SHIFTER).save(player);
            build(level, SHIFTER, tall, layer(14, Blocks.OAK_PLANKS));
            stock(level, CHEST, new ItemStack(Items.STONE_BRICKS, 64));
        });
        context.waitTicks(2);
        Map<Item, Integer> total = materials();
        shift(SHIFTER);
        stand(ERA.offset(640, 5, 0), 0.0f, 0.0f);
        check(await(() -> compute((level, player) -> !chunkLoaded(level, SHIFTER)), 200), "the shifter stayed loaded");
        // Reading it loads the chunk without letting it tick
        server((level, player) -> {
            level.getChunk(SHIFTER);
            EraShifterBlockEntity shifter = shifterAt(level, SHIFTER);
            check(shifter.sweeping() && shifter.cursor() < 13 * tall.layerArea(),
                    "precondition: the sweep was over before the unload, at " + shifter.cursor());
        });
        stand(ERA.south(4), 180.0f, 20.0f);
        context.waitTicks(20);
        finishSweep(SHIFTER);
        check(count(SHIFTER, tall, Blocks.STONE_BRICKS) == 25 && count(SHIFTER, tall, Blocks.OAK_PLANKS) == 0,
                "the sweep did not resume after a reload");
        check(materials().equals(total), "unloading mid-sweep changed the materials: " + total + " -> " + materials());

        // A region reaching into a chunk that is not loaded. The era comes from a shifter saved elsewhere,
        // as one can only be saved with everything loaded.
        BlockPos lonely = new BlockPos(4815, 80, 4808);
        server((level, player) -> {
            shifter(level, player, SHIFTER, GameType.CREATIVE, new EraRegion(3, 2, 1));
            shifterAt(level, SHIFTER).save(player);
            CompoundTag saved = shifterAt(level, SHIFTER).saveWithFullMetadata(level.registryAccess());
            level.getChunk(lonely);
            // No neighbour updates: they would load the chunk next door
            put(level, lonely, ModRegistry.ERA_SHIFTER_BLOCK.defaultBlockState());
            EraShifterBlockEntity shifter = shifterAt(level, lonely);
            shifter.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), saved));
            check(shifter.era() != null && !level.hasChunk((lonely.getX() + 1) >> 4, lonely.getZ() >> 4),
                    "precondition: no era, or the neighbour is loaded");
            shifter.shift(level);
            check(!shifter.sweeping(), "a sweep started across an unloaded chunk");
            shifter.save(player);
            check(!level.hasChunk((lonely.getX() + 1) >> 4, lonely.getZ() >> 4), "the shifter loaded the neighbour chunk");
            put(level, lonely, Blocks.AIR.defaultBlockState());
            put(level, SHIFTER, Blocks.AIR.defaultBlockState());
        });
    }

    // ---- F2: Phase Block ----

    private static final BlockPos PHASE = new BlockPos(5000, 80, 5000);

    private static BlockState open() {
        return ModRegistry.PHASE_BLOCK.defaultBlockState();
    }

    private static BlockState closed() {
        return open().setValue(PhaseBlock.PHASE, PhaseBlock.Phase.NORMAL).setValue(PhaseBlock.SOLID, true);
    }

    private void testPhase() {
        server((level, player) -> player.setGameMode(GameType.CREATIVE));
        arena(PHASE, 10, 10, 10, 10, 8);
        stand(PHASE.offset(8, 0, -8), 0.0f, 0.0f);

        // A husk walks through an open doorway and not through a closed one
        for (boolean passable : new boolean[] {true, false}) {
            server((level, player) -> {
                for (int x = -10; x <= 10; x++) {
                    for (int y = 0; y < 3; y++) {
                        put(level, PHASE.offset(x, y, 0), x == 0 && y < 2
                                ? (passable ? open() : closed()) : Blocks.STONE.defaultBlockState());
                    }
                }
            });
            UUID walker = spawn(EntityTypes.HUSK, PHASE.getX() + 0.5, PHASE.getY(), PHASE.getZ() - 3.5, false);
            context.waitTicks(5);
            boolean through = false;
            for (int i = 0; i < (passable ? 15 : 5) && !through; i++) {
                server((level, player) -> ((Mob) level.getEntity(walker)).getNavigation()
                        .moveTo(PHASE.getX() + 0.5, PHASE.getY(), PHASE.getZ() + 3.5, 1.0));
                context.waitTicks(10);
                through = compute((level, player) -> level.getEntity(walker).getZ() > PHASE.getZ() + 1.0);
            }
            check(through == passable, "a husk went through a " + (passable ? "open: " : "closed: ") + through);
            discardMobs(PHASE);
        }
        server((level, player) -> floor(level, PHASE, 10, 1, 10, 1, 3));

        // A piston cannot push it, and water neither washes it away nor runs through it
        BlockPos open = PHASE.offset(-2, 0, 0);
        BlockPos shut = PHASE.offset(2, 0, 0);
        server((level, player) -> {
            level.setBlock(open, open(), Block.UPDATE_ALL);
            level.setBlock(shut, closed(), Block.UPDATE_ALL);
            for (BlockPos pos : new BlockPos[] {open, shut}) {
                level.setBlock(pos.north(), Blocks.PISTON.defaultBlockState()
                        .setValue(PistonBaseBlock.FACING, Direction.SOUTH), Block.UPDATE_ALL);
                level.setBlock(pos.north(2), Blocks.REDSTONE_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
            }
        });
        context.waitTicks(10);
        server((level, player) -> {
            for (BlockPos pos : new BlockPos[] {open, shut}) {
                check(level.getBlockState(pos).is(ModRegistry.PHASE_BLOCK) && level.getBlockState(pos.south()).isAir()
                        && !level.getBlockState(pos.north()).getValue(PistonBaseBlock.EXTENDED), "a piston moved a phase block");
                level.setBlock(pos.north(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                level.setBlock(pos.north(2), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            }
            level.setBlock(open.east(), Blocks.WATER.defaultBlockState(), Block.UPDATE_ALL);
            level.setBlock(shut.west(), Blocks.WATER.defaultBlockState(), Block.UPDATE_ALL);
            level.setBlock(open.above(), Blocks.WATER.defaultBlockState(), Block.UPDATE_ALL);
        });
        context.waitTicks(30);
        server((level, player) -> {
            for (BlockPos pos : new BlockPos[] {open, shut}) {
                check(level.getBlockState(pos).is(ModRegistry.PHASE_BLOCK) && level.getFluidState(pos).isEmpty(),
                        "water took a phase block: " + level.getBlockState(pos));
            }
            check(!level.getFluidState(open.east().south()).isEmpty(), "precondition: the water did not flow");
            floor(level, PHASE, 10, 10, 10, 10, 3);
        });

        // Unloaded while solid; the field is gone by the time it loads again
        String[] field = new String[1];
        BlockPos kept = PHASE.offset(0, 1, 3);
        server((level, player) -> {
            put(level, kept, open());
            field[0] = ChronoFieldManager.get(level).createTemporarySphereField(
                    "v18e_phase_", Vec3.atCenterOf(kept), 3.0, TimeMode.STASIS, 0.0, 2000, player.getUUID()).getId();
        });
        check(await(() -> solid(kept), 10), "precondition: not solid in Stasis");
        stand(PHASE.offset(640, 5, 0), 0.0f, 0.0f);
        check(await(() -> compute((level, player) -> !chunkLoaded(level, kept)), 200), "the phase block stayed loaded");
        server((level, player) -> ChronoFieldManager.get(level).removeField(field[0]));
        stand(PHASE.offset(8, 0, -8), 0.0f, 0.0f);
        context.waitTicks(20);
        check(await(() -> !solid(kept), 40), "a reloaded phase block kept its old state");

        // Hundreds closing at once around a player
        BlockPos middle = PHASE.offset(0, 0, -4);
        server((level, player) -> {
            put(level, kept, Blocks.AIR.defaultBlockState());
            place(player, level, middle.getX() + 0.5, middle.getY(), middle.getZ() + 0.5, 0.0f, 0.0f);
            player.setGameMode(GameType.SURVIVAL);
            player.setHealth(player.getMaxHealth());
        });
        context.waitTicks(5);
        server((level, player) -> {
            for (BlockPos p : BlockPos.betweenClosed(middle.offset(-4, 0, -4), middle.offset(3, 4, 3))) {
                put(level, p, open());
            }
            field[0] = ChronoFieldManager.get(level).createTemporarySphereField(
                    "v18e_phase_", Vec3.atCenterOf(middle), 12.0, TimeMode.STASIS, 0.0, 2000, player.getUUID()).getId();
        });
        context.waitTicks(10);
        server((level, player) -> {
            int shutCount = 0;
            for (BlockPos p : BlockPos.betweenClosed(middle.offset(-4, 0, -4), middle.offset(3, 4, 3))) {
                if (level.getBlockState(p).getValue(PhaseBlock.SOLID)) shutCount++;
            }
            check(shutCount == 318, "expected all but the two the player is in to close: " + shutCount + " of 320");
            check(player.getHealth() == player.getMaxHealth()
                    && player.position().distanceTo(Vec3.atBottomCenterOf(middle)) < 0.1, "the player was hurt or moved");
            ChronoFieldManager.get(level).removeField(field[0]);
        });
        context.waitTicks(10);
        server((level, player) -> {
            floor(level, PHASE, 10, 10, 10, 10, 6);
            player.setGameMode(GameType.CREATIVE);
        });
    }

    private boolean solid(BlockPos pos) {
        return compute((level, player) -> level.getBlockState(pos).getValue(PhaseBlock.SOLID));
    }

    // ---- F1: Field offset ----

    private static final BlockPos OFFSET = new BlockPos(6014, 80, 6008);

    private static void configure(ServerLevel level, ServerPlayer player, BlockPos pos, TimeMode mode, Vec3i offset) {
        ChronoField field = fieldAt(level, pos);
        ((ChronoAnchorBlockEntity) level.getBlockEntity(pos)).handleConfigUpdate(player, new UpdateAnchorPayload(
                pos, mode, field.getShape(), field.getRadius(), 0.0, field.getExemptionMode(), 0, true,
                200, 600, -1.0, false, 0, 1, field.getVisibility(), field.getFilterMode(), List.of(),
                0.0, 2.0, 60, offset, UpdateAnchorPayload.Action.APPLY_SETTINGS));
    }

    private static ChronoField fieldAt(ServerLevel level, BlockPos pos) {
        return ChronoFieldManager.get(level).getField(ChronoAnchorBlockEntity.defaultFieldId(pos));
    }

    private void testOffset() {
        server((level, player) -> player.setGameMode(GameType.CREATIVE));
        arena(OFFSET, 6, 6, 14, 6, 4);
        stand(OFFSET.offset(0, 0, -4), 0.0f, 0.0f);
        server((level, player) -> {
            level.setBlock(OFFSET, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
            ((ChronoAnchorBlockEntity) level.getBlockEntity(OFFSET)).initializeField(level, player);

            // What an older save holds: no offset of its own, and maybe no anchor
            CompoundTag old = fieldAt(level, OFFSET).saveToTag();
            check(ChronoField.loadFromTag(old).getAnchorOffset().equals(Vec3i.ZERO), "an old field is not centred");
            old.remove("AnchorPos");
            old.remove("AnchorX");
            old.remove("AnchorY");
            old.remove("AnchorZ");
            ChronoField bare = ChronoField.loadFromTag(old);
            check(bare.getAnchorOffset().equals(Vec3i.ZERO)
                    && bare.getCenter().equals(Vec3.atCenterOf(OFFSET)), "a field without an anchor moved");

            configure(level, player, OFFSET, TimeMode.STASIS, new Vec3i(5, 0, 0));
        });
        UUID cow = spawn(EntityTypes.COW, OFFSET.getX() + 9.5, OFFSET.getY(), OFFSET.getZ() + 0.5, true);
        context.waitTicks(10);
        check(ticksRun(cow, 10) == 0, "precondition: the cow over the chunk border is not frozen");
        stand(OFFSET.offset(640, 5, 0), 0.0f, 0.0f);
        check(await(() -> compute((level, player) -> !chunkLoaded(level, OFFSET) && level.getEntity(cow) == null), 200),
                "the field's chunks stayed loaded");
        stand(OFFSET.offset(0, 0, -4), 0.0f, 0.0f);
        check(await(() -> compute((level, player) -> level.getEntity(cow) != null), 100), "the cow did not load");
        context.waitTicks(20);
        check(ticksRun(cow, 10) == 0, "an offset field stopped working after a reload");
        server((level, player) -> {
            ChronoField field = fieldAt(level, OFFSET);
            check(field.getAnchorOffset().equals(new Vec3i(5, 0, 0)), "offset after reload: " + field.getAnchorOffset());

            // A caliper box replaces the offset sphere; its offset is then derived from the box
            ChronoAnchorBlockEntity anchor = (ChronoAnchorBlockEntity) level.getBlockEntity(OFFSET);
            anchor.applyCustomBoxBounds(level, OFFSET.offset(2, 0, -2), OFFSET.offset(8, 3, 2), player);
            AABB box = field.getBoundingBox();
            configure(level, player, OFFSET, TimeMode.STASIS, field.getAnchorOffset());
            check(field.getBoundingBox().equals(box), "Done on a caliper box moved it: " + field.getBoundingBox());
            configure(level, player, OFFSET, TimeMode.STASIS, Vec3i.ZERO);
            AABB centred = field.getBoundingBox();
            check(centred.getXsize() == box.getXsize() && field.contains(OFFSET),
                    "offset 0 did not bring the box over the anchor: " + centred);
            ChronoFieldManager.get(level).removeField(field.getId());
            level.setBlock(OFFSET, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        });
        discardMobs(OFFSET);
    }

    // ---- Serverbound payloads ----

    private static final BlockPos NET = new BlockPos(7000, 80, 7000);

    /** Through the codec, as the bytes of a real client would arrive. */
    private static <T extends net.minecraft.network.protocol.common.custom.CustomPacketPayload> void send(
            MockPlayer mock, StreamCodec<RegistryFriendlyByteBuf, T> codec, T payload) {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(),
                mock.player.level().registryAccess());
        codec.encode(buf, payload);
        ModNetworking.clearRateLimits();
        mock.send(codec.decode(buf));
        buf.release();
    }

    private void testPayloads() {
        server((level, player) -> player.setGameMode(GameType.CREATIVE));
        arena(NET, 8, 8, 8, 8, 4);
        BlockPos anchor = NET.offset(2, 0, 2);
        BlockPos gate = NET.offset(-2, 0, 2);
        BlockPos finish = NET.offset(-2, 0, -2);
        BlockPos era = NET.offset(2, 0, -2);
        BlockPos stone = NET.offset(0, 0, 3);
        MockPlayer[] mock = new MockPlayer[1];
        server((level, player) -> {
            mock[0] = MockPlayer.join(level.getServer(), UUID.randomUUID());
            mock[0].player.setGameMode(GameType.CREATIVE);
            place(mock[0].player, level, NET.getX() + 0.5, NET.getY(), NET.getZ() + 0.5, 0.0f, 0.0f);
            level.setBlock(stone, Blocks.STONE.defaultBlockState(), Block.UPDATE_ALL);
            level.setBlock(anchor, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
            ((ChronoAnchorBlockEntity) level.getBlockEntity(anchor)).initializeField(level, mock[0].player);
            level.setBlock(gate, gateState(), Block.UPDATE_ALL);
            level.setBlock(finish, gateState(), Block.UPDATE_ALL);
            ChronoGateBlockEntity.pair(gateAt(level, gate), gateAt(level, finish));
            gateAt(level, gate).setOwner(mock[0].player.getUUID());
            gateAt(level, finish).setOwner(mock[0].player.getUUID());
            level.setBlock(era, ModRegistry.ERA_SHIFTER_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
            shifterAt(level, era).setPlacer(mock[0].player);
        });
        context.waitTicks(5);

        server((level, player) -> {
            double[] doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MAX_VALUE,
                    -Double.MAX_VALUE};
            int[] ints = {Integer.MIN_VALUE, Integer.MAX_VALUE, -1, 0};
            ChronoField field = fieldAt(level, anchor);
            int maxRadius = ChronoFieldConfig.get().maxCreativeRadius;
            for (double d : doubles) {
                for (int n : ints) {
                    for (UpdateAnchorPayload.Action action : UpdateAnchorPayload.Action.values()) {
                        for (FieldShape shape : FieldShape.values()) {
                            send(mock[0], UpdateAnchorPayload.STREAM_CODEC, new UpdateAnchorPayload(anchor,
                                    TimeMode.values()[Math.floorMod(n, TimeMode.values().length)], shape, d, d,
                                    field.getExemptionMode(), n, true, n, n, d, true, n, n, field.getVisibility(),
                                    field.getFilterMode(), List.of(), d, d, n, new Vec3i(n, n, n), action));
                        }
                    }
                    AABB box = field.getBoundingBox();
                    check(Double.isFinite(field.getRadius()) && field.getRadius() <= maxRadius
                            && Double.isFinite(box.minX + box.maxY + box.maxZ) && box.getXsize() <= maxRadius * 2.0
                            && Double.isFinite(field.getConfiguredTimeScale()) && Double.isFinite(field.getRewindSpeed())
                            && Double.isFinite(field.getPulseScaleA()) && Double.isFinite(field.getPulseScaleB())
                            && field.contains(anchor), "an extreme anchor update left radius " + field.getRadius()
                            + ", box " + box + ", scale " + field.getConfiguredTimeScale() + " for " + d + "/" + n);
                }
            }
            field.getLoopRecorder().stop(level);
            field.setMode(TimeMode.DILATION);

            for (int n : ints) {
                for (UpdateEraPayload.Action action : UpdateEraPayload.Action.values()) {
                    send(mock[0], UpdateEraPayload.STREAM_CODEC, new UpdateEraPayload(era, action,
                            new EraRegion(n, n, n), true));
                    EraRegion region = shifterAt(level, era).region();
                    check(region.radius() >= 1 && region.radius() <= 16 && region.height() >= 1
                            && region.height() <= 32 && Math.abs(region.offset()) <= 16, "era region " + region);
                }
            }
            // A sweep an extreme Shift started must not make the later region change a no-op
            shifterAt(level, era).stopSweep();
            for (int n : ints) {
                send(mock[0], UpdateGatePayload.STREAM_CODEC, new UpdateGatePayload(gate,
                        new GateSettings(true, true, true, true, true, n), true));
                int width = gateAt(level, gate).settings().width();
                check(width >= GateSettings.MIN_WIDTH && width <= GateSettings.MAX_WIDTH, "gate width " + width);
            }

            // Wrong block, far away, outside the world: nothing may happen
            GateSettings gateBefore = gateAt(level, gate).settings();
            EraRegion eraBefore = shifterAt(level, era).region();
            double radiusBefore = field.getRadius();
            GateSettings other = new GateSettings(false, false, false, false, false, 9);
            List<BlockPos> wrong = List.of(stone, NET.above(2), new BlockPos(30_000_000, 80, 30_000_000),
                    new BlockPos(Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE),
                    new BlockPos(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE), new BlockPos(0, 5000, 0));
            for (BlockPos pos : wrong) {
                sendAll(mock[0], field, pos, pos, pos, other);
            }
            // Every packet at another kind of block
            sendAll(mock[0], field, gate, era, anchor, other);
            check(gateAt(level, gate).settings().equals(gateBefore) && shifterAt(level, era).region().equals(eraBefore)
                    && field.getRadius() == radiusBefore && level.getBlockState(stone).is(Blocks.STONE),
                    "a packet aimed at the wrong place changed something");

            // And the same packets do arrive when aimed properly
            sendAll(mock[0], field, anchor, gate, era, other);
            check(gateAt(level, gate).settings().width() == 9 && shifterAt(level, era).region().radius() == 3
                    && field.getRadius() == 5.0, "precondition: the packets do not reach their blocks");

            for (int i = 0; i < 50; i++) {
                mock[0].send(ReleaseDelayedPayload.INSTANCE);
                mock[0].send(EchoStepPayload.INSTANCE);
            }
        });
        context.waitTicks(20);
        server((level, player) -> {
            check(mock[0].player.isAlive() && level.getServer().getPlayerList().getPlayers().contains(mock[0].player),
                    "the sender was dropped");
            mock[0].leave();
            ChronoFieldManager.get(level).removeField(ChronoAnchorBlockEntity.defaultFieldId(anchor));
            for (BlockPos pos : new BlockPos[] {anchor, gate, finish, era, stone}) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            }
        });
    }

    private static void sendAll(MockPlayer mock, ChronoField field, BlockPos anchor, BlockPos gate, BlockPos era,
                                GateSettings settings) {
        send(mock, UpdateAnchorPayload.STREAM_CODEC, new UpdateAnchorPayload(anchor, TimeMode.DILATION, FieldShape.SPHERE,
                5.0, 0.5, field.getExemptionMode(), 0, true, 200, 600, -1.0, false, 0, 1, field.getVisibility(),
                field.getFilterMode(), List.of(), 0.0, 2.0, 60, Vec3i.ZERO, UpdateAnchorPayload.Action.APPLY_SETTINGS));
        send(mock, UpdateGatePayload.STREAM_CODEC, new UpdateGatePayload(gate, settings, false));
        send(mock, UpdateEraPayload.STREAM_CODEC, new UpdateEraPayload(era, UpdateEraPayload.Action.APPLY,
                new EraRegion(3, 3, 0), false));
    }
}
