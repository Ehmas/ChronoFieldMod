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
import com.chronofield.core.FieldShape;
import com.chronofield.core.GateRecording;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.ChronoGates;
import com.chronofield.feature.EraShifting;
import com.chronofield.feature.ReturnPearls;
import com.chronofield.feature.SyncLinks;
import com.chronofield.network.UpdateAnchorPayload;
import com.chronofield.network.UpdateEraPayload;
import com.chronofield.registry.ModRegistry;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.item.Items;
import net.minecraft.world.InteractionHand;
import net.minecraft.core.Vec3i;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Two real clients against one dedicated server, the second one behind a lagging proxy. Runs only with
 * {@code -Dchronofield.twoClients=host} in one process and {@code guest} in another, sharing
 * {@code chronofield.twoClients.dir}; {@code .scenarios} and {@code .delays} (one way, ms) select what is measured.
 */
@SuppressWarnings("UnstableApiUsage")
public class ChronoFieldTwoClientGameTest implements FabricClientGameTest {
    private static final String HOST = "HostA";
    private static final String GUEST = "GuestB";
    private static final int Y = 100;

    private ClientGameTestContext context;
    private TestDedicatedServerContext server;
    private TestDedicatedServerConnection connection;
    private Path dir;
    private int commands;
    private int delay;
    private final List<String> failures = new ArrayList<>();

    /** What one client recorded: its own position per tick, and where it saw the others. */
    private record Recording(List<double[]> self, Map<String, List<double[]>> others) {}

    @Override
    public void runTest(ClientGameTestContext context) {
        String role = System.getProperty("chronofield.twoClients", "");
        if (role.isEmpty()) return;
        this.context = context;
        dir = Path.of(System.getProperty("chronofield.twoClients.dir"));
        try {
            if (role.equals("guest")) new TwoClientGuest(context, dir).serve();
            else host();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void host() throws IOException {
        int port;
        try (ServerSocket free = new ServerSocket(0)) {
            port = free.getLocalPort();
        }
        Properties properties = new Properties();
        properties.setProperty("server-ip", "127.0.0.1");
        properties.setProperty("server-port", Integer.toString(port));
        properties.setProperty("online-mode", "false");
        properties.setProperty("white-list", "false");
        properties.setProperty("max-players", "2");
        properties.setProperty("level-name", "two-clients-" + System.currentTimeMillis());
        properties.setProperty("level-type", "minecraft:flat");
        properties.setProperty("difficulty", "peaceful");
        properties.setProperty("spawn-protection", "0");
        properties.setProperty("view-distance", "5");
        properties.setProperty("simulation-distance", "5");
        String scenarios = System.getProperty("chronofield.twoClients.scenarios", "phase");
        int[] delays = Arrays.stream(System.getProperty("chronofield.twoClients.delays", "0,100,250").split(","))
                .mapToInt(Integer::parseInt).toArray();
        try (TestDedicatedServerContext dedicated = context.worldBuilder().createServer(properties)) {
            server = dedicated;
            try {
                connection = dedicated.connect();
                connection.waitForChunksDownload();
                context.runOnClient(TwoClientProbe::attach);
                TwoClientGuest.publish(dir.resolve("port"), Integer.toString(port));
                join();
                for (String scenario : scenarios.split(",")) {
                    log("==== " + scenario);
                    switch (scenario) {
                        case "phase" -> forDelays(delays, this::phase);
                        case "pearl" -> forDelays(delays, this::pearl);
                        case "sync" -> forDelays(delays, this::sync);
                        case "gate" -> forDelays(delays, this::gate);
                        case "era" -> forDelays(delays, this::era);
                        case "offset" -> forDelays(delays, this::offset);
                        case "late" -> late();
                        case "kill" -> kill();
                        case "soak" -> soak();
                        default -> throw new IllegalArgumentException(scenario);
                    }
                }
                connection.close();
            } finally {
                Files.writeString(dir.resolve("done"), "");
            }
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("ChronoFieldTwoClientGameTest FAILED:\n - " + String.join("\n - ", failures));
        }
        log("ALL CHECKS PASSED");
    }

    private void forDelays(int[] delays, Runnable scenario) {
        for (int millis : delays) {
            delay = millis;
            // A fifth of the delay as jitter
            b("delay " + millis + " " + millis / 5);
            ticks(20);
            scenario.run();
            alive();
            release();
        }
    }

    // ---- Plumbing ----

    private void log(String line) {
        ChronoFieldMod.LOGGER.info("[2C] {}", line);
    }

    private void result(String line) {
        log("delay=" + delay + " " + line);
    }

    private void check(boolean ok, String message) {
        if (!ok) {
            failures.add("delay=" + delay + " " + message);
            ChronoFieldMod.LOGGER.error("[2C] FAIL: delay={} {}", delay, message);
        }
    }

    /** Has the second client do something and returns its answer. The game keeps running while waiting. */
    private String b(String command) {
        try {
            int number = ++commands;
            TwoClientGuest.publish(dir.resolve("cmd-" + number), command);
            Path reply = dir.resolve("rsp-" + number);
            // The first command waits for the other process to start
            long deadline = System.currentTimeMillis() + (number == 1 ? 240_000L : 90_000L);
            while (!Files.exists(reply)) {
                if (System.currentTimeMillis() > deadline) throw new AssertionError("no answer from the guest to " + command);
                context.waitTick();
            }
            String text = Files.readString(reply);
            if (!text.startsWith("ok")) throw new AssertionError("guest " + command + ": " + text);
            return text.substring(Math.min(3, text.length()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void ticks(int ticks) {
        context.waitTicks(ticks);
    }

    private void onServer(Consumer<MinecraftServer> action) {
        server.runOnServer(action::accept);
    }

    private <T> T ask(Function<MinecraftServer, T> question) {
        return server.computeOnServer(question::apply);
    }

    private static ServerLevel level(MinecraftServer server) {
        return server.overworld();
    }

    private static ServerPlayer player(MinecraftServer server, String name) {
        return server.getPlayerList().getPlayerByName(name);
    }

    private static ServerPlayer hostPlayer(MinecraftServer server) {
        return player(server, HOST);
    }

    private static ServerPlayer guestPlayer(MinecraftServer server) {
        return player(server, GUEST);
    }

    private int players() {
        return ask(s -> s.getPlayerList().getPlayerCount());
    }

    private void join() {
        b("join");
        ticks(10);
        onServer(s -> {
            guestPlayer(s).setGameMode(GameType.SURVIVAL);
            hostPlayer(s).setGameMode(GameType.SURVIVAL);
        });
    }

    private Vec3 serverPos(String name) {
        return ask(s -> player(s, name).position());
    }

    private Vec3 aPos() {
        return context.computeOnClient(mc -> mc.player.position());
    }

    private static Vec3 vec(String position) {
        String[] p = position.split(" ");
        return new Vec3(Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]));
    }

    private Vec3 bPos() {
        return vec(b("pos"));
    }

    private void tp(String name, double x, double y, double z) {
        onServer(s -> player(s, name).teleportTo(level(s), x, y, z, Set.of(), -90.0f, 0.0f, true));
    }

    private void aForward(boolean down) {
        if (down) context.getInput().holdKey(options -> options.keyUp);
        else context.getInput().releaseKey(options -> options.keyUp);
    }

    private void alive() {
        check(ask(s -> hostPlayer(s).isAlive() && guestPlayer(s).isAlive()), "a player died");
    }

    private void release() {
        aForward(false);
        context.runOnClient(mc -> TwoClientProbe.patrol(Double.NaN, Double.NaN));
        b("release");
    }

    private void record() {
        context.runOnClient(mc -> TwoClientProbe.startRecording());
        b("record");
    }

    private Recording stopA() {
        return parse(context.computeOnClient(mc -> TwoClientProbe.stopRecording()));
    }

    private Recording stopB() {
        return parse(b("samples"));
    }

    private static Recording parse(String text) {
        Recording recording = new Recording(new ArrayList<>(), new LinkedHashMap<>());
        for (String line : text.split("\n")) {
            String[] p = line.split(" ");
            if (p[0].equals("S")) {
                recording.self.add(Arrays.stream(p, 1, p.length).mapToDouble(Double::parseDouble).toArray());
            } else if (p[0].equals("E")) {
                recording.others.computeIfAbsent(p[2], k -> new ArrayList<>()).add(new double[] {Double.parseDouble(p[1]),
                        Double.parseDouble(p[3]), Double.parseDouble(p[4]), Double.parseDouble(p[5])});
            }
        }
        return recording;
    }

    private static int corrections(Recording r) {
        return r.self.isEmpty() ? 0 : (int) (r.self.getLast()[6] - r.self.getFirst()[6]);
    }

    private static int inBlockTicks(Recording r) {
        return (int) r.self.stream().filter(s -> s[4] == 1).count();
    }

    /** Ticks that moved against the direction being walked, leaving out the turns. */
    private static int backwardTicks(Recording r) {
        int count = 0;
        for (int i = 4; i < r.self.size(); i++) {
            double[] now = r.self.get(i);
            boolean turned = false;
            for (int j = i - 4; j < i; j++) turned |= r.self.get(j)[5] != now[5];
            if (!turned && (now[1] - r.self.get(i - 1)[1]) * now[5] < -0.02) count++;
        }
        return count;
    }

    private static double path(Recording r, int from, int to) {
        double sum = 0;
        for (int i = Math.max(1, from); i < Math.min(to, r.self.size()); i++) {
            double[] now = r.self.get(i);
            double[] before = r.self.get(i - 1);
            sum += Math.hypot(now[1] - before[1], now[3] - before[3]);
        }
        return sum;
    }

    private static double rate(Recording r) {
        return r.self.size() < 2 ? 0 : (r.self.size() - 1) * 1000.0 / (r.self.getLast()[7] - r.self.getFirst()[7]);
    }

    private static String walkStats(Recording r) {
        return String.format(Locale.ROOT, "corrections=%d backward=%d inBlock=%d walked=%.1f ticks=%d rate=%.1f/s",
                corrections(r), backwardTicks(r), inBlockTicks(r), path(r, 1, r.self.size()), r.self.size(), rate(r));
    }

    /** A flat floor with air above it, both players on it. */
    private void arena(BlockPos origin) {
        release();
        // The floor first: setting a block loads its chunk, and nobody may arrive before there is something to stand on
        onServer(s -> {
            for (BlockPos p : BlockPos.betweenClosed(origin.offset(-8, -1, -9), origin.offset(40, 6, 9))) {
                level(s).setBlock(p, p.getY() == Y - 1 ? Blocks.SMOOTH_STONE.defaultBlockState()
                        : Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS);
            }
        });
        tp(HOST, origin.getX() + 0.5, Y, origin.getZ() + 6.5);
        tp(GUEST, origin.getX() + 0.5, Y, origin.getZ() + 0.5);
        ticks(60);
    }

    private static BlockPos base(int index) {
        return new BlockPos(index * 320, Y, 0);
    }

    private void compareBlocks(BlockPos from, BlockPos to, String when) {
        String truth = ask(s -> {
            StringBuilder out = new StringBuilder();
            for (BlockPos pos : BlockPos.betweenClosed(from, to)) {
                out.append(pos.getX()).append(',').append(pos.getY()).append(',').append(pos.getZ()).append(' ')
                        .append(level(s).getBlockState(pos)).append('\n');
            }
            return out.toString().strip();
        });
        String guest = b("blocks " + coords(from) + " " + coords(to));
        String host = context.computeOnClient(mc -> TwoClientProbe.blocks(mc, from, to));
        long positions = truth.lines().count();
        long wrongA = differing(truth, host);
        long wrongB = differing(truth, guest);
        result(when + ": " + positions + " positions compared, A differs in " + wrongA + ", B differs in " + wrongB);
        check(wrongA == 0 && wrongB == 0, when + ": client blocks differ from the server, A=" + wrongA + " B=" + wrongB);
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static long differing(String truth, String seen) {
        String[] t = truth.split("\n");
        String[] s = seen.split("\n");
        long wrong = Math.abs(t.length - s.length);
        for (int i = 0; i < Math.min(t.length, s.length); i++) if (!t[i].strip().equals(s[i].strip())) wrong++;
        return wrong;
    }

    /** Server, B's own client and A's picture of B must put B in the same place. */
    private void agreeOnGuest(String when) {
        Vec3 truth = serverPos(GUEST);
        Vec3 own = bPos();
        Vec3 seen = context.computeOnClient(mc -> mc.level.players().stream()
                .filter(p -> p.getGameProfile().name().equals(GUEST)).map(p -> p.position()).findFirst().orElse(Vec3.ZERO));
        result(String.format(Locale.ROOT, "%s: B server=%s off by own=%.3f seenByA=%.3f", when, brief(truth),
                own.distanceTo(truth), seen.distanceTo(truth)));
        check(own.distanceTo(truth) <= 0.5 && seen.distanceTo(truth) <= 0.5,
                when + ": clients disagree on B, own " + own + " A " + seen + " server " + truth);
    }

    private static String brief(Vec3 v) {
        return String.format(Locale.ROOT, "(%.2f %.2f %.2f)", v.x, v.y, v.z);
    }

    /** B walks straight ahead for that many ticks. */
    private Recording bWalk(int ticks) {
        b("record");
        b("down forward");
        ticks(ticks);
        b("up forward");
        ticks(5);
        return stopB();
    }

    // ---- 1. Phase Block ----

    private static List<BlockPos> wall(BlockPos o) {
        List<BlockPos> cells = new ArrayList<>();
        for (int x = 4; x <= 12; x += 2) {
            for (int z = -1; z <= 1; z++) {
                cells.add(o.offset(x, 0, z));
                cells.add(o.offset(x, 1, z));
            }
        }
        return cells;
    }

    private void corridor(BlockPos o) {
        onServer(s -> {
            for (int x = -1; x <= 17; x++) {
                for (int y = 0; y < 2; y++) {
                    level(s).setBlock(o.offset(x, y, -2), Blocks.GLASS.defaultBlockState(), 2);
                    level(s).setBlock(o.offset(x, y, 2), Blocks.GLASS.defaultBlockState(), 2);
                }
            }
        });
    }

    private static void invert(ServerLevel level, List<BlockPos> cells, boolean inverted) {
        for (BlockPos pos : cells) {
            level.setBlock(pos, level.getBlockState(pos).setValue(PhaseBlock.INVERTED, inverted),
                    Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
    }

    private Recording patrol(BlockPos o, Consumer<Integer> everyTick, int ticks) {
        tp(GUEST, o.getX() + 1.5, Y, o.getZ() + 0.5);
        tp(HOST, o.getX() + 0.5, Y, o.getZ() + 6.5);
        ticks(20);
        b("patrol " + (o.getX() + 1.5) + " " + (o.getX() + 15.5));
        b("record");
        b("down forward");
        for (int t = 0; t < ticks; t++) {
            everyTick.accept(t);
            ticks(1);
        }
        b("release");
        ticks(5);
        return stopB();
    }

    private void phase() {
        BlockPos o = base(1);
        arena(o);
        corridor(o);
        List<BlockPos> cells = wall(o);
        int ticks = 320;

        Recording plain = patrol(o, t -> {}, ticks);
        result("phase control (no blocks) " + walkStats(plain));

        // Vanilla: stone put in the way whenever nothing stands there, which is how a player places blocks
        boolean[] want = {false};
        Recording vanilla = patrol(o, t -> {
            if (t % 16 == 0) want[0] = !want[0];
            onServer(s -> {
                for (BlockPos p : cells) {
                    BlockState now = level(s).getBlockState(p);
                    if (want[0] && now.isAir() && level(s).isUnobstructed(Blocks.STONE.defaultBlockState(), p, CollisionContext.empty())) {
                        level(s).setBlock(p, Blocks.STONE.defaultBlockState(), 2);
                    } else if (!want[0] && !now.isAir()) {
                        level(s).setBlock(p, Blocks.AIR.defaultBlockState(), 2);
                    }
                }
            });
        }, ticks);
        onServer(s -> cells.forEach(p -> level(s).setBlock(p, Blocks.AIR.defaultBlockState(), 2)));
        result("phase vanilla control (stone toggled) " + walkStats(vanilla));

        onServer(s -> cells.forEach(p -> level(s).setBlock(p, ModRegistry.PHASE_BLOCK.defaultBlockState(), 2)));
        int[] flips = {0};
        int[] serverStuck = {0};
        boolean[] solid = {false};
        Recording feature = patrol(o, t -> onServer(s -> {
            if (t % 16 == 0) invert(level(s), cells, t / 16 % 2 == 0);
            boolean now = level(s).getBlockState(cells.getFirst()).getValue(PhaseBlock.SOLID);
            if (now != solid[0]) flips[0]++;
            solid[0] = now;
            ServerPlayer guest = guestPlayer(s);
            if (level(s).getBlockCollisions(guest, guest.getBoundingBox().deflate(1.0e-3)).iterator().hasNext()) serverStuck[0]++;
        }), ticks);
        result("phase blocks toggled " + walkStats(feature) + " serverInBlock=" + serverStuck[0] + " flips=" + flips[0]
                + " serverLatency=" + ask(s -> guestPlayer(s).connection.latency()));
        check(corrections(feature) <= corrections(vanilla) + 1,
                "phase blocks rubber-band more than vanilla blocks: " + corrections(feature) + " > " + corrections(vanilla));
        onServer(s -> invert(level(s), cells, false));
        ticks(20);
        compareBlocks(o.offset(3, 0, -1), o.offset(13, 1, 1), "phase after patrol");

        // Standing inside an open one
        BlockPos inside = o.offset(4, 0, 0);
        tp(GUEST, o.getX() + 4.5, Y, o.getZ() + 0.5);
        ticks(30);
        onServer(s -> invert(level(s), cells, true));
        ticks(60);
        boolean open = ask(s -> !level(s).getBlockState(inside).getValue(PhaseBlock.SOLID));
        boolean others = ask(s -> level(s).getBlockState(o.offset(8, 0, 0)).getValue(PhaseBlock.SOLID));
        check(open && others, "B inside: the occupied block must stay open and the others close: " + open + " " + others);
        compareBlocks(o.offset(3, 0, -1), o.offset(13, 1, 1), "phase with B inside");
        Recording leaving = bWalk(12);
        ticks(30);
        boolean closed = ask(s -> level(s).getBlockState(inside).getValue(PhaseBlock.SOLID));
        check(closed, "the block did not close after B left");
        result("phase B stood inside: stayed open=" + open + " closed after leaving=" + closed + " " + walkStats(leaving));
        compareBlocks(o.offset(3, 0, -1), o.offset(13, 1, 1), "phase after B left");
        onServer(s -> cells.forEach(p -> level(s).setBlock(p, Blocks.AIR.defaultBlockState(), 2)));
    }

    // ---- 2. Return Pearl ----

    private void givePearl(String name) {
        onServer(s -> {
            ServerPlayer player = player(s, name);
            player.getInventory().setItem(0, new ItemStack(ModRegistry.RETURN_PEARL_ITEM));
            player.getCooldowns().removeCooldown(net.minecraft.resources.Identifier.fromNamespaceAndPath("chronofield", "return_pearl"));
        });
        ticks(5);
    }

    /** Ticks until B is more than 3 blocks from {@code from} on the server. */
    private int awaitLanding(Vec3 from) {
        for (int t = 0; t < 80; t++) {
            if (serverPos(GUEST).distanceTo(from) > 3.0) return t;
            ticks(1);
        }
        check(false, "the pearl never landed");
        return -1;
    }

    private void pearl() {
        BlockPos o = base(2);
        arena(o);
        ChronoFieldConfig.get().returnPearlCooldownTicks = 10;
        givePearl(GUEST);
        Vec3 origin = serverPos(GUEST);
        b("look -90 5");
        ticks(10);
        record();
        b("tap use");
        int landed = awaitLanding(origin);
        ticks(10);
        Vec3 away = serverPos(GUEST);
        agreeOnGuest("pearl landed");
        ticks(90);
        Recording own = stopB();
        stopA();
        Vec3 back = serverPos(GUEST);
        result("pearl landed after " + landed + " ticks at " + brief(away) + ", returned to " + brief(back)
                + ", error to origin " + String.format(Locale.ROOT, "%.3f", back.distanceTo(origin))
                + ", teleport packets to B " + corrections(own));
        check(back.distanceTo(origin) <= 0.5, "not returned: " + back + " vs " + origin);
        check(corrections(own) == 2, "expected one teleport out and one back, B got " + corrections(own));
        agreeOnGuest("pearl returned");
        check(b("messages").contains("return_pearl_countdown"), "B saw no countdown");

        // Walking on while away, then pulled back mid-step
        givePearl(GUEST);
        origin = serverPos(GUEST);
        b("tap use");
        awaitLanding(origin);
        ticks(5);
        b("look 90 0");
        b("record");
        b("down forward");
        ticks(100);
        b("up forward");
        ticks(20);
        Recording walking = stopB();
        result("pearl walking while away: " + walkStats(walking) + " (1 teleport expected)");
        check(corrections(walking) == 1, "walking while away: B got " + corrections(walking) + " teleports");
        agreeOnGuest("pearl returned while walking");
        b("look -90 5");

        // Cancel
        tp(GUEST, o.getX() + 0.5, Y, o.getZ() + 0.5);
        givePearl(GUEST);
        ticks(10);
        origin = serverPos(GUEST);
        b("look -90 5");
        ticks(5);
        b("tap use");
        awaitLanding(origin);
        ticks(5);
        b("down sneak");
        ticks(5);
        b("tap use");
        ticks(5);
        b("up sneak");
        away = serverPos(GUEST);
        ticks(100);
        check(serverPos(GUEST).distanceTo(away) <= 0.5, "cancelled run still pulled B back");
        result("pearl cancel: stayed at " + brief(serverPos(GUEST)) + " after 100 ticks, messages " + b("messages"));
        agreeOnGuest("pearl cancelled");
        ChronoFieldConfig.get().returnPearlCooldownTicks = 200;
    }

    // ---- 3. Sync Arrow ----

    private String timeField(BlockPos at, TimeMode mode, double scale) {
        return ask(s -> ChronoFieldManager.get(level(s)).createTemporarySphereField("tc_", Vec3.atCenterOf(at), 3.0,
                mode, scale, 2000, UUID.randomUUID()).getId());
    }

    private void removeFields() {
        onServer(s -> {
            ChronoFieldManager manager = ChronoFieldManager.get(level(s));
            for (ChronoField field : new ArrayList<>(manager.getAllFields())) manager.removeField(field.getId());
        });
        ticks(10);
    }

    private void linkBoth() {
        onServer(s -> {
            SyncLinks.hit(level(s), null, hostPlayer(s));
            SyncLinks.hit(level(s), null, guestPlayer(s));
        });
        ticks(5);
    }

    private void awaitUnlinked() {
        ticks(SyncLinks.LINK_TICKS + 10);
    }

    /** B walks while something holds or slows it; returns its recording. */
    private Recording bWalkFrom(BlockPos o, double x, double z, int ticks) {
        tp(GUEST, o.getX() + x, Y, o.getZ() + z);
        ticks(15);
        return bWalk(ticks);
    }

    private void expectFree(BlockPos o, double normal, String when) {
        Recording free = bWalkFrom(o, 0.5, -6.5, 20);
        double walked = path(free, 1, free.self.size());
        result("sync " + when + ": B walks " + String.format(Locale.ROOT, "%.2f of %.2f", walked, normal) + " " + walkStats(free));
        check(walked >= normal * 0.85, "B not free " + when + ": walked " + walked + " of " + normal);
        agreeOnGuest("sync " + when);
    }

    private void sync() {
        BlockPos o = base(3);
        arena(o);
        removeFields();
        Recording plain = bWalkFrom(o, 0.5, -6.5, 20);
        double normal = path(plain, 1, plain.self.size());
        result("sync control: B walks " + String.format(Locale.ROOT, "%.2f", normal) + " in 20 ticks " + walkStats(plain));

        // A in Stasis, B linked
        BlockPos field = o.offset(24, 0, 0);
        timeField(field, TimeMode.STASIS, 0.0);
        tp(HOST, o.getX() + 0.5, Y, o.getZ() + 6.5);
        linkBoth();
        tp(HOST, field.getX() + 0.5, Y, field.getZ() + 0.5);
        ticks(20);
        Vec3 before = serverPos(GUEST);
        Recording held = bWalk(40);
        result("sync A in stasis: B client moved " + String.format(Locale.ROOT, "%.3f", path(held, 1, held.self.size()))
                + ", server moved " + String.format(Locale.ROOT, "%.3f", serverPos(GUEST).distanceTo(before)) + " " + walkStats(held));
        check(path(held, 1, held.self.size()) < 0.1, "B's client still moves while linked to a frozen player");
        agreeOnGuest("sync B linked-frozen");
        awaitUnlinked();
        tp(HOST, o.getX() + 0.5, Y, o.getZ() + 6.5);
        expectFree(o, normal, "after the link to frozen A ended");

        // B goes into Stasis, A follows
        linkBoth();
        tp(GUEST, field.getX() + 0.5, Y, field.getZ() + 0.5);
        ticks(20);
        Vec3 aBefore = serverPos(HOST);
        context.runOnClient(mc -> TwoClientProbe.startRecording());
        aForward(true);
        ticks(30);
        aForward(false);
        ticks(5);
        Recording a = stopA();
        result("sync B in stasis: A client moved " + String.format(Locale.ROOT, "%.3f", path(a, 1, a.self.size()))
                + ", server " + String.format(Locale.ROOT, "%.3f", serverPos(HOST).distanceTo(aBefore)) + " corrections=" + corrections(a));
        check(path(a, 1, a.self.size()) < 0.1, "A's client still moves while linked to frozen B");
        awaitUnlinked();
        tp(GUEST, o.getX() + 0.5, Y, o.getZ() + 0.5);
        removeFields();

        // Slow field, on B directly (control for the same prediction without a link) and on A
        BlockPos slow = o.offset(2, 0, -6);
        timeField(slow, TimeMode.DILATION, 0.25);
        tp(GUEST, o.getX() + 0.5, Y, o.getZ() - 6.5);
        ticks(30);
        Recording direct = bWalk(30);
        result("sync control: B itself in slow field " + walkStats(direct));
        removeFields();
        timeField(field, TimeMode.DILATION, 0.25);
        linkBoth();
        tp(HOST, field.getX() + 0.5, Y, field.getZ() + 0.5);
        ticks(10);
        Recording slowed = bWalkFrom(o, 0.5, -6.5, 40);
        double walked = path(slowed, 1, slowed.self.size());
        result("sync A in slow field: B walks " + String.format(Locale.ROOT, "%.2f in 40 ticks (normal %.2f)", walked, normal * 2)
                + " " + walkStats(slowed));
        check(walked < normal * 0.9, "B not slowed through the link: " + walked);
        check(corrections(slowed) <= corrections(direct) + 1,
                "linked slow rubber-bands more than a direct slow field: " + corrections(slowed) + " > " + corrections(direct));
        agreeOnGuest("sync B linked-slow");
        awaitUnlinked();
        removeFields();
        expectFree(o, normal, "after the slow link ended");

        // A disconnects while linked and frozen
        timeField(field, TimeMode.STASIS, 0.0);
        tp(HOST, o.getX() + 0.5, Y, o.getZ() + 6.5);
        ticks(5);
        linkBoth();
        tp(HOST, field.getX() + 0.5, Y, field.getZ() + 0.5);
        ticks(20);
        connection.close();
        ticks(20);
        expectFreeWithoutA(o, normal);
        connection = server.connect();
        connection.waitForChunksDownload();
        context.runOnClient(TwoClientProbe::attach);
        onServer(s -> hostPlayer(s).setGameMode(GameType.SURVIVAL));
        removeFields();
        tp(HOST, o.getX() + 0.5, Y, o.getZ() + 6.5);
        ticks(30);
    }

    private void expectFreeWithoutA(BlockPos o, double normal) {
        Recording free = bWalkFrom(o, 0.5, -6.5, 20);
        double walked = path(free, 1, free.self.size());
        result("sync A disconnected while linked: B walks " + String.format(Locale.ROOT, "%.2f of %.2f", walked, normal));
        check(walked >= normal * 0.85, "B stayed held after A disconnected: " + walked);
    }

    // ---- 4. Chronometer Gate ----

    private void gates(BlockPos o) {
        onServer(s -> {
            BlockState gate = ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState().setValue(ChronoGateBlock.FACING,
                    net.minecraft.core.Direction.WEST);
            level(s).setBlock(o.offset(3, 0, 0), gate, 3);
            level(s).setBlock(o.offset(13, 0, 0), gate, 3);
            ChronoGateBlockEntity.pair(gateAt(s, o.offset(3, 0, 0)), gateAt(s, o.offset(13, 0, 0)));
        });
        ticks(10);
    }

    private static ChronoGateBlockEntity gateAt(MinecraftServer s, BlockPos pos) {
        return (ChronoGateBlockEntity) level(s).getBlockEntity(pos);
    }

    /** Largest step per tick of every ghost seen, and how often it stood still in the middle of its path. */
    private String ghosts(Recording r, BlockPos o) {
        return others(r, o, "ghost");
    }

    private String others(Recording r, BlockPos o, String kind) {
        double max = 0;
        int stalls = 0;
        int moving = 0;
        for (Map.Entry<String, List<double[]>> entry : r.others.entrySet()) {
            if (!entry.getKey().startsWith(kind)) continue;
            List<double[]> p = entry.getValue();
            for (int i = 1; i < p.size(); i++) {
                if (p.get(i)[0] != p.get(i - 1)[0] + 1) continue;
                double step = Math.abs(p.get(i)[1] - p.get(i - 1)[1]);
                double x = p.get(i)[1] - o.getX();
                // A replay starts over with a jump back to the start
                if (step > 5) continue;
                max = Math.max(max, step);
                if (x > 2 && x < 13) {
                    moving++;
                    if (step < 0.01) stalls++;
                }
            }
        }
        long ids = r.others.keySet().stream().filter(k -> k.startsWith(kind)).count();
        return String.format(Locale.ROOT, "%ss=%d maxStep=%.3f stalls=%d/%d", kind, ids, max, stalls, moving);
    }

    private static long ghostsIn(String entities) {
        return entities.lines().filter(line -> line.startsWith("ghost")).count();
    }

    private long ghostsOnA() {
        return ghostsIn(context.computeOnClient(TwoClientProbe::entities));
    }

    private void gate() {
        BlockPos o = base(4);
        arena(o);
        gates(o);
        BlockPos start = o.offset(3, 0, 0);
        // B runs; A watches the replay it leaves
        tp(HOST, o.getX() + 8.5, Y, o.getZ() + 6.5);
        ticks(10);
        Recording run = bWalk(70);
        int time = ask(s -> gateAt(s, start).last() == null ? -1 : gateAt(s, start).last().duration());
        check(time > 0, "the server did not register B's start and finish");
        result("gate B's run: " + time + " server ticks " + walkStats(run) + " messages " + b("messages"));
        record();
        ticks(120);
        Recording a = stopA();
        Recording own = stopB();
        result("gate replay of B: A sees " + ghosts(a, o) + "; B sees " + ghosts(own, o));
        check(a.others.keySet().stream().anyMatch(k -> k.startsWith("ghost")), "A sees no ghost of B's run");
        check(own.others.keySet().stream().anyMatch(k -> k.startsWith("ghost")), "B sees no ghost of its own run");

        // A runs against B's best; B watches
        tp(GUEST, o.getX() + 8.5, Y, o.getZ() - 6.5);
        tp(HOST, o.getX() + 0.5, Y, o.getZ() + 0.5);
        ticks(20);
        record();
        aForward(true);
        ticks(70);
        aForward(false);
        ticks(100);
        a = stopA();
        own = stopB();
        String runner = ask(s -> gateAt(s, start).last().runner());
        check(HOST.equals(runner), "the server did not register A's run, last runner " + runner);
        result("gate A's run: B sees " + ghosts(own, o) + "; A sees " + ghosts(a, o));
        // Vanilla control for smoothness: the other player, walking the same track through the same line
        result("gate vanilla control: B sees A " + others(own, o, "player"));
        check(own.others.keySet().stream().anyMatch(k -> k.startsWith("ghost")), "B sees no ghost of A's run");

        onServer(s -> level(s).setBlock(start, Blocks.AIR.defaultBlockState(), 3));
        ticks(30);
        long leftA = ghostsOnA();
        long leftB = ghostsIn(b("entities"));
        result("gate broken: ghosts left on A=" + leftA + " B=" + leftB);
        check(leftA == 0 && leftB == 0, "ghosts left after the gate was broken");
        onServer(s -> level(s).setBlock(o.offset(13, 0, 0), Blocks.AIR.defaultBlockState(), 3));
        gateBlocks(o);
    }

    private Block onA(BlockPos pos) {
        return context.computeOnClient(mc -> mc.level.getBlockState(pos).getBlock());
    }

    private boolean onBIs(BlockPos pos, Block block) {
        return b("blocks " + coords(pos) + " " + coords(pos)).contains(block.defaultBlockState().toString());
    }

    /** Whether both clients see {@code pos} both empty and planked within {@code ticks}. */
    private void bothSeeItComeAndGo(BlockPos pos, int ticks, String when) {
        boolean[] seen = new boolean[4];
        long end = ask(MinecraftServer::getTickCount) + ticks;
        while (ask(MinecraftServer::getTickCount) < end && !(seen[0] && seen[1] && seen[2] && seen[3])) {
            seen[onA(pos) == Blocks.AIR ? 0 : 1] = true;
            seen[onBIs(pos, Blocks.AIR) ? 2 : 3] = true;
            check(ask(s -> level(s).getBlockState(pos).is(Blocks.OAK_PLANKS)), when + ": the replay changed the world");
            ticks(1);
        }
        result("gate blocks " + when + ": A sees it gone " + seen[0] + " and back " + seen[1]
                + ", B gone " + seen[2] + " and back " + seen[3]);
        check(seen[0] && seen[1] && seen[2] && seen[3], when + ": not everyone sees the block vanish and return");
    }

    /** B builds during a run, with its own clicks and by the server's hand; both watch the replay of it. */
    private void gateBlocks(BlockPos o) {
        gates(o);
        BlockPos start = o.offset(3, 0, 0);
        List<BlockPos> bridge = new ArrayList<>();
        for (int x = 5; x <= 11; x++) bridge.add(o.offset(x, -1, -4));
        onServer(s -> {
            for (BlockPos p : BlockPos.betweenClosed(o.offset(5, -3, -4), o.offset(11, -1, -4))) {
                level(s).setBlock(p, Blocks.AIR.defaultBlockState(), 3);
            }
            guestPlayer(s).setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.OAK_PLANKS, 16));
        });
        tp(HOST, o.getX() + 8.5, Y, o.getZ() + 8.5);
        tp(GUEST, o.getX() + 0.5, Y, o.getZ() + 0.5);
        ticks(20);
        b("look -90 0");
        bWalk(22);
        ticks(10);
        b("look 0 40");
        ticks(5);
        b("tap use");
        ticks(15);
        onServer(s -> {
            ItemStack planks = new ItemStack(Items.OAK_PLANKS, 16);
            for (BlockPos p : bridge) {
                guestPlayer(s).gameMode.useItemOn(guestPlayer(s), level(s), planks, InteractionHand.MAIN_HAND,
                        new BlockHitResult(Vec3.atCenterOf(p), Direction.UP, p, false));
            }
        });
        b("look -90 0");
        bWalk(60);
        ticks(15);
        BlockPos clicked = ask(s -> {
            for (BlockPos p : BlockPos.betweenClosed(o.offset(3, 0, 1), o.offset(13, 0, 4))) {
                if (level(s).getBlockState(p).is(Blocks.OAK_PLANKS)) return p.immutable();
            }
            return null;
        });
        GateRecording run = ask(s -> gateAt(s, start).last());
        check(clicked != null, "B's click placed nothing");
        check(run != null && run.runner().equals(GUEST) && run.changes().size() == 8,
                "B's run recorded " + (run == null ? "nothing" : run.runner() + " " + run.changes()));
        if (clicked == null || run == null) return;
        int round = run.duration() + 25;
        tp(GUEST, o.getX() + 8.5, Y, o.getZ() - 8.5);
        ticks(10);
        bothSeeItComeAndGo(clicked, round * 3, "clicked");
        bothSeeItComeAndGo(bridge.get(3), round * 3, "bridge");

        // B walks over the bridge while the replay hides it: no fall and nothing the server has to correct
        tp(GUEST, o.getX() + 5.5, Y, o.getZ() - 3.5);
        ticks(20);
        b("patrol " + (o.getX() + 5.5) + " " + (o.getX() + 11.0));
        b("record");
        b("down forward");
        boolean hidden = false;
        for (int i = 0; i < round + 20; i++) {
            hidden |= onA(bridge.get(3)) == Blocks.AIR;
            ticks(1);
        }
        b("up forward");
        Recording walk = stopB();
        b("release");
        double lowest = walk.self.stream().mapToDouble(p -> p[2]).min().orElse(0);
        result("gate bridge: hidden from A " + hidden + ", B walked " + String.format(Locale.ROOT, "%.1f", path(walk, 1,
                walk.self.size())) + " blocks, lowest y " + lowest + ", " + corrections(walk) + " corrections");
        check(hidden, "the bridge was never hidden while B walked on it");
        check(lowest > Y - 0.01 && corrections(walk) == 0, "B was pulled about on the hidden bridge: lowest " + lowest
                + ", corrections " + corrections(walk));

        // B leaves in the middle and comes back to the same replay
        tp(GUEST, o.getX() + 8.5, Y, o.getZ() - 8.5);
        ticks(10);
        b("leave");
        ticks(20);
        b("join");
        ticks(20);
        bothSeeItComeAndGo(clicked, round * 3, "after rejoining");

        // While A runs, both have the real blocks
        onServer(s -> ChronoGates.startRun(level(s), gateAt(s, start), hostPlayer(s)));
        ticks(20);
        boolean real = true;
        for (int i = 0; i < 20; i++) {
            real &= onA(clicked) == Blocks.OAK_PLANKS && onBIs(clicked, Blocks.OAK_PLANKS);
            ticks(1);
        }
        check(real, "the replay hides blocks during a run");
        onServer(s -> {
            level(s).setBlock(start, Blocks.AIR.defaultBlockState(), 3);
            level(s).setBlock(o.offset(13, 0, 0), Blocks.AIR.defaultBlockState(), 3);
        });
        ticks(30);
        compareBlocks(o.offset(0, -3, -6), o.offset(15, 2, 6), "after the gate blocks");
    }

    // ---- 5. Era Shifter ----

    private static final EraRegion REGION = new EraRegion(4, 4, 0);

    /** A shifter at {@code o} holding an era with columns where the players will stand. */
    private void era(BlockPos o, boolean changes) {
        onServer(s -> {
            ServerLevel level = level(s);
            level.setBlock(o, ModRegistry.ERA_SHIFTER_BLOCK.defaultBlockState(), 3);
            EraShifterBlockEntity shifter = shifterAt(s, o);
            ServerPlayer a = hostPlayer(s);
            a.setGameMode(GameType.CREATIVE);
            shifter.setPlacer(a);
            a.setGameMode(GameType.SURVIVAL);
            shifter.apply(REGION, false);
            if (changes) {
                pattern(level, o, Blocks.STONE.defaultBlockState(), Blocks.OAK_STAIRS.defaultBlockState());
            }
            shifter.save(a);
            if (changes) {
                pattern(level, o, Blocks.AIR.defaultBlockState(), Blocks.AIR.defaultBlockState());
                for (int z = -3; z <= 3; z++) level.setBlock(o.offset(-3, 0, z), Blocks.OAK_FENCE.defaultBlockState(), 3);
            }
        });
    }

    private static void pattern(ServerLevel level, BlockPos o, BlockState column, BlockState other) {
        for (int y = 0; y < 3; y++) {
            level.setBlock(o.offset(2, y, 2), column, 2);
            level.setBlock(o.offset(3, y, 2), column, 2);
        }
        for (int z = -3; z <= 3; z++) level.setBlock(o.offset(3, 0, z), z == 2 ? column : other, 2);
    }

    private static EraShifterBlockEntity shifterAt(MinecraftServer s, BlockPos pos) {
        return (EraShifterBlockEntity) level(s).getBlockEntity(pos);
    }

    private void shiftByA(BlockPos o) {
        context.runOnClient(mc -> ClientPlayNetworking.send(new UpdateEraPayload(o, UpdateEraPayload.Action.SHIFT, REGION, false)));
    }

    private void finishSweep(BlockPos o) {
        for (int t = 0; t < 200 && ask(s -> shifterAt(s, o).sweeping()); t++) ticks(1);
        ticks(30);
    }

    private void era() {
        BlockPos o = base(5);
        arena(o);
        era(o, true);
        tp(HOST, o.getX() + 0.5, Y, o.getZ() + 7.5);
        tp(GUEST, o.getX() + 2.5, Y, o.getZ() + 2.5);
        ticks(30);
        record();
        shiftByA(o);
        ticks(5);
        finishSweep(o);
        stopA();
        Recording own = stopB();
        Vec3 truth = serverPos(GUEST);
        boolean stuck = !b("pos").split(" ")[3].equals("0");
        result("era shift with B standing: B ends at " + brief(truth) + " inBlock ticks=" + inBlockTicks(own)
                + " stillInBlock=" + stuck + " teleports=" + corrections(own));
        check(truth.y >= Y + 2.9 && !stuck, "B not lifted on top: " + truth);
        agreeOnGuest("era shift standing");
        compareBlocks(o.offset(-5, -1, -5), o.offset(5, 5, 5), "era shift standing");

        // Walking around inside the region while it shifts back
        tp(GUEST, o.getX() - 1.5, Y, o.getZ() - 1.5);
        ticks(20);
        b("patrol " + (o.getX() - 1.5) + " " + (o.getX() + 1.5));
        b("record");
        b("down forward");
        ticks(10);
        shiftByA(o);
        ticks(60);
        b("release");
        finishSweep(o);
        Recording walking = stopB();
        result("era shift with B walking " + walkStats(walking));
        agreeOnGuest("era shift walking");
        compareBlocks(o.offset(-5, -1, -5), o.offset(5, 5, 5), "era shift walking");
        onServer(s -> level(s).setBlock(o, Blocks.AIR.defaultBlockState(), 3));
    }

    // ---- 6. Anchor offset ----

    private void anchor(BlockPos o) {
        onServer(s -> {
            level(s).setBlock(o, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            // Placed by a Creative player, so it asks for no flux
            hostPlayer(s).setGameMode(GameType.CREATIVE);
            ((ChronoAnchorBlockEntity) level(s).getBlockEntity(o)).initializeField(level(s), hostPlayer(s));
            hostPlayer(s).setGameMode(GameType.SURVIVAL);
        });
        ticks(5);
    }

    private static String fieldId(BlockPos o) {
        return ChronoAnchorBlockEntity.defaultFieldId(o);
    }

    /** What A's anchor screen sends when applied. */
    private void configure(BlockPos o, Vec3i offset) {
        var exemption = ask(s -> ChronoFieldManager.get(level(s)).getField(fieldId(o)).getExemptionMode());
        var visibility = ask(s -> ChronoFieldManager.get(level(s)).getField(fieldId(o)).getVisibility());
        var filter = ask(s -> ChronoFieldManager.get(level(s)).getField(fieldId(o)).getFilterMode());
        context.runOnClient(mc -> ClientPlayNetworking.send(new UpdateAnchorPayload(o, TimeMode.DILATION,
                FieldShape.SPHERE, 6.0, 0.25, exemption, 0, true, 200, 600, -1.0, false, 0, 1, visibility, filter,
                List.of(), 0.0, 2.0, 60, offset, UpdateAnchorPayload.Action.APPLY_SETTINGS)));
        ticks(15);
    }

    private void offset() {
        BlockPos o = base(6);
        arena(o);
        removeFields();
        // The same walk out of and back into the border, 6 blocks east of the field's centre
        Recording plain = border(o, 0);
        result("offset control (not moved): " + walkStats(plain));
        Recording moved = border(o, 4);
        result("offset moved by 4: " + walkStats(moved));
        check(corrections(moved) <= corrections(plain) + 2,
                "a moved field rubber-bands more: " + corrections(moved) + " > " + corrections(plain));
        agreeOnGuest("offset");
        onServer(s -> level(s).setBlock(o, Blocks.AIR.defaultBlockState(), 3));
        removeFields();
    }

    private Recording border(BlockPos o, int shift) {
        tp(HOST, o.getX() + 0.5, Y, o.getZ() + 2.5);
        anchor(o);
        configure(o, new Vec3i(shift, 0, 0));
        double centre = ask(s -> ChronoFieldManager.get(level(s)).getField(fieldId(o)).getCenter().x);
        String seenByB = b("fields");
        check(Math.abs(centre - (o.getX() + 0.5 + shift)) < 0.01, "server centre " + centre);
        check(seenByB.contains(String.format(Locale.ROOT, " %.2f,", centre)), "B's field cache has not the centre " + centre + ": " + seenByB);
        if (shift != 0) result("offset B's field cache: " + seenByB);
        tp(GUEST, centre + 3, Y, o.getZ() + 0.5);
        ticks(30);
        b("patrol " + (centre + 3) + " " + (centre + 10));
        b("record");
        b("down forward");
        ticks(300);
        b("release");
        ticks(5);
        Recording recording = stopB();
        onServer(s -> level(s).setBlock(o, Blocks.AIR.defaultBlockState(), 3));
        removeFields();
        return recording;
    }

    // ---- 7. Late join and abrupt disconnect ----

    private void compareFields(String when) {
        String host = context.computeOnClient(mc -> TwoClientProbe.fields());
        String guest = b("fields");
        result(when + ": fields A\n" + host + "\nfields B\n" + guest);
        check(host.equals(guest) && !host.isEmpty(), when + ": A and B see different fields");
    }

    private void late() {
        BlockPos o = base(7);
        arena(o);
        b("leave");
        ticks(10);
        // Everything is set up while B is away
        corridor(o.offset(0, 0, -6));
        List<BlockPos> cells = wall(o.offset(0, 0, -6));
        onServer(s -> cells.forEach(p -> level(s).setBlock(p, ModRegistry.PHASE_BLOCK.defaultBlockState(), 2)));
        onServer(s -> invert(level(s), cells.subList(0, 12), true));
        BlockPos gate = o.offset(0, 0, 3);
        gates(gate);
        tp(HOST, gate.getX() + 0.5, Y, gate.getZ() + 0.5);
        ticks(10);
        aForward(true);
        ticks(70);
        aForward(false);
        BlockPos era = o.offset(24, 0, 0);
        tp(HOST, era.getX() + 0.5, Y, era.getZ() + 7.5);
        ticks(10);
        era(era, true);
        BlockPos anchor = o.offset(14, 0, -7);
        tp(HOST, anchor.getX() + 0.5, Y, anchor.getZ() + 2.5);
        ticks(5);
        anchor(anchor);
        configure(anchor, new Vec3i(3, 0, 0));
        timeField(o.offset(32, 0, -6), TimeMode.STASIS, 0.0);
        shiftByA(era);
        finishSweep(era);
        tp(HOST, o.getX() + 8.5, Y, o.getZ() + 6.5);
        ticks(10);
        join();
        tp(GUEST, o.getX() + 8.5, Y, o.getZ() + 0.5);
        ticks(60);
        compareFields("late join");
        compareBlocks(o.offset(3, 0, -7), o.offset(13, 1, -5), "late join phase wall");
        compareBlocks(era.offset(-5, -1, -5), era.offset(5, 5, 5), "late join era region");
        compareBlocks(gate.offset(3, 0, 0), gate.offset(13, 0, 0), "late join gates");
        record();
        ticks(100);
        Recording a = stopA();
        Recording own = stopB();
        result("late join ghost: A " + ghosts(a, gate) + "; B " + ghosts(own, gate));
        check(own.others.keySet().stream().anyMatch(k -> k.startsWith("ghost")), "the late client sees no replay ghost");
        onServer(s -> {
            level(s).setBlock(gate.offset(3, 0, 0), Blocks.AIR.defaultBlockState(), 3);
            level(s).setBlock(gate.offset(13, 0, 0), Blocks.AIR.defaultBlockState(), 3);
            level(s).setBlock(anchor, Blocks.AIR.defaultBlockState(), 3);
            level(s).setBlock(era, Blocks.AIR.defaultBlockState(), 3);
        });
        removeFields();
    }

    /** The non-empty static collections of the features and per level collections of the field manager. */
    private String leftovers() {
        return ask(s -> {
            List<String> out = new ArrayList<>();
            for (Class<?> type : new Class<?>[] {ReturnPearls.class, SyncLinks.class, ChronoGates.class, EraShifting.class}) {
                collect(type, null, out);
            }
            collect(ChronoFieldManager.class, ChronoFieldManager.get(level(s)), out);
            s.getPlayerList().getPlayers().stream().filter(p -> ChronoFieldManager.get(level(s)).isStasisFrozen(p.getUUID()))
                    .forEach(p -> out.add("frozen and online: " + p.getGameProfile().name() + (ChronoFieldManager.get(level(s))
                            .getAllFields().stream().anyMatch(f -> f.contains(p.getX(), p.getY(), p.getZ())) ? " (in a field)" : " (in no field)")));
            return String.join(" ", out);
        });
    }

    private static void collect(Class<?> type, Object instance, List<String> out) {
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) == (instance != null)) continue;
            try {
                field.setAccessible(true);
                Object value = field.get(instance);
                int size = value instanceof Map<?, ?> map ? map.size() : value instanceof java.util.Collection<?> c ? c.size() : 0;
                if (size > 0 && !field.getName().equals("RETURN_OFFSETS") && !field.getName().equals("MANAGERS")) {
                    out.add(type.getSimpleName() + "." + field.getName() + "=" + size);
                }
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
    }

    /** Cuts B's line, checks the server let go of everything, and brings B back to walk again. */
    private void cutAndReturn(BlockPos o, String during) {
        b("kill");
        int waited = 0;
        while (players() > 1 && waited < 200) {
            ticks(1);
            waited++;
        }
        check(players() == 1, during + ": the server kept the cut client");
        ticks(40);
        String left = leftovers();
        check(ask(s -> !ChronoFieldManager.get(level(s)).isStasisFrozen(
                net.minecraft.core.UUIDUtil.createOfflinePlayerUUID(GUEST))), during + ": the cut client stayed locked in Stasis");
        join();
        ticks(30);
        Vec3 joined = serverPos(GUEST);
        ticks(100);
        check(serverPos(GUEST).distanceTo(joined) < 0.6, during + ": B was moved after rejoining " + joined + " -> " + serverPos(GUEST));
        tp(GUEST, o.getX() + 0.5, Y, o.getZ() - 6.5);
        ticks(20);
        b("look -90 0");
        Recording walk = bWalk(20);
        double walked = path(walk, 1, walk.self.size());
        result("cut during " + during + ": gone after " + waited + " ticks, left on server [" + left + "], rejoined at "
                + brief(joined) + ", then walks " + String.format(Locale.ROOT, "%.2f", walked) + " " + walkStats(walk));
        check(walked > 3.0, during + ": B cannot walk normally after rejoining: " + walked);
        agreeOnGuest("rejoin after " + during);
    }

    private void kill() {
        delay = 100;
        b("delay 100 20");
        BlockPos o = base(8);
        arena(o);
        removeFields();
        ChronoFieldConfig.get().returnPearlCooldownTicks = 10;

        BlockPos cell = o.offset(6, 0, 0);
        onServer(s -> level(s).setBlock(cell, ModRegistry.PHASE_BLOCK.defaultBlockState(), 2));
        tp(GUEST, cell.getX() + 0.5, Y, cell.getZ() + 0.5);
        ticks(20);
        onServer(s -> invert(level(s), List.of(cell), true));
        ticks(10);
        cutAndReturn(o, "standing in an open phase block");
        check(ask(s -> level(s).getBlockState(cell).getValue(PhaseBlock.SOLID)), "the block did not close after the cut");
        compareBlocks(cell, cell.offset(0, 1, 0), "phase block after the cut");
        onServer(s -> level(s).setBlock(cell, Blocks.AIR.defaultBlockState(), 2));

        tp(GUEST, o.getX() + 0.5, Y, o.getZ() + 0.5);
        givePearl(GUEST);
        Vec3 origin = serverPos(GUEST);
        b("look -90 5");
        ticks(10);
        b("tap use");
        awaitLanding(origin);
        ticks(10);
        cutAndReturn(o, "a Return Pearl run");

        BlockPos field = o.offset(24, 0, 0);
        timeField(field, TimeMode.STASIS, 0.0);
        tp(HOST, o.getX() + 0.5, Y, o.getZ() + 6.5);
        tp(GUEST, o.getX() + 0.5, Y, o.getZ() + 0.5);
        ticks(20);
        linkBoth();
        tp(HOST, field.getX() + 0.5, Y, field.getZ() + 0.5);
        ticks(20);
        cutAndReturn(o, "being linked to a frozen player");
        removeFields();
        tp(HOST, o.getX() + 0.5, Y, o.getZ() + 6.5);

        tp(GUEST, o.getX() + 0.5, Y, o.getZ() - 4.5);
        ticks(20);
        timeField(o.offset(0, 0, -4), TimeMode.STASIS, 0.0);
        ticks(20);
        cutAndReturn(o.offset(12, 0, 0), "standing in Stasis");
        removeFields();

        BlockPos gate = o.offset(0, 0, 3);
        gates(gate);
        tp(GUEST, gate.getX() + 0.5, Y, gate.getZ() + 0.5);
        ticks(20);
        b("look -90 0");
        b("down forward");
        ticks(30);
        cutAndReturn(o, "a gate run");
        check(ask(s -> gateAt(s, gate.offset(3, 0, 0)).last() == null), "the cut run was stored");
        onServer(s -> {
            level(s).setBlock(gate.offset(3, 0, 0), Blocks.AIR.defaultBlockState(), 3);
            level(s).setBlock(gate.offset(13, 0, 0), Blocks.AIR.defaultBlockState(), 3);
        });

        BlockPos era = o.offset(24, 0, 0);
        tp(HOST, era.getX() + 0.5, Y, era.getZ() + 7.5);
        ticks(30);
        era(era, true);
        tp(GUEST, era.getX() + 0.5, Y, era.getZ() + 0.5 + 1);
        ticks(30);
        shiftByA(era);
        ticks(2);
        cutAndReturn(o, "an Era Shifter sweep");
        tp(GUEST, era.getX() - 6.5, Y, era.getZ() + 0.5);
        finishSweep(era);
        compareBlocks(era.offset(-5, -1, -5), era.offset(5, 5, 5), "era region after the cut");
        onServer(s -> level(s).setBlock(era, Blocks.AIR.defaultBlockState(), 3));
        ChronoFieldConfig.get().returnPearlCooldownTicks = 200;
    }

    // ---- 8. Soak ----

    private void soak() {
        delay = 100;
        b("delay 100 20");
        BlockPos o = base(9);
        arena(o);
        removeFields();
        ChronoFieldConfig.get().returnPearlCooldownTicks = 10;
        corridor(o.offset(0, 0, -6));
        List<BlockPos> cells = wall(o.offset(0, 0, -6));
        onServer(s -> cells.forEach(p -> level(s).setBlock(p, ModRegistry.PHASE_BLOCK.defaultBlockState(), 2)));
        BlockPos gate = o.offset(0, 0, 3);
        gates(gate);
        BlockPos era = o.offset(24, 0, 0);
        tp(HOST, era.getX() + 0.5, Y, era.getZ() + 7.5);
        ticks(30);
        era(era, true);
        BlockPos anchor = o.offset(8, 3, -2);
        tp(HOST, anchor.getX() + 0.5, Y, anchor.getZ() + 2.5);
        ticks(10);
        anchor(anchor);
        configure(anchor, new Vec3i(3, -2, 0));
        timeField(o.offset(32, 0, -6), TimeMode.STASIS, 0.0);
        timeField(o.offset(32, 0, 6), TimeMode.LOOP, 1.0);
        timeField(o.offset(18, 0, 7), TimeMode.REWIND, 1.0);
        givePearl(GUEST);
        tp(GUEST, o.getX() + 1.5, Y, o.getZ() - 5.5);
        tp(HOST, o.getX() + 0.5, Y, o.getZ() + 3.5);
        ticks(20);
        b("patrol " + (o.getX() + 1.5) + " " + (o.getX() + 15.5));
        context.runOnClient(mc -> TwoClientProbe.patrol(o.getX() + 0.5, o.getX() + 15.5));
        b("down forward");
        aForward(true);
        record();
        float[] tickTime = {0};
        for (int t = 0; t < 1200; t++) {
            int now = t;
            if (t % 40 == 0) onServer(s -> invert(level(s), cells, now / 40 % 2 == 0));
            if (t % 300 == 100) onServer(s -> shifterAt(s, era).shift(level(s)));
            if (t % 250 == 50) b("tap use");
            if (t % 500 == 200) {
                onServer(s -> {
                    SyncLinks.hit(level(s), null, hostPlayer(s));
                    SyncLinks.hit(level(s), null, guestPlayer(s));
                });
            }
            if (t % 600 == 0) tickTime[0] = Math.max(tickTime[0], ask(s -> s.getCurrentSmoothedTickTime()));
            ticks(1);
        }
        release();
        ticks(SyncLinks.LINK_TICKS + 120);
        Recording a = stopA();
        Recording own = stopB();
        result("soak A " + walkStats(a) + "; " + ghosts(a, gate));
        result("soak B " + walkStats(own) + "; " + ghosts(own, gate));
        result(String.format(Locale.ROOT, "soak mean tick time %.2f ms (max of samples %.2f)",
                ask(s -> s.getCurrentSmoothedTickTime()), tickTime[0]));
        finishSweep(era);
        onServer(s -> invert(level(s), cells, false));
        tp(HOST, era.getX() + 0.5, Y, era.getZ() + 7.5);
        ticks(60);
        compareFields("soak end");
        compareBlocks(o.offset(3, 0, -7), o.offset(13, 1, -5), "soak phase wall");
        compareBlocks(o.offset(3, 0, 3), o.offset(13, 0, 3), "soak gates");
        compareBlocks(era.offset(-5, -1, -5), era.offset(5, 5, 5), "soak era region");
        agreeOnGuest("soak end B");
        Vec3 truth = serverPos(HOST);
        check(aPos().distanceTo(truth) <= 0.5, "soak: A's own position is off " + aPos() + " vs " + truth);
        result(String.format(Locale.ROOT, "soak end A off by %.3f", aPos().distanceTo(truth)));
        result("soak leftovers with both online [" + leftovers() + "]");
        b("leave");
        connection.close();
        ticks(40);
        result("soak leftovers after both left [" + leftovers() + "]");
        connection = server.connect();
        connection.waitForChunksDownload();
        context.runOnClient(TwoClientProbe::attach);
        ChronoFieldConfig.get().returnPearlCooldownTicks = 200;
    }

}
