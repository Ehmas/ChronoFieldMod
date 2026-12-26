package com.chronofield.gametest;

import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.InteractionHand;
import com.chronofield.network.GateReplayPayload;
import com.chronofield.client.GateIllusions;
import com.chronofield.block.ChronoGateBlockEntity;
import com.chronofield.block.EraShifterBlockEntity;
import com.chronofield.core.ChronoField;
import com.chronofield.core.EraRegion;
import com.chronofield.core.GateRecording;
import com.chronofield.feature.ChronoGates;
import com.chronofield.feature.SyncLinks;
import com.chronofield.loop.EchoPhantomEntity;
import net.minecraft.world.entity.LivingEntity;
import com.chronofield.ChronoFieldMod;
import com.chronofield.block.ChronoRecorderBlock;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.HeldProjectiles;
import com.chronofield.feature.HourglassBubbles;
import com.chronofield.feature.ProjectileHistory;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/**
 * Measures what the mod costs a server: tick time with and without many fields over a crowded area,
 * FieldSync traffic, field lookups, explosions in Stasis, held arrows,
 * and the collision hook of frozen fluids.
 * Prints the numbers and fails only on clearly bad ones, so a slow test machine does not fail it.
 */
@SuppressWarnings("UnstableApiUsage")
public class ChronoFieldPerfGameTest implements FabricClientGameTest {
    private static final int MOBS = 240;
    private static final int ITEMS = 120;
    private static final int FIELDS_PER_KIND = 10;

    private ClientGameTestContext context;
    private TestSingleplayerContext sp;
    private final List<String> failures = new ArrayList<>();
    private final List<String> report = new ArrayList<>();

    @Override
    public void runTest(ClientGameTestContext context) {
        String filter = System.getProperty("chronofield.testFilter", "").trim().toLowerCase(java.util.Locale.ROOT);
        if (!filter.isEmpty() && !"performance".contains(filter) && !filter.contains("perf")) return;
        this.context = context;
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            this.sp = world;
            context.waitTicks(40);
            if (!filter.equals("perfreplay")) run();
            replayedBlocks();
        }
        report.forEach(line -> ChronoFieldMod.LOGGER.info("[PerfTest] {}", line));
        if (!failures.isEmpty()) {
            throw new AssertionError("ChronoFieldPerfGameTest FAILED:\n - " + String.join("\n - ", failures));
        }
        ChronoFieldMod.LOGGER.info("[PerfTest] ALL CHECKS PASSED");
    }

    private void server(BiConsumer<ServerLevel, ServerPlayer> action) {
        sp.getServer().runOnServer(server -> {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            action.accept(player.level(), player);
        });
    }

    private <T> T compute(BiFunction<ServerLevel, ServerPlayer, T> action) {
        return sp.getServer().computeOnServer(server -> {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            return action.apply(player.level(), player);
        });
    }

    /** Mean and worst server tick time (ms) over the last 100 ticks. */
    private double[] tickTimes() {
        context.waitTicks(100);
        long[] nanos = compute((level, player) -> level.getServer().getTickTimesNanos().clone());
        double sum = 0, max = 0;
        for (long n : nanos) {
            sum += n / 1.0e6;
            max = Math.max(max, n / 1.0e6);
        }
        return new double[]{sum / nanos.length, max};
    }

    private void check(boolean ok, String message) {
        if (!ok) failures.add(message);
    }

    /** The largest replay there can be: every block of a 64 x 64 floor placed during one run. */
    private void replayedBlocks() {
        BlockPos start = compute((level, player) -> player.blockPosition().offset(900, 40, 900));
        BlockPos finish = start.east(40);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.teleportTo(start.getX() + 20.5, start.getY() + 20, start.getZ() + 0.5);
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
        });
        context.waitTicks(60);
        int side = 64;
        int duration = 200;
        server((level, player) -> {
            level.setBlock(start, ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState(), 2);
            level.setBlock(finish, ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState(), 2);
            ChronoGateBlockEntity.pair((ChronoGateBlockEntity) level.getBlockEntity(start),
                    (ChronoGateBlockEntity) level.getBlockEntity(finish));
            for (int i = 0; i < side * side; i++) {
                level.setBlock(start.offset(i % side - 12, -2, i / side - 32), Blocks.OAK_PLANKS.defaultBlockState(), 2);
            }
        });
        context.waitTicks(60);
        double[] idle = tickTimes();
        GateRecording run = new GateRecording("perf");
        for (int tick = 0; tick <= duration; tick += 2) {
            run.add(tick, new GateRecording.Pose(tick / 5.0f, 0, 0, 0, 0, 0, ""));
        }
        for (int i = 0; i < side * side; i++) {
            run.addChange(new GateRecording.Change(i * duration / (side * side), i % side - 12, -2, i / side - 32,
                    "minecraft:air", "minecraft:oak_planks"));
        }
        double startMs = compute((level, player) -> {
            ChronoGateBlockEntity gate = (ChronoGateBlockEntity) level.getBlockEntity(start);
            gate.store(run);
            long before = System.nanoTime();
            ChronoGates.toggleReplay(level, gate);
            return (System.nanoTime() - before) / 1.0e6;
        });
        double[] replay = tickTimes();
        double[] second = tickTimes();
        replay = new double[] {(replay[0] + second[0]) / 2, Math.max(replay[1], second[1])};
        report.add(String.format("replay of %d blocks: %.2f ms to start, %.2f ms/tick mean, %.2f ms worst (idle %.2f, %.2f)",
                run.changes().size(), startMs, replay[0], replay[1], idle[0], idle[1]));
        check(replay[0] < idle[0] + 2.0, String.format("a replay costs %.2f ms a tick", replay[0] - idle[0]));
        check(startMs < 50.0 && replay[1] < Math.max(50.0, idle[1] * 2), String.format("a replay stalls the server: %.2f, %.2f ms", startMs, replay[1]));
        server((level, player) -> ChronoGates.stopReplay(level, start));
        context.waitTicks(10);

        // The client's share: the start of a round, one step of it, and every tick with the whole picture up
        double[] client = context.computeOnClient(mc -> {
            BlockPos gate = start.above(100);
            List<GateReplayPayload.Cell> cells = new ArrayList<>();
            for (int i = 0; i < side * side; i++) {
                cells.add(new GateReplayPayload.Cell(start.offset(i % side - 12, -2, i / side - 32), Blocks.AIR.defaultBlockState()));
            }
            List<GateReplayPayload.Cell> step = cells.subList(0, 20).stream()
                    .map(cell -> new GateReplayPayload.Cell(cell.pos(), Blocks.OAK_PLANKS.defaultBlockState())).toList();
            double[] ms = new double[4];
            for (int i = 0; i < 10; i++) {
                long a = System.nanoTime();
                GateIllusions.handle(mc.level, new GateReplayPayload(gate, true, cells));
                long b = System.nanoTime();
                GateIllusions.handle(mc.level, new GateReplayPayload(gate, false, step));
                long c = System.nanoTime();
                for (int t = 0; t < 1000; t++) GateIllusions.tick(mc.level, mc.player);
                long d = System.nanoTime();
                GateIllusions.handle(mc.level, new GateReplayPayload(gate, true, List.of()));
                long e = System.nanoTime();
                ms[0] = Math.max(ms[0], (b - a) / 1.0e6);
                ms[1] += (c - b) / 1.0e7;
                ms[2] += (d - c) / 1.0e10;
                ms[3] = Math.max(ms[3], (e - d) / 1.0e6);
            }
            return ms;
        });
        report.add(String.format("client: %.2f ms worst to hide %d blocks, %.3f ms a step, %.4f ms a tick, %.2f ms worst to end",
                client[0], side * side, client[1], client[2], client[3]));
        check(client[0] < 50.0 && client[3] < 50.0, String.format("a round stalls the client: %.2f, %.2f ms", client[0], client[3]));
        check(client[2] < 0.05, String.format("illusions cost the client %.4f ms a tick", client[2]));

        // Recording: what a placed block costs a runner, taking turns with placing without a run; the first turns warm up
        double[] placing = new double[2];
        int turns = 12;
        int warmUp = 4;
        for (int turn = 0; turn < turns; turn++) {
            int running = turn % 2;
            double us = compute((level, player) -> {
                ChronoGates.forget(player.getUUID());
                if (running == 1) ChronoGates.startRun(level, (ChronoGateBlockEntity) level.getBlockEntity(start), player);
                ItemStack stack = new ItemStack(Items.STONE, 64);
                BlockPos at = start.offset(5, 5, 5);
                long nanos = 0;
                for (int i = 0; i < 1000; i++) {
                    long before = System.nanoTime();
                    player.gameMode.useItemOn(player, level, stack, InteractionHand.MAIN_HAND,
                            new BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false));
                    nanos += System.nanoTime() - before;
                    level.setBlock(at, Blocks.AIR.defaultBlockState(), 2);
                }
                return nanos / 1000.0 / 1000.0;
            });
            if (turn >= warmUp) placing[running] += us / ((turns - warmUp) / 2);
        }
        report.add(String.format("placing a block: %.2f us, %.2f us during a run", placing[0], placing[1]));
        check(placing[1] < placing[0] + 50.0, String.format("a run adds %.2f us to a placed block", placing[1] - placing[0]));
        server((level, player) -> ChronoGates.forget(player.getUUID()));
    }

    private void run() {
        BlockPos c = compute((level, player) -> player.blockPosition().offset(300, 0, 300));
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.teleportTo(c.getX() + 0.5, c.getY() + 12, c.getZ() - 30.5);
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
        });
        context.waitTicks(40);
        // A walled 48 x 48 pen full of animals, monsters and items
        server((level, player) -> {
            for (int dx = -26; dx <= 26; dx++) {
                for (int dz = -26; dz <= 26; dz++) {
                    level.setBlock(c.offset(dx, -1, dz), Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                    boolean wall = Math.abs(dx) == 26 || Math.abs(dz) == 26;
                    for (int dy = 0; dy <= 6; dy++) {
                        level.setBlock(c.offset(dx, dy, dz), wall && dy <= 2 ? Blocks.GLASS.defaultBlockState()
                                : Blocks.AIR.defaultBlockState(), 2);
                    }
                }
            }
            Random random = new Random(42);
            for (int i = 0; i < MOBS; i++) {
                Mob mob = (i % 3 == 0 ? EntityTypes.ZOMBIE : i % 3 == 1 ? EntityTypes.COW : EntityTypes.SHEEP)
                        .create(level, EntitySpawnReason.COMMAND);
                mob.setPos(c.getX() + random.nextInt(48) - 23.5, c.getY(), c.getZ() + random.nextInt(48) - 23.5);
                mob.setPersistenceRequired();
                level.addFreshEntity(mob);
            }
            for (int i = 0; i < ITEMS; i++) {
                ItemEntity item = new ItemEntity(level, c.getX() + random.nextInt(48) - 23.5, c.getY() + 1,
                        c.getZ() + random.nextInt(48) - 23.5, new ItemStack(i % 2 == 0 ? Items.COBBLESTONE : Items.WHEAT_SEEDS));
                item.setUnlimitedLifetime();
                level.addFreshEntity(item);
            }
        });
        context.waitTicks(200);

        double[] baseline = tickTimes();
        report.add(String.format("baseline, %d mobs + %d items, no fields: %.2f ms/tick mean, %.2f ms worst",
                MOBS, ITEMS, baseline[0], baseline[1]));

        // 40 fields over the pen: Stasis, slow, fast and plain 1x Dilation, plus sensors and recorders
        long syncBefore = compute((level, player) -> {
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            Random random = new Random(7);
            TimeMode[] modes = {TimeMode.STASIS, TimeMode.DILATION, TimeMode.DILATION, TimeMode.DILATION};
            double[] scales = {0.0, 0.5, 2.0, 1.0};
            for (int k = 0; k < modes.length; k++) {
                for (int i = 0; i < FIELDS_PER_KIND; i++) {
                    Vec3 at = new Vec3(c.getX() + random.nextInt(40) - 20, c.getY() + 1, c.getZ() + random.nextInt(40) - 20);
                    manager.createSphereField("perf_" + k + "_" + i, at, 5.0, modes[k], scales[k], true)
                            .setExemptionMode(ExemptionMode.ALL_PLAYERS);
                }
            }
            for (int i = 0; i < 30; i++) {
                level.setBlock(c.offset(-24 + i, 0, 24), ModRegistry.TEMPORAL_SENSOR_BLOCK.defaultBlockState(), 3);
            }
            return manager.getFieldSyncPacketsSent();
        });
        // Ten recorders taping a clock and playing it back
        server((level, player) -> {
            for (int i = 0; i < 10; i++) {
                BlockPos at = c.offset(-24 + i * 3, 0, -24);
                level.setBlock(at, ModRegistry.CHRONO_RECORDER_BLOCK.defaultBlockState()
                        .setValue(ChronoRecorderBlock.FACING, Direction.NORTH), 3);
                level.getBlockState(at).useWithoutItem(level, player,
                        new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false));
                level.setBlock(at.north(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
            }
        });
        context.waitTicks(30);
        server((level, player) -> {
            for (int i = 0; i < 10; i++) {
                BlockPos at = c.offset(-24 + i * 3, 0, -24);
                level.getBlockState(at).useWithoutItem(level, player,
                        new net.minecraft.world.phys.BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false));
            }
        });
        context.waitTicks(40);

        double[] withFields = tickTimes();
        long syncAfter = compute((level, player) -> ChronoFieldManager.get(level).getFieldSyncPacketsSent());
        report.add(String.format("with %d fields, 30 sensors, 10 recorders: %.2f ms/tick mean, %.2f ms worst (+%.2f ms)",
                FIELDS_PER_KIND * 4, withFields[0], withFields[1], withFields[0] - baseline[0]));
        check(withFields[0] < 30.0, String.format("mean tick %.2f ms with fields", withFields[0]));
        check(withFields[0] - baseline[0] < 15.0, String.format("fields add %.2f ms a tick", withFields[0] - baseline[0]));

        // FieldSync traffic over 200 ticks: only the 20 running Dilation fields go out every 2 ticks
        long syncStart = compute((level, player) -> ChronoFieldManager.get(level).getFieldSyncPacketsSent());
        context.waitTicks(200);
        long syncs = compute((level, player) -> ChronoFieldManager.get(level).getFieldSyncPacketsSent()) - syncStart;
        long oldScheme = (long) FIELDS_PER_KIND * 4 * 100;
        // Slow fields every round, the rest once a second plus once a second while their rewind history fills
        long expected = (long) FIELDS_PER_KIND * 100 + (long) FIELDS_PER_KIND * 3 * 10 + (long) FIELDS_PER_KIND * 2 * 10;
        report.add(String.format("FieldSync packets in 200 ticks, 1 player: %d (sending every field every 2 ticks: %d)",
                syncs, oldScheme));
        check(syncs <= expected + 40, "FieldSync traffic was not reduced: " + syncs + ", expected about " + expected);
        check(syncAfter > syncBefore, "no FieldSync at all");

        // Field lookups: what every entity, block tick and sensor pays
        double nsPerLookup = compute((level, player) -> {
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            Random random = new Random(1);
            int n = 200_000;
            int found = 0;
            long start = System.nanoTime();
            for (int i = 0; i < n; i++) {
                double x = c.getX() + random.nextDouble() * 64 - 32;
                double z = c.getZ() + random.nextDouble() * 64 - 32;
                if (manager.resolveAt(x, c.getY() + 1.0, z, null).primaryField() != null) found++;
            }
            long took = System.nanoTime() - start;
            return found >= 0 ? took / (double) n : 0;
        });
        report.add(String.format("field lookup among %d fields: %.0f ns", FIELDS_PER_KIND * 4, nsPerLookup));
        check(nsPerLookup < 5000, String.format("field lookup takes %.0f ns", nsPerLookup));

        server((level, player) -> {
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            for (int k = 0; k < 4; k++) {
                for (int i = 0; i < FIELDS_PER_KIND; i++) manager.removeField("perf_" + k + "_" + i);
            }
        });
        context.waitTicks(60);
        double[] baseline2 = tickTimes();
        report.add(String.format("baseline again after removing the fields: %.2f ms/tick mean, %.2f ms worst",
                baseline2[0], baseline2[1]));

        // Hourglass: a field moved every tick
        double[] hourglass = new double[1];
        server((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            HourglassBubbles.start(player);
        });
        hourglass[0] = tickTimes()[0];
        server((level, player) -> {
            HourglassBubbles.stop(level.getServer(), player.getUUID());
            player.setGameMode(GameType.CREATIVE);
        });
        report.add(String.format("hourglass bubble over the crowd: %.2f ms/tick mean", hourglass[0]));

        // Explosions: 40 TNT blasts in a stone block (plain baseline)
        BlockPos plainAt = c.offset(-400, 0, 0);
        server((level, player) -> player.teleportTo(plainAt.getX() + 0.5, plainAt.getY() + 20, plainAt.getZ() - 20.5));
        context.waitTicks(30);
        double plainBlast = compute((level, player) -> {
            for (BlockPos p : BlockPos.betweenClosed(plainAt.offset(-12, -8, -12), plainAt.offset(12, 8, 12))) {
                level.setBlock(p, Blocks.STONE.defaultBlockState(), 2);
            }
            long start = System.nanoTime();
            for (int i = 0; i < 40; i++) {
                level.explode(null, plainAt.getX() + (i % 5) * 4 - 8, plainAt.getY() + (i / 5 % 4) * 4 - 6,
                        plainAt.getZ() + (i / 20) * 6 - 3, 4.0f, Level.ExplosionInteraction.TNT);
            }
            return (System.nanoTime() - start) / 40.0 / 1.0e6;
        });
        server((level, player) -> level.getEntitiesOfClass(ItemEntity.class, new AABB(plainAt).inflate(30)).forEach(Entity::discard));
        report.add(String.format("TNT explosion in stone (plain): %.2f ms", plainBlast));

        // The same 40 blasts with half of the block in Stasis: the field's part waits, then goes off in one tick
        BlockPos frozenAt = c.offset(-520, 0, 0);
        server((level, player) -> player.teleportTo(frozenAt.getX() + 0.5, frozenAt.getY() + 20, frozenAt.getZ() - 20.5));
        context.waitTicks(30);
        double frozenBlast = compute((level, player) -> {
            for (BlockPos p : BlockPos.betweenClosed(frozenAt.offset(-12, -8, -12), frozenAt.offset(12, 8, 12))) {
                level.setBlock(p, Blocks.STONE.defaultBlockState(), 2);
            }
            ChronoFieldManager.get(level).createSphereField("perf_frozen", Vec3.atCenterOf(frozenAt.offset(6, 0, 0)), 7.0,
                    TimeMode.STASIS, 0.0, true);
            long start = System.nanoTime();
            for (int i = 0; i < 40; i++) {
                level.explode(null, frozenAt.getX() + (i % 5) * 4 - 8, frozenAt.getY() + (i / 5 % 4) * 4 - 6,
                        frozenAt.getZ() + (i / 20) * 6 - 3, 4.0f, Level.ExplosionInteraction.TNT);
            }
            return (System.nanoTime() - start) / 40.0 / 1.0e6;
        });
        int heldBlasts = compute((level, player) -> ChronoFieldManager.get(level).getFrozenExplosions().heldCount());
        server((level, player) -> ChronoFieldManager.get(level).removeField("perf_frozen"));
        double[] replay = tickTimes();
        server((level, player) -> level.getEntitiesOfClass(ItemEntity.class, new AABB(frozenAt).inflate(30)).forEach(Entity::discard));
        report.add(String.format("TNT explosion half in Stasis: %.2f ms (%d held); the tick they all go off: %.2f ms worst",
                frozenBlast, heldBlasts, replay[1]));
        check(heldBlasts > 0, "Stasis held no part of the blasts");
        check(frozenBlast < plainBlast * 3 + 2.0, String.format("Stasis makes explosions slow: %.2f ms", frozenBlast));
        check(replay[1] < 250.0, String.format("the held blasts took %.2f ms in one tick", replay[1]));

        // A player holding the most delayed arrows: what HeldProjectiles costs every tick
        double usPerHeldTick = compute((level, player) -> {
            ItemStack bow = new ItemStack(Items.BOW);
            bow.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(ModEnchantments.DELAY), 1);
            for (int i = 0; i < HeldProjectiles.MAX_PER_KIND; i++) {
                Arrow arrow = new Arrow(level, player, new ItemStack(Items.ARROW), bow);
                arrow.setPos(player.getX() + (i % 8) - 4, player.getEyeY() + 3 + i / 8, player.getZ() + 3);
                level.addFreshEntity(arrow);
                HeldProjectiles.onArrowShot(level, player, arrow);
            }
            long start = System.nanoTime();
            for (int i = 0; i < 1000; i++) HeldProjectiles.tick(level.getServer());
            return (System.nanoTime() - start) / 1000.0 / 1000.0;
        });
        server((level, player) -> HeldProjectiles.release(player, HeldProjectiles.Kind.DELAYED));
        report.add(String.format("%d delayed arrows held: %.2f us a tick", HeldProjectiles.MAX_PER_KIND, usPerHeldTick));
        check(usPerHeldTick < 200.0, String.format("held arrows take %.2f us a tick", usPerHeldTick));

        // Frozen fluids: every block collision of every moving entity passes their hook. A water block under the
        // player, with no Stasis anywhere, with Stasis far away, and frozen right there
        double[] collisionNs = compute((level, player) -> {
            BlockPos water = player.blockPosition().below(3);
            level.setBlock(water, Blocks.WATER.defaultBlockState(), 2);
            var state = level.getBlockState(water);
            var collision = net.minecraft.world.phys.shapes.CollisionContext.of(player);
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            double[] ns = new double[3];
            for (int phase = 0; phase < 3; phase++) {
                if (phase == 1) manager.createSphereField("perf_far", Vec3.atCenterOf(water.offset(500, 0, 0)), 4.0, TimeMode.STASIS, 0.0, true);
                if (phase == 2) manager.createSphereField("perf_pond", Vec3.atCenterOf(water), 4.0, TimeMode.STASIS, 0.0, true);
                int n = 400_000;
                int solid = 0;
                long took = 0;
                for (int round = 0; round < 2; round++) {
                    long start = System.nanoTime();
                    for (int i = 0; i < n; i++) {
                        if (!state.getCollisionShape(level, water, collision).isEmpty()) solid++;
                    }
                    took = System.nanoTime() - start;
                }
                ns[phase] = took / (double) n;
                if (phase == 2) check(solid > 0, "the frozen water under the player was not solid");
                if (phase < 2) check(solid == 0, "water was solid without Stasis over it");
            }
            manager.removeField("perf_far");
            manager.removeField("perf_pond");
            level.setBlock(water, Blocks.AIR.defaultBlockState(), 2);
            return ns;
        });
        report.add(String.format("water collision: %.0f ns with no Stasis, %.0f ns with Stasis elsewhere, %.0f ns frozen under the player",
                collisionNs[0], collisionNs[1], collisionNs[2]));
        check(collisionNs[1] < collisionNs[0] + 200.0, String.format("Stasis elsewhere makes water collision slow: %.0f ns", collisionNs[1]));
        check(collisionNs[2] < 5000.0, String.format("frozen water collision takes %.0f ns", collisionNs[2]));

        server((level, player) -> level.getEntitiesOfClass(Entity.class, new AABB(c).inflate(40), e -> !(e instanceof ServerPlayer))
                .forEach(Entity::discard));

        // v1.6 features: Kinetic fields + 120 tracked arrows + 20 Kinetic Buffers + 20 Chrono Runes
        BlockPos v16At = c.offset(0, 0, -200);
        server((level, player) -> {
            player.teleportTo(v16At.getX() + 0.5, v16At.getY() + 10, v16At.getZ() - 18.5);
            for (int dx = -14; dx <= 14; dx++) {
                for (int dz = -14; dz <= 14; dz++) {
                    level.setBlock(v16At.offset(dx, -1, dz), Blocks.STONE.defaultBlockState(), 2);
                }
            }
            ChronoFieldManager mgr = ChronoFieldManager.get(level);
            for (int i = 0; i < 4; i++) {
                mgr.createSphereField("perf_kin_" + i,
                        new Vec3(v16At.getX() - 6 + i * 4, v16At.getY() + 1, v16At.getZ()), 5.0,
                        TimeMode.KINETIC, 1.5, true);
            }
            for (int i = 0; i < 20; i++) {
                level.setBlock(v16At.offset(-10 + i, 0, -6), ModRegistry.KINETIC_BUFFER_BLOCK.defaultBlockState(), 2);
                level.setBlock(v16At.offset(-10 + i, 0, 6), ModRegistry.CHRONO_RUNE_BLOCK.defaultBlockState(), 2);
            }
            for (int i = 0; i < 120; i++) {
                Arrow arrow = new Arrow(level, player, new ItemStack(Items.ARROW), null);
                arrow.setPos(v16At.getX() + (i % 12) - 6, v16At.getY() + 3 + (i / 24), v16At.getZ() + ((i / 12) % 2) * 2);
                arrow.setDeltaMovement(0.0, -0.02, 0.25);
                level.addFreshEntity(arrow);
                ProjectileHistory.onProjectileLoaded(level, arrow);
            }
        });
        // The teleport and the building work are not part of the load
        context.waitTicks(20);
        double[] v16Times = tickTimes();
        int trackedArrows = compute((level, player) -> ProjectileHistory.trackedCount(level));
        server((level, player) -> {
            ChronoFieldManager mgr = ChronoFieldManager.get(level);
            for (int i = 0; i < 4; i++) mgr.removeField("perf_kin_" + i);
            level.getEntitiesOfClass(Entity.class, new AABB(v16At).inflate(30), e -> !(e instanceof ServerPlayer))
                    .forEach(Entity::discard);
            ProjectileHistory.clearLevel(level);
        });
        report.add(String.format("v1.6 load (4 kinetic fields, 20 buffers, 20 runes, %d tracked arrows): %.2f ms/tick mean, %.2f ms worst",
                trackedArrows, v16Times[0], v16Times[1]));
        check(v16Times[0] < 20.0, String.format("v1.6 load too slow: %.2f ms/tick", v16Times[0]));

        // v1.7 features: 16b expanding Temporal Bell + 4 Pulse fields + 4 Echo Vial clones + Foresight Lens + Time Buffer + FF Arrows
        BlockPos v17At = c.offset(0, 0, -400);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.teleportTo(v17At.getX() + 0.5, v17At.getY() + 10, v17At.getZ() - 18.5);
            player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(ModRegistry.FORESIGHT_LENS_ITEM));
            for (int dx = -16; dx <= 16; dx++) {
                for (int dz = -16; dz <= 16; dz++) {
                    level.setBlock(v17At.offset(dx, -1, dz), Blocks.STONE.defaultBlockState(), 2);
                }
            }
            ChronoFieldManager mgr = ChronoFieldManager.get(level);
            // 1. Expanding Temporal Bell (0.5 -> 16.0 over 30t)
            var bellField = mgr.createSphereField("perf_bell", Vec3.atCenterOf(v17At), 0.5, TimeMode.STASIS, 0.0, true);
            bellField.setTemporaryTicksRemaining(200);
            bellField.startExpansion(0.5, 16.0, 30);
            // 2. 4 Pulse Anchors switching every 20 ticks
            for (int i = 0; i < 4; i++) {
                var pf = mgr.createSphereField("perf_pulse_" + i,
                        new Vec3(v17At.getX() - 9 + i * 6, v17At.getY() + 1, v17At.getZ() + 8), 5.0,
                        TimeMode.PULSE, 0.0, true);
                pf.setPulseScaleA(0.0);
                pf.setPulseScaleB(2.0);
                pf.setPulseIntervalTicks(20);
                mgr.markDirtyAndSync(pf);
            }
            // 3. 24 mobs with Fast-Forward Arrow effects inside Rewind-recording area
            for (int i = 0; i < 24; i++) {
                Mob mob = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
                if (mob != null) {
                    mob.snapTo(v17At.getX() + (i % 6) - 3, v17At.getY(), v17At.getZ() + (i / 6) - 2, 0, 0);
                    mob.setNoAi(true);
                    mob.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                            net.minecraft.world.effect.MobEffects.SPEED, 300, 0));
                    level.addFreshEntity(mob);
                    com.chronofield.feature.FastForwardEffects.apply(level, mob, 100);
                }
            }
            // 4. 4 active Echo Vial clones
            ItemStack vial = new ItemStack(ModRegistry.ECHO_VIAL_ITEM);
            com.chronofield.feature.EchoVials.startRecording(player, vial);
            player.getInventory().setItem(0, vial);
            for (int t = 0; t < 20; t++) {
                com.chronofield.feature.EchoVials.tick(level.getServer());
            }
            com.chronofield.feature.EchoVials.finishRecording(player);
            for (int i = 0; i < 4; i++) {
                com.chronofield.feature.EchoVials.tryPlayVial(player, vial);
            }
        });
        double[] v17Times = tickTimes();
        server((level, player) -> {
            ChronoFieldManager mgr = ChronoFieldManager.get(level);
            mgr.removeField("perf_bell");
            for (int i = 0; i < 4; i++) mgr.removeField("perf_pulse_" + i);
            com.chronofield.feature.EchoVials.forget(level.getServer(), player.getUUID());
            com.chronofield.feature.FastForwardEffects.clearAll();
            player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, ItemStack.EMPTY);
            level.getEntitiesOfClass(Entity.class, new AABB(v17At).inflate(30), e -> !(e instanceof ServerPlayer))
                    .forEach(Entity::discard);
        });
        report.add(String.format("v1.7 load (16b expanding bell, 4 pulse fields, 4 echo vial clones, foresight lens, 24 FF mobs): %.2f ms/tick mean, %.2f ms worst",
                v17Times[0], v17Times[1]));
        check(v17Times[0] < 8.0, String.format("v1.7 load too slow (target < 8 ms/tick): %.2f ms/tick", v17Times[0]));

        // v1.8 features: 400 Phase Blocks switching every 20 ticks, 16 Sync Arrow pairs, 8 gate tracks with
        // 10-minute recordings on replay, and the largest Era Shifter sweeping through 17,000 blocks
        BlockPos v18At = c.offset(0, 0, -600);
        EraRegion region = new EraRegion(16, 32, 0);
        BlockPos shifterAt = v18At.offset(0, 0, 40);
        List<LivingEntity> linked = new ArrayList<>();
        server((level, player) -> player.teleportTo(v18At.getX() + 0.5, v18At.getY() + 20, v18At.getZ() + 10.5));
        context.waitTicks(40);
        server((level, player) -> {
            for (BlockPos pos : BlockPos.betweenClosed(v18At.offset(-16, -1, -16), v18At.offset(16, -1, 16))) {
                level.setBlock(pos, Blocks.STONE.defaultBlockState(), 2);
            }
            ChronoFieldManager mgr = ChronoFieldManager.get(level);
            ChronoField pulse = mgr.createSphereField("perf_phase", Vec3.atCenterOf(v18At.offset(0, 5, -8)), 16.0,
                    TimeMode.PULSE, 0.0, true);
            pulse.setPulseScaleA(1.0);
            pulse.setPulseScaleB(0.5);
            pulse.setPulseIntervalTicks(20);
            mgr.markDirtyAndSync(pulse);
            for (int i = 0; i < 400; i++) {
                level.setBlock(v18At.offset(i % 20 - 10, i / 20, -8), ModRegistry.PHASE_BLOCK.defaultBlockState(), 2);
            }
            for (int i = 0; i < 32; i++) {
                Mob mob = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
                mob.snapTo(v18At.getX() + (i % 8) * 2 - 8, v18At.getY(), v18At.getZ() + (i / 8) * 2, 0, 0);
                mob.setNoAi(true);
                level.addFreshEntity(mob);
                linked.add(mob);
            }
            for (int i = 0; i < 8; i++) {
                BlockPos start = v18At.offset(i * 2 - 8, 0, 12);
                BlockPos finish = start.south(2);
                level.setBlock(start, ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState(), 2);
                level.setBlock(finish, ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState(), 2);
                ChronoGateBlockEntity gate = (ChronoGateBlockEntity) level.getBlockEntity(start);
                ChronoGateBlockEntity.pair(gate, (ChronoGateBlockEntity) level.getBlockEntity(finish));
                GateRecording run = new GateRecording("perf");
                for (int tick = 0; tick <= GateRecording.MAX_TICKS; tick += GateRecording.FRAME_TICKS) {
                    run.add(tick, new GateRecording.Pose((float) Math.sin(tick * 0.05), 0, (float) Math.cos(tick * 0.05), tick, 0, 0, ""));
                }
                gate.store(run);
                ChronoGates.toggleReplay(level, gate);
            }
            level.setBlock(shifterAt, ModRegistry.ERA_SHIFTER_BLOCK.defaultBlockState(), 2);
            EraShifterBlockEntity shifter = (EraShifterBlockEntity) level.getBlockEntity(shifterAt);
            shifter.setPlacer(player);
            shifter.apply(region, true);
            shifter.save(player);
            for (int i = 0; i < region.volume(); i += 2) {
                BlockPos pos = region.position(shifterAt, i, new BlockPos.MutableBlockPos());
                if (!pos.equals(shifterAt)) level.setBlock(pos, Blocks.STONE.defaultBlockState(), 2);
            }
        });
        context.waitTicks(20);
        server((level, player) -> {
            for (int i = 0; i < 32; i += 2) ChronoFieldManager.get(level).applyEntityDilation(linked.get(i), 0.5, 400);
            linked.forEach(mob -> SyncLinks.hit(level, player, mob));
            ((EraShifterBlockEntity) level.getBlockEntity(shifterAt)).shift(level);
        });
        context.waitTick();
        boolean sweeping = compute((level, player) -> ((EraShifterBlockEntity) level.getBlockEntity(shifterAt)).sweeping());
        double[] v18Times = tickTimes();
        int ghosts = compute((level, player) -> level.getEntitiesOfClass(EchoPhantomEntity.class, new AABB(v18At).inflate(40)).size());
        int links = compute((level, player) -> (int) linked.stream().filter(mob -> ChronoFieldManager.get(level).getLinkedTime(mob.getUUID()) != null).count());
        check(sweeping, "the Era Shifter did not start");
        check(ghosts == 8, "expected 8 gate ghosts, found " + ghosts);
        check(links >= 16, "expected 16 mobs on borrowed time, found " + links);
        server((level, player) -> {
            ChronoFieldManager.get(level).removeField("perf_phase");
            for (int i = 0; i < 8; i++) level.removeBlock(v18At.offset(i * 2 - 8, 0, 12), false);
            linked.forEach(Entity::discard);
        });
        report.add(String.format("v1.8 load (400 phase blocks switching, 16 synced pairs, 8 gate replays, largest era sweep): %.2f ms/tick mean, %.2f ms worst",
                v18Times[0], v18Times[1]));
        check(v18Times[0] < 8.0, String.format("v1.8 load too slow (target < 8 ms/tick): %.2f ms/tick", v18Times[0]));
    }
}
