package com.chronofield.gametest;

import com.chronofield.ChronoFieldMod;
import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.client.screen.ChronoAnchorScreen;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.FieldShape;
import com.chronofield.core.TimeMode;
import com.chronofield.network.UpdateAnchorPayload;
import com.chronofield.registry.ModRegistry;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/** End-to-end Client GameTests for the v1.8 features. */
@SuppressWarnings("UnstableApiUsage")
public class ChronoFieldV18GameTest implements FabricClientGameTest {
    private ClientGameTestContext context;
    private TestSingleplayerContext sp;
    private final List<String> failures = new ArrayList<>();

    @Override
    public void runTest(ClientGameTestContext context) {
        String filter = System.getProperty("chronofield.testFilter", "").trim().toLowerCase(Locale.ROOT);
        if (!filter.isEmpty() && !filter.contains("v18") && !"v18".contains(filter) && !filter.contains("offset")) {
            return;
        }
        this.context = context;
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            this.sp = world;
            context.waitTicks(30);
            testAnchorFieldOffset();
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("ChronoFieldV18GameTest FAILED:\n - " + String.join("\n - ", failures));
        }
        ChronoFieldMod.LOGGER.info("[V18Test] ALL CHECKS PASSED");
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

    private void check(boolean ok, String msg) {
        if (!ok) {
            failures.add(msg);
            ChronoFieldMod.LOGGER.error("[V18Test] FAIL: {}", msg);
        }
    }

    // ---- F1: Anchor field offset ----

    private static ChronoAnchorBlockEntity anchorAt(ServerLevel level, BlockPos pos) {
        return (ChronoAnchorBlockEntity) level.getBlockEntity(pos);
    }

    private static ChronoField fieldAt(ServerLevel level, BlockPos pos) {
        return ChronoFieldManager.get(level).getField(ChronoAnchorBlockEntity.defaultFieldId(pos));
    }

    private static void configure(ServerLevel level, ServerPlayer player, BlockPos pos,
                                  TimeMode mode, FieldShape shape, double radius, Vec3i offset) {
        ChronoField field = fieldAt(level, pos);
        anchorAt(level, pos).handleConfigUpdate(player, new UpdateAnchorPayload(
                pos, mode, shape, radius, mode == TimeMode.STASIS ? 0.0 : 0.25, field.getExemptionMode(), 0, true,
                200, 600, -1.0, false, 0, 1, field.getVisibility(), field.getFilterMode(), List.of(),
                0.0, 2.0, 60, offset, UpdateAnchorPayload.Action.APPLY_SETTINGS));
    }

    private UUID spawnCow(BlockPos pos) {
        return compute((level, player) -> {
            Cow cow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
            cow.setNoAi(true);
            cow.setNoGravity(true);
            cow.snapTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
            level.addFreshEntity(cow);
            return cow.getUUID();
        });
    }

    /** How many of the next 40 server ticks each entity actually ran. */
    private int[] ticksRun(UUID... ids) {
        int[] ran = new int[ids.length];
        server((level, player) -> {
            for (int i = 0; i < ids.length; i++) ran[i] = -level.getEntity(ids[i]).tickCount;
        });
        context.waitTicks(40);
        server((level, player) -> {
            for (int i = 0; i < ids.length; i++) ran[i] += level.getEntity(ids[i]).tickCount;
        });
        return ran;
    }

    private void openAnchorScreen() {
        context.getInput().holdKeyFor(options -> options.keyUse, 2);
        context.waitForScreen(ChronoAnchorScreen.class);
        context.waitTicks(3);
    }

    private void testAnchorFieldOffset() {
        BlockPos anchorPos = new BlockPos(1600, 80, 1600);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.getInventory().clearContent();
            player.teleportTo(level, anchorPos.getX() + 0.5, anchorPos.getY(), anchorPos.getZ() - 1.6,
                    Set.of(), 0.0f, 30.0f, true);
        });
        context.waitTicks(20);
        server((level, player) -> {
            for (BlockPos p : BlockPos.betweenClosed(anchorPos.offset(-4, -6, -4), anchorPos.offset(4, 18, 4))) {
                level.setBlock(p, p.getY() == anchorPos.getY() - 1 && p.getZ() < anchorPos.getZ()
                        ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState(), 2);
            }
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            anchorAt(level, anchorPos).initializeField(level, player);
            // Again: the player fell while the floor did not exist yet
            player.teleportTo(level, anchorPos.getX() + 0.5, anchorPos.getY(), anchorPos.getZ() - 1.6,
                    Set.of(), 0.0f, 30.0f, true);
        });
        context.waitTicks(10);

        // Through the screen, so both payloads carry the offset
        openAnchorScreen();
        context.runOnClient(client -> {
            ChronoAnchorScreen screen = ChronoAnchorScreen.getActiveInstanceForTest();
            screen.setDraftRadiusForTest(8.0);
            screen.setDraftOffsetForTest(new Vec3i(0, 6, 0));
            screen.resize(screen.width, screen.height);
        });
        context.waitTicks(3);
        context.takeScreenshot("v18_anchor_offset");
        context.clickScreenButton("Done");
        context.waitTicks(10);

        UUID above = spawnCow(anchorPos.above(13));
        UUID below = spawnCow(anchorPos.below(4));
        context.waitTicks(10);
        server((level, player) -> check(fieldAt(level, anchorPos).getAnchorOffset().equals(new Vec3i(0, 6, 0)),
                "radius 8 + Y=6 gave offset " + fieldAt(level, anchorPos).getAnchorOffset()));
        int[] ran = ticksRun(above, below);
        check(ran[0] <= 15, "the cow 13 above the anchor was not slowed: " + ran[0] + "/40 ticks");
        check(ran[1] >= 35, "the cow 4 below the anchor was slowed: " + ran[1] + "/40 ticks");

        server((level, player) -> {
            configure(level, player, anchorPos, TimeMode.STASIS, FieldShape.SPHERE, 8.0, new Vec3i(0, 6, 0));
        });
        context.waitTicks(10);
        ran = ticksRun(above);
        check(ran[0] == 0, "precondition: the cow above is not frozen: " + ran[0] + "/40 ticks");
        server((level, player) -> configure(level, player, anchorPos, TimeMode.STASIS, FieldShape.SPHERE, 8.0, Vec3i.ZERO));
        context.waitTicks(10);
        ran = ticksRun(above);
        check(ran[0] >= 35, "the cow left outside after the move is still slowed: " + ran[0] + "/40 ticks");

        server((level, player) -> {
            configure(level, player, anchorPos, TimeMode.DILATION, FieldShape.SPHERE, 8.0, new Vec3i(0, 20, 0));
            ChronoField field = fieldAt(level, anchorPos);
            check(field.getAnchorOffset().equals(new Vec3i(0, 7, 0)), "Y=20 was not clamped: " + field.getAnchorOffset());
            check(field.contains(anchorPos), "the anchor left its own field");

            ChronoField loaded = ChronoField.loadFromTag(field.saveToTag());
            check(loaded.getAnchorOffset().equals(field.getAnchorOffset()) && loaded.getCenter().equals(field.getCenter()),
                    "the offset did not survive save/load: " + loaded.getAnchorOffset());

            configure(level, player, anchorPos, TimeMode.DILATION, FieldShape.SPHERE, 4.0, field.getAnchorOffset());
            check(field.getAnchorOffset().equals(new Vec3i(0, 3, 0)),
                    "shrinking the radius did not re-clamp: " + field.getAnchorOffset());

            // A caliper box that does not contain its anchor
            anchorAt(level, anchorPos).applyCustomBoxBounds(level, anchorPos.offset(3, 0, 3), anchorPos.offset(8, 3, 5), player);
        });
        context.waitTicks(10);
        AABB custom = compute((level, player) -> fieldAt(level, anchorPos).getBoundingBox());
        openAnchorScreen();
        context.clickScreenButton("Done");
        context.waitTicks(10);
        server((level, player) -> {
            ChronoField field = fieldAt(level, anchorPos);
            check(field.getBoundingBox().equals(custom), "Done without edits changed the caliper box: " + field.getBoundingBox());
            configure(level, player, anchorPos, TimeMode.STASIS, FieldShape.BOX, field.getRadius(), field.getAnchorOffset());
            check(field.getBoundingBox().equals(custom), "a mode change moved the caliper box: " + field.getBoundingBox());

            Vec3i wanted = field.getAnchorOffset().offset(0, -1, 0);
            configure(level, player, anchorPos, TimeMode.STASIS, FieldShape.BOX, field.getRadius(), wanted);
            AABB moved = field.getBoundingBox();
            check(moved.getXsize() == custom.getXsize() && moved.getYsize() == custom.getYsize()
                    && moved.getZsize() == custom.getZsize(), "moving changed the caliper box size: " + moved);
            check(field.contains(anchorPos), "a moved caliper box does not contain the anchor: " + moved);
            check(moved.minX == Math.rint(moved.minX) && moved.minY == Math.rint(moved.minY)
                    && moved.minZ == Math.rint(moved.minZ), "the box was not moved by whole blocks: " + moved);

            ChronoFieldManager.get(level).removeField(field.getId());
            level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
            for (Entity e : level.getEntitiesOfClass(Cow.class, new AABB(anchorPos).inflate(20))) e.discard();
        });
        context.waitTicks(5);
    }
}
