package com.chronofield.gametest;

import net.minecraft.world.level.block.entity.HopperBlockEntity;
import com.chronofield.ChronoFieldMod;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.chat.contents.TranslatableContents;
import com.chronofield.network.UpdateEraPayload;
import com.chronofield.network.OpenEraScreenPayload;
import com.chronofield.network.FieldSyncPayload;
import com.chronofield.network.EntityTimeOverridePayload;
import com.chronofield.feature.SyncLinks;
import com.chronofield.core.GateMath;
import com.chronofield.core.GateRecording;
import com.chronofield.loop.LoopRecorder;
import com.chronofield.network.UpdateGatePayload;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ServerboundPickItemFromBlockPacket;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.players.NameAndId;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.animal.equine.Horse;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.level.storage.TagValueInput;
import java.util.Properties;
import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.ChronoGateBlock;
import com.chronofield.block.ChronoGateBlockEntity;
import com.chronofield.block.PhaseBlock;
import com.chronofield.client.ClientFieldCache;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.entity.ReturnPearlEntity;
import com.chronofield.client.screen.ChronoAnchorScreen;
import com.chronofield.client.screen.ChronoGateScreen;
import com.chronofield.core.GateSettings;
import com.chronofield.feature.ChronoGates;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.FieldShape;
import com.chronofield.core.TimeMode;
import com.chronofield.network.UpdateAnchorPayload;
import com.chronofield.registry.ModRegistry;
import com.chronofield.block.EraShifterBlockEntity;
import com.chronofield.client.screen.EraShifterScreen;
import com.chronofield.core.EraRegion;
import com.chronofield.core.EraRules;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LeafLitterBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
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
    /** The server under test: the singleplayer one, or a dedicated one. */
    private TestServerContext host;
    private final List<String> failures = new ArrayList<>();
    private String phaseField;

    @Override
    public void runTest(ClientGameTestContext context) {
        String filter = System.getProperty("chronofield.testFilter", "").trim().toLowerCase(Locale.ROOT);
        boolean all = filter.isEmpty() || filter.contains("v18") || "v18".contains(filter);
        boolean offset = all || filter.contains("offset");
        boolean phase = all || filter.contains("phase");
        boolean pearl = all || filter.contains("return");
        boolean sync = all || filter.contains("sync");
        boolean gate = all || filter.contains("gate");
        boolean era = all || filter.contains("era");
        boolean mp = all || filter.contains("mp");
        boolean features = offset || phase || pearl || sync || gate || era;
        if (!features && !mp) return;
        this.context = context;
        if (features) try (TestSingleplayerContext world = context.worldBuilder().create()) {
            use(world);
            context.waitTicks(30);
            if (offset) testAnchorFieldOffset();
            if (offset) testMovedLoop();
            if (phase) testPhaseBlock();
            if (pearl) testReturnPearl();
            if (sync) testSyncArrow();
            if (gate) testChronoGate();
            if (gate) testGateBlocks();
            if (era) testEraShifter();
        }
        if (mp) testMultiplayer();
        if (!failures.isEmpty()) {
            throw new AssertionError("ChronoFieldV18GameTest FAILED:\n - " + String.join("\n - ", failures));
        }
        ChronoFieldMod.LOGGER.info("[V18Test] ALL CHECKS PASSED");
    }

    private void server(BiConsumer<ServerLevel, ServerPlayer> action) {
        host.runOnServer(server -> {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            action.accept(player.level(), player);
        });
    }

    private <T> T compute(BiFunction<ServerLevel, ServerPlayer, T> action) {
        return host.computeOnServer(server -> {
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

    /** A loop left playing by a field moved off it would hand out its blocks again every round. */
    private void testMovedLoop() {
        BlockPos anchorPos = new BlockPos(1700, 80, 1600);
        BlockPos ore = anchorPos.offset(6, 0, 0);
        server((level, player) -> player.teleportTo(level, anchorPos.getX() + 3.5, anchorPos.getY(),
                anchorPos.getZ() + 0.5, Set.of(), 0.0f, 0.0f, true));
        context.waitTicks(20);
        server((level, player) -> {
            for (BlockPos p : BlockPos.betweenClosed(anchorPos.offset(-9, -1, -9), anchorPos.offset(9, -1, 9))) {
                level.setBlock(p, Blocks.STONE.defaultBlockState(), 2);
            }
            player.teleportTo(level, anchorPos.getX() + 3.5, anchorPos.getY(), anchorPos.getZ() + 0.5,
                    Set.of(), 0.0f, 0.0f, true);
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            anchorAt(level, anchorPos).initializeField(level, player);
            level.setBlock(ore, Blocks.EMERALD_BLOCK.defaultBlockState(), 3);
            configure(level, player, anchorPos, TimeMode.LOOP, FieldShape.SPHERE, 8.0, Vec3i.ZERO);
            ChronoField field = fieldAt(level, anchorPos);
            field.getLoopRecorder().startRecording(level, field, 40);
        });
        context.waitTicks(10);
        server((level, player) -> level.setBlock(ore, Blocks.AIR.defaultBlockState(), 3));
        context.waitTicks(33);
        server((level, player) -> {
            check(fieldAt(level, anchorPos).getLoopRecorder().getState() == LoopRecorder.State.PLAYING
                    && level.getBlockState(ore).is(Blocks.EMERALD_BLOCK), "the loop did not bring the block back");
            configure(level, player, anchorPos, TimeMode.LOOP, FieldShape.SPHERE, 8.0, Vec3i.ZERO);
            check(fieldAt(level, anchorPos).getLoopRecorder().getState() == LoopRecorder.State.PLAYING,
                    "applying the same settings stopped the loop");
            configure(level, player, anchorPos, TimeMode.LOOP, FieldShape.SPHERE, 8.0, new Vec3i(-6, 0, 0));
            LoopRecorder loop = fieldAt(level, anchorPos).getLoopRecorder();
            check(loop.getState() == LoopRecorder.State.IDLE && loop.getRecordedLayerCount() == 0,
                    "moving the field kept its loop: " + loop.getState());
            check(level.getBlockState(ore).isAir(), "moving the field left the loop's block in the world");
        });
        for (int i = 0; i < 50; i++) {
            context.waitTick();
            server((level, player) -> check(level.getBlockState(ore).isAir(), "the old loop still restores blocks"));
        }
        server((level, player) -> level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3));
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

    // ---- F2: Phase Block ----

    private static BlockState phase(PhaseBlock.Phase phase, boolean inverted) {
        return ModRegistry.PHASE_BLOCK.defaultBlockState()
                .setValue(PhaseBlock.PHASE, phase).setValue(PhaseBlock.INVERTED, inverted);
    }

    private boolean solid(BlockPos pos) {
        return compute((level, player) -> level.getBlockState(pos).getValue(PhaseBlock.SOLID));
    }

    /** Puts a temporary field over {@code pos}, or removes the previous one when {@code mode} is null. */
    private void timeAt(BlockPos pos, TimeMode mode, double scale) {
        server((level, player) -> {
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            if (phaseField != null) manager.removeField(phaseField);
            phaseField = mode == null ? null : manager.createTemporarySphereField(
                    "v18_phase_", Vec3.atCenterOf(pos), 4.0, mode, scale, 1200, player.getUUID()).getId();
        });
        context.waitTicks(6);
    }

    private UUID shootAt(BlockPos pos) {
        return compute((level, player) -> {
            Arrow arrow = new Arrow(level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() - 2.5,
                    new ItemStack(Items.ARROW), null);
            arrow.setNoGravity(true);
            arrow.shoot(0.0, 0.0, 1.0, 1.0f, 0.0f);
            level.addFreshEntity(arrow);
            return arrow.getUUID();
        });
    }

    private static BlockHitResult hitOn(BlockPos pos, Direction face) {
        return new BlockHitResult(Vec3.atCenterOf(pos).relative(face, 0.5), face, pos, false);
    }

    private void testPhaseBlock() {
        BlockPos base = new BlockPos(2000, 80, 2000);
        BlockPos pos = base.offset(0, 1, 0);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.getInventory().clearContent();
            player.teleportTo(level, base.getX() + 0.5, base.getY(), base.getZ() - 5.5, Set.of(), 0.0f, 10.0f, true);
        });
        context.waitTicks(20);
        server((level, player) -> {
            for (BlockPos p : BlockPos.betweenClosed(base.offset(-8, -1, -8), base.offset(8, 6, 8))) {
                level.setBlock(p, p.getY() == base.getY() - 1 ? Blocks.SMOOTH_STONE.defaultBlockState()
                        : Blocks.AIR.defaultBlockState(), 2);
            }
            player.teleportTo(level, base.getX() + 0.5, base.getY(), base.getZ() - 5.5, Set.of(), 0.0f, 10.0f, true);
            level.setBlock(pos, ModRegistry.PHASE_BLOCK.defaultBlockState(), 3);
        });
        context.waitTicks(6);

        server((level, player) -> {
            BlockState state = level.getBlockState(pos);
            check(!state.getValue(PhaseBlock.SOLID), "a default phase block is solid with no field");
            check(state.getCollisionShape(level, pos).isEmpty(), "an open phase block has collision");
            check(state.isPathfindable(PathComputationType.LAND), "mobs cannot path through an open phase block");
            check(!state.canBeReplaced(Fluids.WATER), "a bucket could overwrite an open phase block");
        });
        UUID through = shootAt(pos);
        context.waitTicks(15);
        server((level, player) -> {
            Entity arrow = level.getEntity(through);
            check(arrow != null && arrow.getZ() > pos.getZ() + 2,
                    "the arrow did not fly through the open block: " + (arrow == null ? "gone" : arrow.position()));
            if (arrow != null) arrow.discard();
        });

        timeAt(pos, TimeMode.STASIS, 0.0);
        check(solid(pos), "a Stasis field did not make it solid");
        server((level, player) -> {
            BlockState state = level.getBlockState(pos);
            check(!state.getCollisionShape(level, pos).isEmpty() && !state.isPathfindable(PathComputationType.LAND),
                    "a solid phase block is not a full cube");
        });
        timeAt(pos, null, 0.0);
        check(!solid(pos), "removing the Stasis field did not open it");

        // Arrows are frozen by Stasis, so the sticking check uses a block that is solid without a field
        server((level, player) -> level.setBlock(pos, phase(PhaseBlock.Phase.STASIS, true), 3));
        context.waitTicks(6);
        check(solid(pos), "inverted: not solid with no field");
        UUID stuck = shootAt(pos);
        context.waitTicks(15);
        server((level, player) -> {
            Entity arrow = level.getEntity(stuck);
            check(arrow != null && arrow.getZ() < pos.getZ() + 0.1,
                    "the arrow did not stick in the solid block: " + (arrow == null ? "gone" : arrow.position()));
            if (arrow != null) arrow.discard();
        });
        timeAt(pos, TimeMode.STASIS, 0.0);
        check(!solid(pos), "inverted: still solid in Stasis");
        timeAt(pos, null, 0.0);

        // Rewind needs recorded history, so it is checked with an anchor below
        TimeMode[] modes = {TimeMode.STASIS, TimeMode.DILATION, TimeMode.DILATION, TimeMode.DILATION};
        double[] scales = {0.0, 0.25, 1.0, 2.0};
        PhaseBlock.Phase[] phases = {PhaseBlock.Phase.STASIS, PhaseBlock.Phase.SLOW, PhaseBlock.Phase.NORMAL,
                PhaseBlock.Phase.FAST, PhaseBlock.Phase.REWIND};
        for (int i = 0; i < modes.length; i++) {
            timeAt(pos, modes[i], scales[i]);
            for (PhaseBlock.Phase wanted : PhaseBlock.Phase.values()) {
                server((level, player) -> level.setBlock(pos, phase(wanted, false), 3));
                context.waitTicks(4);
                check(solid(pos) == (wanted == phases[i]),
                        "phase " + wanted + " in " + modes[i] + " x" + scales[i] + ": solid=" + solid(pos));
            }
        }
        timeAt(pos, null, 0.0);

        // Waits for a standing player
        server((level, player) -> {
            level.setBlock(pos, phase(PhaseBlock.Phase.STASIS, false), 3);
            player.teleportTo(level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, Set.of(), 0.0f, 10.0f, true);
        });
        context.waitTicks(10);
        timeAt(pos, TimeMode.STASIS, 0.0);
        context.waitTicks(10);
        check(!solid(pos), "it solidified around a standing player");
        server((level, player) -> player.teleportTo(level, base.getX() + 0.5, base.getY(), base.getZ() - 5.5,
                Set.of(), 0.0f, 10.0f, true));
        context.waitTicks(10);
        check(solid(pos), "it did not solidify after the player left");
        timeAt(pos, null, 0.0);

        // Group settings and copying on placement
        BlockPos wall = base.offset(-5, 0, 3);
        BlockPos apart = wall.offset(4, 0, 0);
        server((level, player) -> {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
            for (int x = 0; x < 3; x++) {
                for (int y = 0; y < 3; y++) level.setBlock(wall.offset(x, y, 0), phase(PhaseBlock.Phase.STASIS, false), 3);
            }
            level.setBlock(apart, phase(PhaseBlock.Phase.STASIS, false), 3);

            level.getBlockState(wall).useWithoutItem(level, player, hitOn(wall, Direction.NORTH));
            player.setShiftKeyDown(true);
            level.getBlockState(wall).useWithoutItem(level, player, hitOn(wall, Direction.NORTH));
            player.setShiftKeyDown(false);
            for (int x = 0; x < 3; x++) {
                for (int y = 0; y < 3; y++) {
                    BlockState state = level.getBlockState(wall.offset(x, y, 0));
                    check(state.getValue(PhaseBlock.PHASE) == PhaseBlock.Phase.SLOW && state.getValue(PhaseBlock.INVERTED),
                            "the wall block " + x + "," + y + " missed the group change: " + state);
                }
            }
            BlockState other = level.getBlockState(apart);
            check(other.getValue(PhaseBlock.PHASE) == PhaseBlock.Phase.STASIS && !other.getValue(PhaseBlock.INVERTED),
                    "a separate block changed with the group: " + other);

            ItemStack stack = new ItemStack(ModRegistry.PHASE_BLOCK_ITEM, 4);
            player.setItemInHand(InteractionHand.MAIN_HAND, stack);
            player.gameMode.useItemOn(player, level, stack, InteractionHand.MAIN_HAND, hitOn(wall, Direction.NORTH));
            BlockState placed = level.getBlockState(wall.north());
            check(placed.is(ModRegistry.PHASE_BLOCK) && placed.getValue(PhaseBlock.PHASE) == PhaseBlock.Phase.SLOW
                    && placed.getValue(PhaseBlock.INVERTED), "the placed neighbour did not copy the settings: " + placed);
            check(level.getBlockState(wall).getValue(PhaseBlock.PHASE) == PhaseBlock.Phase.SLOW,
                    "placing a block also cycled the clicked one");
            player.getInventory().clearContent();
        });

        // A block placed while a field records must survive that field rewinding
        BlockPos anchorPos = base.offset(5, 0, 3);
        BlockPos recorded = anchorPos.offset(0, 1, 0);
        BlockPos rewinding = anchorPos.offset(1, 1, 0);
        server((level, player) -> {
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            anchorAt(level, anchorPos).initializeField(level, player);
            configure(level, player, anchorPos, TimeMode.DILATION, FieldShape.SPHERE, 3.0, Vec3i.ZERO);
        });
        context.waitTicks(10);
        server((level, player) -> {
            level.setBlock(recorded, phase(PhaseBlock.Phase.SLOW, false), 3);
            level.setBlock(rewinding, phase(PhaseBlock.Phase.REWIND, false), 3);
        });
        context.waitTicks(100);
        check(solid(recorded), "precondition: the SLOW block is not solid in the slow anchor field");
        server((level, player) -> {
            ChronoField field = fieldAt(level, anchorPos);
            field.startRewind(field.getCausalityRecorder().recordedTickCount(), -1.0);
        });
        context.waitTicks(10);
        server((level, player) -> check(fieldAt(level, anchorPos).getMode() == TimeMode.REWIND,
                "precondition: the anchor field is not rewinding"));
        check(solid(rewinding) && !solid(recorded), "the REWIND block is not the solid one during a rewind");
        context.waitTicks(200);
        server((level, player) -> {
            check(fieldAt(level, anchorPos).getMode() == TimeMode.DILATION, "precondition: the rewind did not finish");
            BlockState state = level.getBlockState(recorded);
            check(state.is(ModRegistry.PHASE_BLOCK) && state.getValue(PhaseBlock.PHASE) == PhaseBlock.Phase.SLOW
                    && state.getValue(PhaseBlock.SOLID), "the phase block did not survive the rewind: " + state);
            check(level.getBlockState(rewinding).is(ModRegistry.PHASE_BLOCK), "the second phase block was rewound away");
            ChronoFieldManager.get(level).removeField(fieldAt(level, anchorPos).getId());
            level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(recorded, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(rewinding, Blocks.AIR.defaultBlockState(), 3);

            for (BlockPos p : BlockPos.betweenClosed(base.offset(-8, 0, -1), base.offset(8, 5, 6))) {
                level.setBlock(p, p.getZ() == base.getZ() + 3 && Math.abs(p.getX() - base.getX()) <= 4
                        && p.getY() <= base.getY() + 3 ? Blocks.QUARTZ_BLOCK.defaultBlockState()
                        : Blocks.AIR.defaultBlockState(), 2);
            }
            level.setBlock(base.offset(1, 1, 0), phase(PhaseBlock.Phase.STASIS, true), 3);
            level.setBlock(base.offset(-1, 1, 0), phase(PhaseBlock.Phase.STASIS, false), 3);
            player.teleportTo(level, base.getX() + 0.5, base.getY() + 0.5, base.getZ() - 2.8, Set.of(), 0.0f, 12.0f, true);
        });
        context.waitTicks(40);
        context.takeScreenshot("v18_phase_block");
    }

    // ---- F3: Return Pearl ----

    private static final BlockPos PEARL_BASE = new BlockPos(2400, 80, 2400);
    private static final Vec3 PEARL_START = Vec3.atBottomCenterOf(PEARL_BASE);

    /** A fresh pearl in hand, no cooldown, standing on the start spot looking along the platform. */
    private void readyPearl(float pitch) {
        server((level, player) -> {
            player.getInventory().clearContent();
            player.setHealth(player.getMaxHealth());
            ItemStack stack = new ItemStack(ModRegistry.RETURN_PEARL_ITEM);
            player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(stack));
            player.setItemInHand(InteractionHand.MAIN_HAND, stack);
            player.teleportTo(level, PEARL_START.x, PEARL_START.y, PEARL_START.z, Set.of(), 0.0f, pitch, true);
        });
        context.waitTicks(10);
    }

    private void usePearl(InteractionHand hand, boolean sneak) {
        server((level, player) -> {
            player.setShiftKeyDown(sneak);
            player.gameMode.useItem(player, level, player.getItemInHand(hand), hand);
            player.setShiftKeyDown(false);
        });
    }

    private Vec3 position() {
        return compute((level, player) -> player.position());
    }

    private int pearlsInFlight() {
        return compute((level, player) -> level.getEntitiesOfClass(ReturnPearlEntity.class,
                new AABB(PEARL_BASE).inflate(64)).size());
    }

    private boolean pearlOnCooldown() {
        return compute((level, player) -> player.getCooldowns().isOnCooldown(new ItemStack(ModRegistry.RETURN_PEARL_ITEM)));
    }

    /** Throws from the start spot and waits for the landing. */
    private void throwAway() {
        readyPearl(10.0f);
        usePearl(InteractionHand.MAIN_HAND, false);
        context.waitTicks(20);
        check(position().distanceTo(PEARL_START) > 3.0, "the throw did not teleport: " + position());
    }

    private void checkBack(String what) {
        check(position().distanceTo(PEARL_START) < 0.1, what + ": not back at the start: " + position());
    }

    private void testReturnPearl() {
        int cooldown = ChronoFieldConfig.get().returnPearlCooldownTicks;
        ChronoFieldConfig.get().returnPearlCooldownTicks = 40;
        server((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            player.teleportTo(level, PEARL_START.x, PEARL_START.y + 1, PEARL_START.z, Set.of(), 0.0f, 10.0f, true);
        });
        context.waitTicks(20);
        server((level, player) -> {
            for (BlockPos p : BlockPos.betweenClosed(PEARL_BASE.offset(-6, -1, -6), PEARL_BASE.offset(6, 8, 30))) {
                level.setBlock(p, p.getY() == PEARL_BASE.getY() - 1 ? Blocks.SMOOTH_STONE.defaultBlockState()
                        : Blocks.AIR.defaultBlockState(), 2);
            }
        });

        // Throw, teleport, and back after the delay
        throwAway();
        server((level, player) -> {
            check(player.getMainHandItem().getDamageValue() == 1,
                    "one throw cost " + player.getMainHandItem().getDamageValue() + " durability");
            check(player.getHealth() < player.getMaxHealth(), "landing did no damage");
        });
        check(!pearlOnCooldown(), "the cooldown started before the run ended");
        context.waitTicks(40);
        check(position().distanceTo(PEARL_START) > 3.0, "back too early");
        context.waitTicks(40);
        checkBack("after the delay");
        check(pearlOnCooldown(), "no cooldown after the return");
        context.waitTicks(45);
        check(!pearlOnCooldown(), "the normal cooldown is too long");

        // Sneak-use with nothing running
        readyPearl(10.0f);
        usePearl(InteractionHand.MAIN_HAND, true);
        context.waitTicks(3);
        check(pearlsInFlight() == 0 && position().distanceTo(PEARL_START) < 0.1, "sneak-use threw a pearl");
        server((level, player) -> check(player.getMainHandItem().getDamageValue() == 0, "sneak-use cost durability"));

        // While away: use throws nothing, sneak-use with the offhand pearl cancels
        throwAway();
        Vec3 away = position();
        server((level, player) -> player.setItemInHand(InteractionHand.OFF_HAND,
                new ItemStack(ModRegistry.RETURN_PEARL_ITEM)));
        usePearl(InteractionHand.MAIN_HAND, false);
        usePearl(InteractionHand.OFF_HAND, false);
        context.waitTicks(2);
        check(pearlsInFlight() == 0, "a second pearl was thrown while away");
        usePearl(InteractionHand.OFF_HAND, true);
        context.waitTicks(60);
        check(pearlOnCooldown(), "the cancel cooldown is not double");
        context.waitTicks(30);
        check(!pearlOnCooldown(), "the cancel cooldown is more than double");
        check(position().distanceTo(away) < 0.1, "the cancelled return still happened: " + position());

        // The item can be gone
        throwAway();
        server((level, player) -> player.getInventory().clearContent());
        context.waitTicks(80);
        checkBack("without the item");

        // Frozen in Stasis, the countdown waits
        throwAway();
        String[] stasis = new String[1];
        server((level, player) -> stasis[0] = ChronoFieldManager.get(level).createTemporarySphereField(
                "v18_pearl_", player.position(), 3.0, TimeMode.STASIS, 0.0, 1200, null).getId());
        context.waitTicks(100);
        check(position().distanceTo(PEARL_START) > 3.0, "returned while frozen in Stasis");
        server((level, player) -> ChronoFieldManager.get(level).removeField(stasis[0]));
        context.waitTicks(90);
        checkBack("after the Stasis ended");

        // A blocked return point: the first free spot above
        throwAway();
        server((level, player) -> {
            level.setBlock(PEARL_BASE, Blocks.STONE.defaultBlockState(), 2);
            level.setBlock(PEARL_BASE.above(), Blocks.STONE.defaultBlockState(), 2);
        });
        context.waitTicks(90);
        check(position().distanceTo(PEARL_START.add(0, 2, 0)) < 0.1, "blocked return went to " + position());

        // A 1.5 block high space still counts as fitting
        server((level, player) -> {
            level.setBlock(PEARL_BASE, Blocks.AIR.defaultBlockState(), 2);
            level.setBlock(PEARL_BASE.above(), Blocks.AIR.defaultBlockState(), 2);
        });
        throwAway();
        server((level, player) -> {
            level.setBlock(PEARL_BASE.above(), Blocks.STONE_SLAB.defaultBlockState()
                    .setValue(SlabBlock.TYPE, SlabType.TOP), 2);
        });
        context.waitTicks(90);
        checkBack("under a top slab");
        server((level, player) -> level.setBlock(PEARL_BASE.above(), Blocks.AIR.defaultBlockState(), 2));

        // Sneak-use mid-flight, and a pearl that vanishes mid-flight
        for (boolean cancel : new boolean[]{true, false}) {
            readyPearl(-80.0f);
            usePearl(InteractionHand.MAIN_HAND, false);
            context.waitTicks(3);
            check(pearlsInFlight() == 1, "no pearl in flight");
            if (cancel) {
                usePearl(InteractionHand.MAIN_HAND, true);
            } else {
                server((level, player) -> level.getEntitiesOfClass(ReturnPearlEntity.class,
                        new AABB(PEARL_BASE).inflate(64)).forEach(Entity::discard));
            }
            context.waitTicks(3);
            check(pearlsInFlight() == 0, "the pearl is still flying (cancel=" + cancel + ")");
            check(pearlOnCooldown(), "the run did not end (cancel=" + cancel + ")");
            context.waitTicks(45);
            check(!pearlOnCooldown(), "wrong cooldown (cancel=" + cancel + ")");
            usePearl(InteractionHand.MAIN_HAND, false);
            context.waitTicks(2);
            check(pearlsInFlight() == 1, "the run got stuck (cancel=" + cancel + ")");
            usePearl(InteractionHand.MAIN_HAND, true);
            check(position().distanceTo(PEARL_START) < 0.1, "a pearl that never landed moved the player");
        }

        // Riding: landing leaves the boat
        readyPearl(10.0f);
        UUID boat = compute((level, player) -> {
            Entity entity = EntityTypes.OAK_BOAT.create(level, EntitySpawnReason.COMMAND);
            entity.snapTo(PEARL_START.x, PEARL_START.y, PEARL_START.z);
            level.addFreshEntity(entity);
            player.startRiding(entity, true, false);
            return entity.getUUID();
        });
        context.waitTicks(5);
        usePearl(InteractionHand.MAIN_HAND, false);
        context.waitTicks(20);
        server((level, player) -> {
            check(!player.isPassenger() && player.position().distanceTo(PEARL_START) > 3.0,
                    "landing did not leave the boat: " + player.position());
            level.getEntity(boat).discard();
        });
        context.waitTicks(80);
        check(position().distanceTo(PEARL_START) < 1.0, "no return to the spot ridden at: " + position());

        // Changing dimension ends the run
        throwAway();
        Vec3 elsewhere = PEARL_START.add(3, 0, 3);
        server((level, player) -> player.teleportTo(level.getServer().getLevel(Level.NETHER), 0.5, 100, 0.5,
                Set.of(), 0.0f, 0.0f, true));
        context.waitTicks(5);
        server((level, player) -> player.teleportTo(level.getServer().overworld(), elsewhere.x, elsewhere.y, elsewhere.z,
                Set.of(), 0.0f, 0.0f, true));
        context.waitTicks(100);
        check(position().distanceTo(elsewhere) < 0.1, "returned after a dimension change: " + position());

        // Death ends the run: no teleport after respawning
        throwAway();
        server((level, player) -> player.kill(level));
        context.waitTicks(3);
        server((level, player) -> player.connection.handleClientCommand(
                new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN)));
        context.waitTicks(20);
        context.runOnClient(client -> {
            if (client.gui.screen() instanceof net.minecraft.client.gui.screens.DeathScreen) client.gui.setScreen(null);
        });
        server((level, player) -> player.teleportTo(level, elsewhere.x, elsewhere.y, elsewhere.z,
                Set.of(), 0.0f, 0.0f, true));
        context.waitTicks(100);
        check(position().distanceTo(elsewhere) < 0.1, "returned after death: " + position());

        ChronoFieldConfig.get().returnPearlCooldownTicks = cooldown;
    }

    // ---- F4: Sync Arrow ----

    private static final BlockPos SYNC_BASE = new BlockPos(2800, 80, 2800);

    private UUID spawnHusk(int x) {
        return compute((level, player) -> {
            Husk husk = EntityTypes.HUSK.create(level, EntitySpawnReason.COMMAND);
            husk.setNoAi(true);
            husk.setPersistenceRequired();
            husk.snapTo(SYNC_BASE.getX() + x + 0.5, SYNC_BASE.getY(), SYNC_BASE.getZ() + 0.5);
            level.addFreshEntity(husk);
            return husk.getUUID();
        });
    }

    /** Fires an arrow of the given kind into the target from two blocks away and checks that it did harm. */
    private void shootInto(UUID target, Item arrowItem, boolean ownedByPlayer) {
        float health = compute((level, player) -> {
            LivingEntity living = (LivingEntity) level.getEntity(target);
            Arrow arrow = new Arrow(level, living.getX(), living.getY() + living.getBbHeight() * 0.5,
                    living.getZ() - 2.0, new ItemStack(arrowItem), null);
            if (ownedByPlayer) arrow.setOwner(player);
            arrow.setNoGravity(true);
            arrow.shoot(0.0, 0.0, 1.0, 1.0f, 0.0f);
            level.addFreshEntity(arrow);
            return living.getHealth();
        });
        // Longer than the invulnerability after a hit, which does not run out on a mob frozen right afterwards
        context.waitTicks(14);
        server((level, player) -> check(((LivingEntity) level.getEntity(target)).getHealth() < health,
                "a " + arrowItem + " did not hit its target"));
    }

    private void link(UUID first, UUID second) {
        shootInto(first, ModRegistry.SYNC_ARROW_ITEM, true);
        shootInto(second, ModRegistry.SYNC_ARROW_ITEM, true);
    }

    private void freeze(UUID id, int ticks) {
        server((level, player) -> ChronoFieldManager.get(level).applyLocalEntityStasis(id, ticks));
    }

    private int ticksRunIn(UUID id, int serverTicks) {
        int before = compute((level, player) -> level.getEntity(id).tickCount);
        context.waitTicks(serverTicks);
        return compute((level, player) -> level.getEntity(id).tickCount) - before;
    }

    private void expectPace(UUID id, int min, int max, String what) {
        int ran = ticksRunIn(id, 20);
        check(ran >= min && ran <= max, what + ": ran " + ran + " of 20 ticks");
    }

    private boolean locallyFrozen(UUID id) {
        return compute((level, player) -> ChronoFieldManager.get(level).isEntityInLocalStasis(id));
    }

    private int stasisLeft(UUID id) {
        return compute((level, player) -> ChronoFieldManager.get(level).getLocalStasisRemaining(id));
    }

    private void kill(UUID id) {
        server((level, player) -> ((LivingEntity) level.getEntity(id)).kill(level));
    }

    private void discard(UUID... ids) {
        server((level, player) -> {
            for (UUID id : ids) {
                Entity entity = level.getEntity(id);
                if (entity != null) entity.discard();
            }
        });
        context.waitTicks(3);
    }

    private double clientTimeScale() {
        return context.computeOnClient(mc -> ClientFieldCache.localPlayerTimeScale(mc.player));
    }

    /** Blocks the player covers by holding forward for 20 ticks, as the server sees it; puts them back after. */
    private double walk() {
        Vec3 from = position();
        context.getInput().holdKeyFor(options -> options.keyUp, 20);
        context.waitTicks(5);
        double distance = position().distanceTo(from);
        server((level, player) -> player.teleportTo(level, from.x, from.y, from.z, Set.of(), 0.0f, 0.0f, true));
        context.waitTicks(5);
        return distance;
    }

    private void testSyncArrow() {
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.getInventory().clearContent();
            player.teleportTo(level, SYNC_BASE.getX() + 0.5, SYNC_BASE.getY() + 1, SYNC_BASE.getZ() - 8.5,
                    Set.of(), 0.0f, 0.0f, true);
        });
        context.waitTicks(20);
        server((level, player) -> {
            for (BlockPos p : BlockPos.betweenClosed(SYNC_BASE.offset(-16, -1, -14), SYNC_BASE.offset(32, 4, 14))) {
                level.setBlock(p, p.getY() == SYNC_BASE.getY() - 1 ? Blocks.SMOOTH_STONE.defaultBlockState()
                        : Blocks.AIR.defaultBlockState(), 2);
            }
        });

        // A freeze crosses the link and ends with its source
        UUID a = spawnHusk(0);
        UUID b = spawnHusk(10);
        link(a, b);
        shootInto(a, ModRegistry.CHRONO_ARROW_ITEM, true);
        expectPace(b, 0, 0, "partner of a chrono-frozen mob");
        for (int i = 0; i < 80 && locallyFrozen(a); i++) {
            context.waitTicks(1);
        }
        check(ticksRunIn(b, 3) > 0, "partner still frozen 3 ticks after the source thawed");

        // Slow and fast fields cross as well
        timeAt(SYNC_BASE, TimeMode.DILATION, 0.25);
        expectPace(b, 4, 6, "partner of a slowed mob");
        timeAt(SYNC_BASE, TimeMode.DILATION, 2.0);
        expectPace(b, 36, 44, "partner of a hastened mob");
        timeAt(SYNC_BASE, null, 1.0);
        expectPace(a, 19, 21, "source after the field is gone");
        expectPace(b, 19, 21, "partner after the field is gone");
        discard(a, b);

        // A third arrow only hurts; the link still ends on time and frees the partner
        a = spawnHusk(0);
        b = spawnHusk(10);
        link(a, b);
        freeze(a, 400);
        context.waitTicks(60);
        shootInto(b, ModRegistry.SYNC_ARROW_ITEM, true);
        context.waitTicks(55);
        expectFrozen(b, "partner shortly before the link expires");
        context.waitTicks(20);
        check(ticksRunIn(b, 5) >= 4, "partner not freed when the link expired");
        check(locallyFrozen(a),
                "expiry of the link thawed the source");
        discard(a, b);

        // A real freeze on the partner outlives the link
        a = spawnHusk(0);
        b = spawnHusk(10);
        link(a, b);
        freeze(a, 400);
        context.waitTicks(122);
        shootInto(b, ModRegistry.CHRONO_ARROW_ITEM, true);
        int real = stasisLeft(b);
        check(real > ChronoFieldConfig.get().chronoArrowStasisTicks - 20, "no real freeze on the partner: " + real);
        check(ticksRunIn(b, real - 2) == 0, "the real freeze was cut short by the end of the link");
        context.waitTicks(4);
        check(ticksRunIn(b, 5) >= 4, "the real freeze never ended");
        discard(a, b);

        // Death and temporal protection end the link at once
        a = spawnHusk(0);
        b = spawnHusk(10);
        link(a, b);
        freeze(a, 200);
        expectFrozen(b, "before the source dies");
        kill(a);
        context.waitTicks(3);
        expectPace(b, 19, 21, "partner of a killed mob");
        discard(a, b);

        a = spawnHusk(0);
        b = spawnHusk(10);
        link(a, b);
        freeze(b, 200);
        expectFrozen(a, "linking works in both directions");
        ward(a);
        context.waitTicks(3);
        expectPace(a, 19, 21, "warded partner");
        discard(a, b);

        // A warded mob takes no mark, and hitting the same mob twice links nothing
        a = spawnHusk(0);
        b = spawnHusk(10);
        UUID warded = spawnHusk(20);
        ward(warded);
        shootInto(a, ModRegistry.SYNC_ARROW_ITEM, true);
        shootInto(warded, ModRegistry.SYNC_ARROW_ITEM, true);
        shootInto(a, ModRegistry.SYNC_ARROW_ITEM, true);
        shootInto(b, ModRegistry.SYNC_ARROW_ITEM, true);
        freeze(a, 100);
        expectFrozen(b, "the first mark survives a warded hit and a repeated hit");
        discard(a, b, warded);
        context.waitTicks(5);

        // A Kinetic field changes its scale every tick: the borrowed time must still add up
        UUID kinetic = spawnHusk(0);
        server((level, player) -> {
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            int ran = 0;
            for (int i = 0; i < 40; i++) {
                manager.setLinkedTime(level.getEntity(kinetic), 0.3 + i * 0.001, 40);
                ran += manager.getLinkedTime(kinetic).ticksToRun;
            }
            check(ran >= 11 && ran <= 13, "a borrowed scale that changes every tick ran " + ran + "/40 ticks");
            manager.clearLinkedTime(level.getEntity(kinetic));
        });
        discard(kinetic);

        testSyncPlayer();
        context.waitTicks(5);
    }

    private void expectFrozen(UUID id, String what) {
        context.waitTicks(2);
        check(ticksRunIn(id, 10) == 0, what + ": not frozen");
    }

    private void ward(UUID id) {
        server((level, player) -> ((LivingEntity) level.getEntity(id)).addEffect(
                new MobEffectInstance(ModRegistry.TEMPORAL_IMMUNITY_EFFECT, 1200)));
    }

    private void testSyncPlayer() {
        server((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            player.setHealth(player.getMaxHealth());
            player.teleportTo(level, SYNC_BASE.getX() - 9.5, SYNC_BASE.getY(), SYNC_BASE.getZ() - 8.5,
                    Set.of(), 0.0f, 0.0f, true);
        });
        context.waitTicks(20);
        double normal = walk();
        check(normal > 2.0, "the walking probe did not move: " + normal);

        UUID husk = spawnHusk(10);
        UUID self = compute((level, player) -> player.getUUID());
        shootInto(self, ModRegistry.SYNC_ARROW_ITEM, false);
        shootInto(husk, ModRegistry.SYNC_ARROW_ITEM, false);

        timeAt(SYNC_BASE.offset(10, 0, 0), TimeMode.DILATION, 0.25);
        check(Math.abs(clientTimeScale() - 0.25) < 0.01, "client not slowed by the link: " + clientTimeScale());
        double slowed = walk();
        check(slowed > 0.2 && slowed < normal * 0.5, "linked player walked " + slowed + " slowed, " + normal + " normally");
        timeAt(SYNC_BASE, null, 1.0);
        check(clientTimeScale() == 1.0, "client still slowed: " + clientTimeScale());

        freeze(husk, 70);
        context.waitTicks(4);
        check(clientTimeScale() == 0.0, "client not frozen by the link: " + clientTimeScale());
        check(compute((level, player) -> ChronoFieldManager.get(level).isStasisFrozen(player.getUUID())),
                "server does not hold the linked player");
        double held = walk();
        check(held < 0.05, "a link-frozen player moved " + held);
        context.waitTicks(50);
        check(clientTimeScale() == 1.0, "client still frozen after the source thawed");
        check(walk() > normal * 0.8, "player does not walk normally after the freeze");
        discard(husk);
        context.waitTicks(3);
    }

    // ---- F5: Chronometer Gate ----

    private static final BlockPos GATE_START = new BlockPos(3600, 80, 3600);
    private static final BlockPos GATE_FINISH = GATE_START.east(8);
    private static final double GATE_Z = GATE_START.getZ() + 0.5;

    private static ChronoGateBlockEntity gateAt(ServerLevel level, BlockPos pos) {
        return (ChronoGateBlockEntity) level.getBlockEntity(pos);
    }

    /** Teleports in steps short enough to count as moving, one per tick; x is relative to the start gate. */
    private void walkTrack(double fromX, double toX, double step) {
        int steps = (int) Math.round(Math.abs(toX - fromX) / step);
        for (int i = 1; i <= steps; i++) {
            standAt(fromX + Math.signum(toX - fromX) * step * i, 0.0);
            context.waitTicks(1);
        }
    }

    private void standAt(double x, double z) {
        server((level, player) -> player.teleportTo(level, GATE_START.getX() + x, GATE_START.getY(), GATE_Z + z,
                Set.of(), -90.0f, 0.0f, true));
    }

    /** From two blocks before the start to two past the finish. */
    private void runTrack(double step) {
        standAt(-2.0, 0.0);
        context.waitTicks(3);
        walkTrack(-2.0, 11.0, step);
    }

    private void placeGate(BlockPos pos) {
        standAt(pos.getX() - GATE_START.getX() - 1.5, 0.0);
        context.waitTicks(3);
        server((level, player) -> {
            ItemStack stack = new ItemStack(ModRegistry.CHRONO_GATE_ITEM);
            player.setItemInHand(InteractionHand.MAIN_HAND, stack);
            player.gameMode.useItemOn(player, level, stack, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atBottomCenterOf(pos), Direction.UP, pos.below(), false));
            player.getInventory().clearContent();
        });
        context.waitTicks(3);
    }

    private void gateSettings(boolean enabled, boolean recordOnRedstone, boolean replayOnRedstone, boolean repeat) {
        server((level, player) -> gateAt(level, GATE_START).apply(
                new GateSettings(enabled, recordOnRedstone, replayOnRedstone, repeat, true, 3), false));
    }

    private int lastTime() {
        return compute((level, player) -> {
            var run = gateAt(level, GATE_START).last();
            return run == null ? 0 : run.duration();
        });
    }

    private int bestTime() {
        return compute((level, player) -> {
            var run = gateAt(level, GATE_START).best();
            return run == null ? 0 : run.duration();
        });
    }

    private boolean running() {
        return compute((level, player) -> ChronoGates.hasRuns(level, GATE_START));
    }

    private static List<EchoPhantomEntity> ghostsIn(ServerLevel level) {
        return level.getEntitiesOfClass(EchoPhantomEntity.class, new AABB(GATE_START).inflate(24),
                EchoPhantomEntity::isGateGhost);
    }

    private int ghosts() {
        return compute((level, player) -> ghostsIn(level).size());
    }

    /** Whether a ghost shows at any point of the next {@code ticks}. */
    private boolean ghostWithin(int ticks) {
        for (int i = 0; i < ticks; i++) {
            if (ghosts() > 0) return true;
            context.waitTicks(1);
        }
        return false;
    }

    private void pulse(BlockPos gate) {
        server((level, player) -> level.setBlockAndUpdate(gate.south(), Blocks.REDSTONE_BLOCK.defaultBlockState()));
        context.waitTicks(2);
        server((level, player) -> level.setBlockAndUpdate(gate.south(), Blocks.AIR.defaultBlockState()));
        context.waitTicks(2);
    }

    private void testChronoGate() {
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.getInventory().clearContent();
        });
        standAt(0.0, 0.0);
        context.waitTicks(20);
        server((level, player) -> {
            for (BlockPos p : BlockPos.betweenClosed(GATE_START.offset(-14, -1, -10), GATE_START.offset(22, 6, 6))) {
                level.setBlock(p, p.getY() == GATE_START.getY() - 1 ? Blocks.SMOOTH_STONE.defaultBlockState()
                        : Blocks.AIR.defaultBlockState(), 2);
            }
        });

        // Placing two gates makes a track
        placeGate(GATE_START);
        placeGate(GATE_FINISH);
        server((level, player) -> {
            check(gateAt(level, GATE_START).role() == ChronoGateBlock.Role.START
                    && GATE_FINISH.equals(gateAt(level, GATE_START).partner()), "the first gate is not the start of a pair");
            check(gateAt(level, GATE_FINISH).role() == ChronoGateBlock.Role.FINISH
                    && GATE_START.equals(gateAt(level, GATE_FINISH).partner()), "the second gate is not the finish");
        });

        // A run is timed, stored, signalled and replayed
        runTrack(0.5);
        int first = lastTime();
        check(Math.abs(first - 16) <= 2, "8 blocks at half a block a tick took " + first + " ticks");
        check(bestTime() == first, "the first run is not the best");
        check(!running(), "the run did not end at the finish");
        server((level, player) -> check(gateAt(level, GATE_FINISH).comparatorSignal() == 15, "no finish signal"));
        standAt(4.0, -6.0);
        context.waitTicks(12);
        server((level, player) -> check(gateAt(level, GATE_FINISH).comparatorSignal() == 0, "the finish signal stayed on"));
        followGhost();
        check(ghostWithin(first + 25), "a repeating ghost did not come back");

        // The update tag carries nothing and a save keeps the times
        server((level, player) -> {
            ChronoGateBlockEntity start = gateAt(level, GATE_START);
            check(start.getUpdateTag(level.registryAccess()).isEmpty(), "the update tag is not empty");
            BlockEntity copy = BlockEntity.loadStatic(GATE_START, start.getBlockState(),
                    start.saveWithFullMetadata(level.registryAccess()), level.registryAccess());
            check(copy instanceof ChronoGateBlockEntity loaded && loaded.last() != null && loaded.best() != null
                            && loaded.last().duration() == start.last().duration()
                            && loaded.best().duration() == start.best().duration()
                            && GATE_FINISH.equals(loaded.partner()) && loaded.settings().equals(start.settings()),
                    "times, partner or settings lost in a save");
        });

        // The screen, through the block, the S2C and the C2S payload
        standAt(-1.5, 0.0);
        context.waitTicks(3);
        server((level, player) -> player.gameMode.useItemOn(player, level, ItemStack.EMPTY, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atBottomCenterOf(GATE_START), Direction.UP, GATE_START, false)));
        context.waitForScreen(ChronoGateScreen.class);
        context.waitTicks(3);
        context.takeScreenshot("v18_gate_screen");
        context.clickScreenButton("Replay: Repeat");
        context.clickScreenButton("Done");
        context.waitTicks(5);
        server((level, player) -> check(!gateAt(level, GATE_START).settings().repeat(), "the screen did not set Once"));

        // Once stops; a slower run races the best one and leaves it in place
        standAt(-2.0, 0.0);
        context.waitTicks(3);
        walkTrack(-2.0, 2.0, 0.25);
        check(ghosts() == 1, "no race ghost next to the runner: " + ghosts());
        walkTrack(2.0, 11.0, 0.25);
        int slow = lastTime();
        check(Math.abs(slow - 32) <= 2, "the slow run took " + slow + " ticks");
        check(bestTime() == first, "the slower run replaced the best");
        standAt(4.0, -6.0);
        check(ghostWithin(5), "no replay after the slow run");
        context.waitTicks(slow + 25);
        check(!ghostWithin(slow + 25), "a Once replay came back");

        // Screenshot: a ghost on its way between the two gates
        gateSettings(true, false, false, true);
        runTrack(0.25);
        server((level, player) -> player.teleportTo(level, GATE_START.getX() + 4.5, GATE_START.getY() + 1.0,
                GATE_Z - 7.0, Set.of(), 0.0f, 12.0f, true));
        context.waitTicks(slow + 20 + 12);
        context.takeScreenshot("v18_gate_track");

        // Passing the start again restarts the run
        standAt(-2.0, 0.0);
        context.waitTicks(3);
        walkTrack(-2.0, 2.0, 0.5);
        context.waitTicks(30);
        walkTrack(2.0, -2.0, 0.5);
        walkTrack(-2.0, 11.0, 0.5);
        check(Math.abs(lastTime() - 16) <= 2, "passing the start again did not restart: " + lastTime());

        // A teleport through the plane is not a passage
        standAt(-7.0, 0.0);
        context.waitTicks(3);
        standAt(6.0, 0.0);
        context.waitTicks(3);
        check(!running(), "a 13 block teleport started a run");

        // A disabled gate does nothing
        gateSettings(false, false, false, true);
        context.waitTicks(3);
        check(ghosts() == 0, "a disabled gate kept its ghost");
        standAt(-2.0, 0.0);
        context.waitTicks(3);
        walkTrack(-2.0, 2.0, 0.5);
        check(!running(), "a disabled gate started a run");

        // Redstone starts the recording, then the replay
        gateSettings(true, true, true, true);
        standAt(-2.0, 0.0);
        context.waitTicks(3);
        walkTrack(-2.0, 2.0, 0.5);
        check(!running(), "passing started a run in redstone mode");
        pulse(GATE_START);
        check(running(), "a pulse did not start the run");
        walkTrack(2.0, 11.0, 0.5);
        check(!running() && lastTime() > 0 && lastTime() < 30, "the redstone run did not finish: " + lastTime());
        standAt(4.0, -6.0);
        check(!ghostWithin(10), "the replay started without redstone");
        pulse(GATE_FINISH);
        check(ghostWithin(5), "a pulse did not start the replay");
        pulse(GATE_FINISH);
        check(!ghostWithin(lastTime() + 25), "a second pulse did not stop the replay");

        // The ghost is a picture: it presses no plate
        BlockPos plate = GATE_START.east(4);
        server((level, player) -> level.setBlockAndUpdate(plate, Blocks.OAK_PRESSURE_PLATE.defaultBlockState()));
        pulse(GATE_FINISH);
        boolean seen = false;
        boolean pressed = false;
        for (int i = 0; i < 50; i++) {
            context.waitTicks(1);
            seen |= compute((level, player) -> ghostsIn(level).stream()
                    .anyMatch(g -> g.getBoundingBox().intersects(new AABB(plate))));
            pressed |= compute((level, player) -> level.getBlockState(plate).getValue(PressurePlateBlock.POWERED));
        }
        check(seen, "the ghost never passed over the plate");
        check(!pressed, "the ghost pressed the plate");
        server((level, player) -> level.setBlockAndUpdate(plate, Blocks.AIR.defaultBlockState()));

        // Death aborts the run
        gateSettings(true, false, false, true);
        int before = lastTime();
        server((level, player) -> player.setGameMode(GameType.SURVIVAL));
        standAt(-2.0, 0.0);
        context.waitTicks(3);
        walkTrack(-2.0, 2.0, 0.5);
        check(running(), "no run to die in");
        server((level, player) -> player.kill(level));
        context.waitTicks(3);
        check(!running(), "the run went on after death");
        server((level, player) -> player.connection.handleClientCommand(
                new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN)));
        context.waitTicks(20);
        context.runOnClient(client -> {
            if (client.gui.screen() instanceof net.minecraft.client.gui.screens.DeathScreen) client.gui.setScreen(null);
        });
        server((level, player) -> player.setGameMode(GameType.CREATIVE));
        standAt(6.0, 0.0);
        context.waitTicks(10);
        walkTrack(6.0, 11.0, 0.5);
        check(lastTime() == before, "a run survived death to the finish");

        // Breaking the finish unpairs and removes the ghosts
        runTrack(0.5);
        standAt(4.0, -6.0);
        check(ghostWithin(5), "no ghost before breaking the finish");
        server((level, player) -> level.destroyBlock(GATE_FINISH, false));
        context.waitTicks(3);
        check(ghosts() == 0, "ghosts stayed after the finish broke");
        server((level, player) -> {
            ChronoGateBlockEntity start = gateAt(level, GATE_START);
            check(start.partner() == null && start.role() == ChronoGateBlock.Role.UNPAIRED && start.last() == null,
                    "the start stayed paired");
        });
    }

    private static final BlockPos BUILD_START = GATE_START.south(60);
    private static final BlockPos BUILD_FINISH = BUILD_START.east(12);
    private static final BlockPos PLACED = BUILD_START.offset(4, 0, 2);
    private static final BlockPos BROKEN = BUILD_START.offset(7, 0, 2);
    private static final BlockPos CHEST = BUILD_START.offset(5, 0, 2);
    private static final Vec3 BUILD_VIEW = Vec3.atBottomCenterOf(BUILD_START.offset(6, 0, -7));

    private void buildAt(Vec3 at) {
        server((level, player) -> player.teleportTo(level, at.x, at.y, at.z, Set.of(), 0.0f, 15.0f, true));
    }

    private void buildWalk(double fromX, double toX) {
        for (double x = fromX; x <= toX; x += 0.5) {
            buildAt(Vec3.atBottomCenterOf(BUILD_START).add(x, 0, 0));
            context.waitTicks(1);
        }
    }

    private static void placeFrom(ServerPlayer player, ServerLevel level, Item item, BlockPos pos) {
        ItemStack stack = new ItemStack(item);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        player.gameMode.useItemOn(player, level, stack, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atBottomCenterOf(pos), Direction.UP, pos.below(), false));
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
    }

    private BlockState seenAt(BlockPos pos) {
        return context.computeOnClient(client -> client.level.getBlockState(pos));
    }

    /** Waits until the client sees {@code block} at {@code pos}. */
    private boolean seesWithin(BlockPos pos, Block block, int ticks) {
        for (int i = 0; i < ticks; i++) {
            if (seenAt(pos).is(block)) return true;
            context.waitTicks(1);
        }
        return false;
    }

    /** A replay shows the blocks the runner placed and broke as they were, and only shows them. */
    private void testGateBlocks() {
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.getInventory().clearContent();
        });
        buildAt(Vec3.atBottomCenterOf(BUILD_START).add(-3.0, 0, 0));
        context.waitTicks(20);
        UUID cow = spawnCow(BUILD_START.offset(9, 0, 2));
        server((level, player) -> {
            for (BlockPos p : BlockPos.betweenClosed(BUILD_START.offset(-8, -1, -12), BUILD_START.offset(20, 6, 6))) {
                level.setBlock(p, p.getY() == BUILD_START.getY() - 1 ? Blocks.SMOOTH_STONE.defaultBlockState()
                        : Blocks.AIR.defaultBlockState(), 2);
            }
            level.setBlockAndUpdate(BROKEN, Blocks.GOLD_BLOCK.defaultBlockState());
            BlockState gate = ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState()
                    .setValue(ChronoGateBlock.FACING, Direction.EAST);
            level.setBlockAndUpdate(BUILD_START, gate);
            level.setBlockAndUpdate(BUILD_FINISH, gate);
            ChronoGateBlockEntity.pair(gateAt(level, BUILD_START), gateAt(level, BUILD_FINISH));
        });
        context.waitTicks(5);

        // A run that places, digs, breaks and strikes on its way
        buildWalk(-2.0, 3.0);
        context.waitTicks(12);
        server((level, player) -> {
            placeFrom(player, level, Items.OAK_PLANKS, PLACED);
            placeFrom(player, level, Items.CHEST, CHEST);
        });
        buildWalk(3.5, 6.0);
        server((level, player) -> {
            level.destroyBlockProgress(player.getId(), BROKEN, 0);
            level.destroyBlockProgress(player.getId(), BROKEN, 5);
        });
        context.waitTicks(12);
        server((level, player) -> {
            level.destroyBlockProgress(player.getId(), BROKEN, -1);
            player.gameMode.destroyBlock(BROKEN);
        });
        buildWalk(6.5, 9.0);
        float health = compute((level, player) -> {
            LivingEntity victim = (LivingEntity) level.getEntity(cow);
            player.attack(victim);
            return victim.getHealth();
        });
        buildWalk(9.5, 15.0);
        buildAt(BUILD_VIEW);
        int duration = compute((level, player) -> {
            GateRecording last = gateAt(level, BUILD_START).last();
            check(last != null, "the building run left no recording");
            if (last == null) return 0;
            check(last.changes().stream().map(GateRecording.Change::after).toList()
                    .equals(List.of("minecraft:oak_planks", "minecraft:air")), "recorded changes: " + last.changes());
            check(last.hits().stream().map(GateRecording.Hit::stage).toList()
                    .equals(List.of(0, 5, GateRecording.DIG_END, GateRecording.STRIKE)), "recorded hits: " + last.hits());
            GateRecording back = GateRecording.decode(last.encode());
            check(back != null && back.changes().equals(last.changes()) && back.hits().equals(last.hits()),
                    "changes or hits lost in a save");
            return last.duration();
        });
        if (duration == 0) return;

        // One whole round, watched from its start
        check(seesWithin(PLACED, Blocks.AIR, duration + 30), "the placed block never vanished");
        check(seesWithin(PLACED, Blocks.OAK_PLANKS, duration + 30), "the placed block never came back");
        check(seesWithin(PLACED, Blocks.AIR, duration + 30), "the placed block did not vanish again");
        check(seenAt(BROKEN).is(Blocks.GOLD_BLOCK), "the broken block is not back at the start: " + seenAt(BROKEN));
        // The picture is drawn anew a moment after the blocks change
        context.waitTicks(4);
        context.takeScreenshot("v18_gate_blocks_start");
        int placedAt = -1;
        int brokenAt = -1;
        for (int i = 0; i < duration; i++) {
            if (placedAt < 0 && seenAt(PLACED).is(Blocks.OAK_PLANKS)) placedAt = i;
            if (brokenAt < 0 && seenAt(BROKEN).isAir()) brokenAt = i;
            if (placedAt >= 0 && i == placedAt + 14) context.takeScreenshot("v18_gate_blocks_digging");
            check(seenAt(CHEST).is(Blocks.CHEST), "a chest was hidden");
            server((level, player) -> check(level.getBlockState(PLACED).is(Blocks.OAK_PLANKS)
                    && level.getBlockState(BROKEN).isAir(), "the replay changed the world"));
            context.waitTicks(1);
        }
        context.takeScreenshot("v18_gate_blocks_end");
        check(placedAt > 0 && brokenAt > placedAt, "placed at " + placedAt + ", broken at " + brokenAt);
        server((level, player) -> {
            check(((LivingEntity) level.getEntity(cow)).getHealth() == health, "the ghost hurt the cow");
            check(level.getEntitiesOfClass(ItemEntity.class, new AABB(BUILD_START).inflate(20)).isEmpty(),
                    "the replay dropped items");
        });

        // What the player stands next to is real, and hides again behind them
        check(seesWithin(PLACED, Blocks.AIR, duration + 30), "no round to step into");
        buildAt(Vec3.atBottomCenterOf(PLACED.above()));
        context.waitTicks(3);
        for (int i = 0; i < duration + 25; i++) {
            check(seenAt(PLACED).is(Blocks.OAK_PLANKS), "the block under the player vanished");
            context.waitTicks(1);
        }
        double height = compute((level, player) -> player.getY());
        check(Math.abs(height - PLACED.getY() - 1) < 0.01, "the player fell through the replay to " + height);
        buildAt(BUILD_VIEW);
        check(seesWithin(PLACED, Blocks.AIR, duration + 30), "the block did not vanish once left");

        // A block changed for real shows at once and stays out of the replay
        server((level, player) -> level.setBlockAndUpdate(PLACED, Blocks.DIAMOND_BLOCK.defaultBlockState()));
        context.waitTicks(3);
        for (int i = 0; i < duration + 25; i++) {
            check(seenAt(PLACED).is(Blocks.DIAMOND_BLOCK), "the replay hides a newer block: " + seenAt(PLACED));
            context.waitTicks(1);
        }
        server((level, player) -> level.setBlockAndUpdate(PLACED, Blocks.OAK_PLANKS.defaultBlockState()));

        // A new run, and switching the gate off, bring the real blocks back
        check(seesWithin(PLACED, Blocks.AIR, duration + 30), "no round to run against");
        server((level, player) -> ChronoGates.startRun(level, gateAt(level, BUILD_START), player));
        context.waitTicks(3);
        check(seenAt(PLACED).is(Blocks.OAK_PLANKS) && seenAt(BROKEN).isAir(), "a runner sees the replay's blocks");
        server((level, player) -> ChronoGates.forget(player.getUUID()));
        check(seesWithin(PLACED, Blocks.AIR, duration + 30), "the replay did not go on after the run");
        server((level, player) -> gateAt(level, BUILD_START).apply(new GateSettings(false, false, false, true, true, 3), false));
        context.waitTicks(3);
        check(seenAt(PLACED).is(Blocks.OAK_PLANKS) && seenAt(BROKEN).isAir(), "a gate switched off left its picture");
        server((level, player) -> {
            level.getEntity(cow).discard();
            level.setBlockAndUpdate(BUILD_START, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(BUILD_FINISH, Blocks.AIR.defaultBlockState());
        });
        context.waitTicks(3);
    }

    /** Watches one round from its first tick: the walk recorded was half a block a tick along the track. */
    private void followGhost() {
        for (int i = 0; i < 80 && ghosts() > 0; i++) context.waitTicks(1);
        check(ghostWithin(30), "no ghost to follow");
        Vec3[] seen = new Vec3[12];
        for (int i = 0; i < seen.length; i++) {
            seen[i] = compute((level, player) -> {
                List<EchoPhantomEntity> ghosts = ghostsIn(level);
                return ghosts.isEmpty() ? null : ghosts.getFirst().position();
            });
            context.waitTicks(1);
        }
        for (int i = 0; i < seen.length; i++) {
            // The run began half a block or less past the start plane
            Vec3 expected = new Vec3(seen[0] == null ? 0 : seen[0].x + 0.5 * i, GATE_START.getY(), GATE_Z);
            check(seen[i] != null && seen[i].distanceTo(expected) < 0.3, "ghost off the path at tick " + i + ": " + seen[i]);
        }
        check(seen[0] != null && Math.abs(seen[0].x - GATE_START.getX() - 0.5) <= 0.8, "ghost did not set off at the start: " + seen[0]);
    }

    // ---- F6: Era Shifter ----

    private static final BlockPos ERA = new BlockPos(4200, 80, 4200);
    private static final EraRegion ERA_REGION = new EraRegion(3, 6, 0);
    /** Where the materials of a Survival shifter wait. */
    private static final BlockPos ERA_CHEST = ERA.north();

    private static BlockPos at(int x, int y, int z) {
        return ERA.offset(x, y, z);
    }

    private static EraShifterBlockEntity shifter(ServerLevel level) {
        return (EraShifterBlockEntity) level.getBlockEntity(ERA);
    }

    private static void put(ServerLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE);
    }

    /** A flat floor, empty air above it and a fresh shifter placed by the player in their current mode. */
    private void resetEra(GameType mode) {
        server((level, player) -> {
            player.setGameMode(mode);
            player.getInventory().clearContent();
            // Within reach of the packets, on the floor built below
            player.teleportTo(level, ERA.getX() + 0.5, ERA.getY(), ERA.getZ() + 5.5, Set.of(), 180.0f, 10.0f, true);
            for (BlockPos p : BlockPos.betweenClosed(at(-6, -1, -6), at(6, 9, 6))) {
                if (level.getBlockEntity(p) instanceof Container container) container.clearContent();
                put(level, p, p.getY() == ERA.getY() - 1 ? Blocks.SMOOTH_STONE.defaultBlockState()
                        : Blocks.AIR.defaultBlockState());
            }
            level.getEntitiesOfClass(ItemEntity.class, new AABB(ERA).inflate(12)).forEach(Entity::discard);
            level.setBlockAndUpdate(ERA, ModRegistry.ERA_SHIFTER_BLOCK.defaultBlockState());
            shifter(level).setPlacer(player);
            shifter(level).apply(ERA_REGION, true);
        });
        context.waitTicks(2);
    }

    private static Map<BlockPos, BlockState> buildingA() {
        Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
        for (int y = 0; y < 3; y++) {
            for (int z = -1; z <= 1; z++) blocks.put(at(-2, y, z), Blocks.STONE.defaultBlockState());
        }
        blocks.put(at(-1, 1, 0), Blocks.WALL_TORCH.defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST));
        BlockState door = Blocks.OAK_DOOR.defaultBlockState();
        blocks.put(at(2, 0, 2), door);
        blocks.put(at(2, 1, 2), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
        BlockState bed = Blocks.BED.red().defaultBlockState().setValue(BedBlock.FACING, Direction.EAST);
        blocks.put(at(1, 0, -2), bed);
        blocks.put(at(2, 0, -2), bed.setValue(BedBlock.PART, BedPart.HEAD));
        blocks.put(at(0, 0, 2), Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.DOUBLE));
        blocks.put(at(1, 0, 1), Blocks.CANDLE.defaultBlockState().setValue(BlockStateProperties.CANDLES, 3));
        blocks.put(at(1, 0, 0), Blocks.LEAF_LITTER.defaultBlockState().setValue(BlockStateProperties.SEGMENT_AMOUNT, 3));
        // Stone high up in one era and low in the other has to be in hand before the sweep starts
        blocks.put(at(3, 5, 3), Blocks.STONE.defaultBlockState());
        return blocks;
    }

    private static Map<BlockPos, BlockState> buildingB() {
        Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
        for (int y = 0; y < 4; y++) blocks.put(at(-2, y, 0), Blocks.OAK_PLANKS.defaultBlockState());
        blocks.put(at(2, 0, 2), Blocks.OAK_PLANKS.defaultBlockState());
        blocks.put(at(3, 0, 3), Blocks.STONE.defaultBlockState());
        blocks.put(at(0, 5, 0), Blocks.GLASS.defaultBlockState());
        blocks.put(at(3, 5, -3), Blocks.OAK_PLANKS.defaultBlockState());
        return blocks;
    }

    /** Makes the region (chest and shifter aside) hold exactly these blocks. */
    private void build(Map<BlockPos, BlockState> blocks) {
        server((level, player) -> {
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            for (int i = 0; i < ERA_REGION.volume(); i++) {
                ERA_REGION.position(ERA, i, p);
                if (!level.getBlockState(p).hasBlockEntity()) {
                    put(level, p, blocks.getOrDefault(p, Blocks.AIR.defaultBlockState()));
                }
            }
        });
    }

    private void checkBuilt(Map<BlockPos, BlockState> blocks, String when) {
        server((level, player) -> {
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            for (int i = 0; i < ERA_REGION.volume(); i++) {
                ERA_REGION.position(ERA, i, p);
                BlockState now = level.getBlockState(p);
                if (now.hasBlockEntity()) continue;
                BlockState wanted = blocks.getOrDefault(p, Blocks.AIR.defaultBlockState());
                if (now != wanted) {
                    check(false, when + ": " + p.subtract(ERA) + " is " + now + " instead of " + wanted);
                    return;
                }
            }
        });
    }

    /** Every material there is around the shifter: blocks, containers, drops, the player and the ledger. */
    private Map<Item, Integer> materials() {
        return compute((level, player) -> {
            Map<Item, Integer> count = new HashMap<>();
            AABB area = new AABB(ERA).inflate(12);
            for (BlockPos p : BlockPos.betweenClosed(at(-5, 0, -5), at(5, 8, 5))) {
                BlockState state = level.getBlockState(p);
                if (!state.isAir()) add(count, state.getBlock().asItem(), EraRules.count(state));
                if (level.getBlockEntity(p) instanceof Container container) {
                    for (int i = 0; i < container.getContainerSize(); i++) add(count, container.getItem(i));
                }
            }
            level.getEntitiesOfClass(ItemEntity.class, area).forEach(item -> add(count, item.getItem()));
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) add(count, player.getInventory().getItem(i));
            if (level.getBlockEntity(ERA) instanceof EraShifterBlockEntity shifter) {
                shifter.credit().entries().forEach((item, amount) -> add(count, item, amount));
            }
            return count;
        });
    }

    private static void add(Map<Item, Integer> count, ItemStack stack) {
        if (!stack.isEmpty()) add(count, stack.getItem(), stack.getCount());
    }

    private static void add(Map<Item, Integer> count, Item item, int amount) {
        if (amount > 0) count.merge(item, amount, Integer::sum);
    }

    private void stockChest() {
        server((level, player) -> {
            put(level, ERA_CHEST, Blocks.CHEST.defaultBlockState());
            Container chest = (Container) level.getBlockEntity(ERA_CHEST);
            Item[] items = {Items.STONE, Items.TORCH, Items.OAK_DOOR, Items.BED.red(), Items.STONE_SLAB,
                    Items.CANDLE, Items.LEAF_LITTER, Items.OAK_PLANKS, Items.GLASS};
            for (int i = 0; i < items.length; i++) chest.setItem(i, new ItemStack(items[i], items[i].getDefaultMaxStackSize()));
        });
    }

    private void shift() {
        server((level, player) -> shifter(level).shift(level));
    }

    private boolean sweeping() {
        return compute((level, player) -> shifter(level).sweeping());
    }

    private void finishSweep() {
        for (int i = 0; i < 200 && sweeping(); i++) context.waitTicks(1);
        check(!sweeping(), "the sweep never ended");
        context.waitTicks(2);
    }

    private void pulseEra() {
        server((level, player) -> level.setBlockAndUpdate(ERA.below(), Blocks.REDSTONE_BLOCK.defaultBlockState()));
        context.waitTicks(1);
        server((level, player) -> level.setBlockAndUpdate(ERA.below(), Blocks.SMOOTH_STONE.defaultBlockState()));
    }

    /** Survival shifter holding {@code buildingA}, with {@code buildingB} standing and a stocked chest. */
    private Map<Item, Integer> survivalEra() {
        resetEra(GameType.SURVIVAL);
        build(buildingA());
        server((level, player) -> shifter(level).save(player));
        build(buildingB());
        stockChest();
        context.waitTicks(3);
        return materials();
    }

    private void testEraShifter() {
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.teleportTo(level, ERA.getX() + 0.5, ERA.getY() + 1, ERA.getZ() + 5.5, Set.of(), 180.0f, 10.0f, true);
        });
        context.waitTicks(30);
        testEraCreative();
        testEraSurvival();
        testEraInterference();
        testEraFields();
        testEraLargest();
    }

    private void openEraScreen() {
        server((level, player) -> player.gameMode.useItemOn(player, level, ItemStack.EMPTY, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(ERA), Direction.UP, ERA, false)));
        context.waitForScreen(EraShifterScreen.class);
        context.waitTicks(2);
    }

    private void testEraCreative() {
        resetEra(GameType.CREATIVE);
        build(buildingA());
        server((level, player) -> {
            put(level, at(0, 0, -3), Blocks.CHEST.defaultBlockState());
            ((Container) level.getBlockEntity(at(0, 0, -3))).setItem(4, new ItemStack(Items.DIAMOND, 7));
        });
        context.waitTicks(3);

        // The screen's buttons save and shift through the payloads
        openEraScreen();
        context.takeScreenshot("v18_era_screen");
        context.clickScreenButton("Save era");
        context.waitTicks(5);
        server((level, player) -> check(shifter(level).era() != null, "Save era stored nothing"));
        server((level, player) -> {
            check(shifter(level).getUpdateTag(level.registryAccess()).keySet()
                    .equals(Set.of("Radius", "Height", "Offset", "Outline")), "the update tag holds more than the outline");
        });
        build(buildingB());
        openEraScreen();
        context.clickScreenButton("Shift");
        for (int i = 0; i < 10 && compute((level, player) -> !level.getBlockState(at(-2, 0, 0)).is(Blocks.STONE)); i++) {
            context.waitTicks(1);
        }
        server((level, player) -> {
            check(level.getBlockState(at(-2, 0, 0)).is(Blocks.STONE), "the bottom layer was not first");
            check(level.getBlockState(at(0, 5, 0)).is(Blocks.GLASS), "the top layer changed too early");
        });
        finishSweep();
        checkBuilt(buildingA(), "first shift");
        pulseEra();
        finishSweep();
        checkBuilt(buildingB(), "shift back by redstone");
        shift();
        finishSweep();
        checkBuilt(buildingA(), "third shift");
        server((level, player) -> {
            check(level.getEntitiesOfClass(ItemEntity.class, new AABB(ERA).inflate(12)).isEmpty(), "a shift dropped items");
            check(level.getBlockEntity(at(0, 0, -3)) instanceof ChestBlockEntity chest
                    && chest.getItem(4).is(Items.DIAMOND) && chest.getItem(4).getCount() == 7, "the chest was touched");
        });

        // Progress that would come back for free is left alone
        build(Map.of(at(0, 0, 0), Blocks.WHEAT.defaultBlockState().setValue(BlockStateProperties.AGE_7, 7)));
        server((level, player) -> shifter(level).save(player));
        build(Map.of());
        shift();
        finishSweep();
        checkBuilt(Map.of(), "ripe wheat");

        // Whoever ends up inside a block is put on top of it
        build(Map.of(at(1, 0, 1), Blocks.STONE.defaultBlockState(), at(-1, 0, -1), Blocks.STONE.defaultBlockState(),
                at(-1, 1, -1), Blocks.STONE.defaultBlockState()));
        server((level, player) -> shifter(level).save(player));
        build(Map.of());
        UUID husk = compute((level, player) -> {
            Husk mob = EntityTypes.HUSK.create(level, EntitySpawnReason.COMMAND);
            mob.setNoAi(true);
            mob.setPos(ERA.getX() - 0.5, ERA.getY(), ERA.getZ() - 0.5);
            level.addFreshEntity(mob);
            player.teleportTo(level, ERA.getX() + 1.5, ERA.getY(), ERA.getZ() + 1.5, Set.of(), 180.0f, 10.0f, true);
            return mob.getUUID();
        });
        context.waitTicks(3);
        shift();
        finishSweep();
        server((level, player) -> {
            check(player.getY() >= ERA.getY() + 1 && level.noCollision(player), "the player is stuck: " + player.position());
            Entity mob = level.getEntity(husk);
            check(mob != null && mob.getY() >= ERA.getY() + 2 && level.noCollision(mob), "the husk is stuck");
            if (mob != null) mob.discard();
        });
    }

    private void testEraSurvival() {
        // Missing materials: nothing happens at all
        resetEra(GameType.SURVIVAL);
        build(buildingA());
        server((level, player) -> shifter(level).save(player));
        build(buildingB());
        server((level, player) -> {
            put(level, ERA_CHEST, Blocks.CHEST.defaultBlockState());
            ((Container) level.getBlockEntity(ERA_CHEST)).setItem(0, new ItemStack(Items.STONE, 64));
        });
        context.waitTicks(3);
        Map<Item, Integer> before = materials();
        shift();
        check(!sweeping(), "a shift started without materials");
        context.waitTicks(3);
        checkBuilt(buildingB(), "unpaid shift");
        check(materials().equals(before), "an unpaid shift took materials");

        Map<Item, Integer> total = survivalEra();
        for (int i = 1; i <= 4; i++) {
            shift();
            check(sweeping(), "shift " + i + " did not start");
            finishSweep();
            checkBuilt(i % 2 == 1 ? buildingA() : buildingB(), "survival shift " + i);
            Map<Item, Integer> now = materials();
            check(now.equals(total), "shift " + i + " changed the materials: " + total + " -> " + now);
            server((level, player) -> check(shifter(level).credit().isEmpty()
                    && level.getEntitiesOfClass(ItemEntity.class, new AABB(ERA).inflate(12)).isEmpty(),
                    "materials left in the ledger or on the ground"));
        }
    }

    private void testEraInterference() {
        // Blocks broken behind and ahead of the sweep, a second signal and a save and load, all mid-way
        Map<Item, Integer> total = survivalEra();
        shift();
        context.waitTicks(2);
        server((level, player) -> {
            check(level.destroyBlock(at(0, 0, 2), true), "nothing to break behind the sweep");
            check(level.destroyBlock(at(3, 5, -3), true), "nothing to break ahead of the sweep");
        });
        pulseEra();
        server((level, player) -> {
            EraShifterBlockEntity old = shifter(level);
            int cursor = old.cursor();
            check(cursor > 0 && cursor < ERA_REGION.volume(), "not mid-sweep: " + cursor);
            BlockEntity copy = BlockEntity.loadStatic(ERA, old.getBlockState(),
                    old.saveWithFullMetadata(level.registryAccess()), level.registryAccess());
            level.removeBlockEntity(ERA);
            level.setBlockEntity(copy);
            check(shifter(level) != old && shifter(level).cursor() == cursor
                    && shifter(level).credit().entries().equals(old.credit().entries()), "the sweep did not survive a load");
        });
        finishSweep();
        Map<BlockPos, BlockState> expected = buildingA();
        expected.remove(at(0, 0, 2));
        checkBuilt(expected, "disturbed shift");
        check(materials().equals(total), "a disturbed shift changed the materials: " + total + " -> " + materials());

        // A second shifter over the same ground waits its turn
        BlockPos other = at(5, 0, 0);
        server((level, player) -> {
            level.setBlockAndUpdate(other, ModRegistry.ERA_SHIFTER_BLOCK.defaultBlockState());
            EraShifterBlockEntity second = (EraShifterBlockEntity) level.getBlockEntity(other);
            second.setPlacer(player);
            second.apply(ERA_REGION, false);
            second.save(player);
            shifter(level).shift(level);
            second.shift(level);
            check(!second.sweeping(), "two sweeps overlapped");
            level.removeBlock(other, false);
        });
        finishSweep();

        // Breaking the shifter mid-sweep drops what it holds
        total = survivalEra();
        shift();
        context.waitTicks(2);
        server((level, player) -> {
            check(!shifter(level).credit().isEmpty(), "no credit to drop");
            level.destroyBlock(ERA, true);
        });
        context.waitTicks(3);
        check(materials().equals(total), "breaking mid-sweep changed the materials: " + total + " -> " + materials());
    }

    private void testEraFields() {
        AABB around = new AABB(ERA).inflate(8);
        Map<Item, Integer> total = survivalEra();
        server((level, player) -> ChronoFieldManager.get(level)
                .createBoxField("v18_era_rewind", around, TimeMode.DILATION, 1.0, true));
        context.waitTicks(5);
        shift();
        finishSweep();
        server((level, player) -> ChronoFieldManager.get(level).getField("v18_era_rewind").startRewind(100, -2.0));
        context.waitTicks(30);
        server((level, player) -> ChronoFieldManager.get(level).removeField("v18_era_rewind"));
        checkBuilt(buildingA(), "a Rewind after a shift");
        check(materials().equals(total), "a Rewind after a shift changed the materials: " + total + " -> " + materials());

        // A Loop would give back whatever changed inside it, so its blocks stay put
        total = survivalEra();
        server((level, player) -> ChronoFieldManager.get(level)
                .createBoxField("v18_era_loop", new AABB(at(3, 5, -3)), TimeMode.LOOP, 1.0, true));
        context.waitTicks(5);
        shift();
        finishSweep();
        server((level, player) -> {
            check(level.getBlockState(at(3, 5, -3)).is(Blocks.OAK_PLANKS), "a block in a Loop was swapped");
            ChronoFieldManager.get(level).removeField("v18_era_loop");
        });
        check(materials().equals(total), "a Loop changed the materials: " + total + " -> " + materials());
    }

    /** The biggest region there is: every position differs. Also the half-way picture. */
    private void testEraLargest() {
        resetEra(GameType.CREATIVE);
        EraRegion largest = new EraRegion(16, 32, 0);
        server((level, player) -> {
            player.teleportTo(level, ERA.getX() + 0.5, ERA.getY() + 30, ERA.getZ() + 44.5, Set.of(), 180.0f, 22.0f, true);
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
            shifter(level).apply(largest, true);
            buildTower(level, Blocks.BRICKS.defaultBlockState(), 9, 26);
        });
        context.waitTicks(40);
        server((level, player) -> {
            long started = System.nanoTime();
            shifter(level).save(player);
            double millis = (System.nanoTime() - started) / 1.0e6;
            ChronoFieldMod.LOGGER.info("[V18Test] Save era of {} positions: {} ms", largest.volume(), millis);
            check(millis < 50.0, "Save era stalled for " + millis + " ms");
            buildTower(level, Blocks.PRISMARINE.defaultBlockState(), 13, 14);
        });
        context.waitTicks(40);
        shift();
        measureSweep("towers", 14);
        server((level, player) -> {
            check(level.getBlockState(at(9, 20, 0)).is(Blocks.BRICKS), "the tower did not come back");
            check(level.getBlockState(at(13, 5, 0)).isAir(), "the other tower is still there");
            buildTower(level, Blocks.AIR.defaultBlockState(), 9, 26);
            shifter(level).save(player);
            for (BlockPos p : BlockPos.betweenClosed(at(-16, 0, -16), at(16, 31, 16))) {
                if (!level.getBlockState(p).hasBlockEntity()) put(level, p, Blocks.STONE.defaultBlockState());
            }
        });
        context.waitTicks(40);
        shift();
        measureSweep("every block", -1);
        server((level, player) -> {
            check(level.getBlockState(at(16, 31, 16)).isAir(), "the last position was not swapped");
            // What a Survival shifter has to work out before it starts, on its largest region
            player.setGameMode(GameType.SURVIVAL);
            shifter(level).setPlacer(player);
            shifter(level).apply(new EraRegion(8, 16, 0), false);
            for (BlockPos p : BlockPos.betweenClosed(at(-8, 0, -8), at(8, 15, 8))) {
                if (!level.getBlockState(p).hasBlockEntity()) put(level, p, Blocks.STONE.defaultBlockState());
            }
            shifter(level).save(player);
            for (BlockPos p : BlockPos.betweenClosed(at(-8, 0, -8), at(8, 15, 8))) {
                if (!level.getBlockState(p).hasBlockEntity()) put(level, p, Blocks.DIRT.defaultBlockState());
            }
            long started = System.nanoTime();
            shifter(level).shift(level);
            double millis = (System.nanoTime() - started) / 1.0e6;
            ChronoFieldMod.LOGGER.info("[V18Test] Planning the largest Survival shift: {} ms", millis);
            check(!shifter(level).sweeping() && millis < 50.0, "planning stalled or started unpaid: " + millis + " ms");
            player.setGameMode(GameType.CREATIVE);
            level.removeBlock(ERA, false);
            player.getAbilities().flying = false;
            player.onUpdateAbilities();
        });
    }

    private void measureSweep(String name, int screenshotAt) {
        double worst = 0.0;
        double sum = 0.0;
        int ticks = 0;
        while (sweeping() && ticks < 400) {
            context.waitTicks(1);
            double millis = sp.getServer().computeOnServer(server ->
                    server.getTickTimesNanos()[Math.floorMod(server.getTickCount() - 1, 100)] / 1.0e6);
            worst = Math.max(worst, millis);
            sum += millis;
            if (++ticks == screenshotAt) context.takeScreenshot("v18_era_sweep");
        }
        ChronoFieldMod.LOGGER.info("[V18Test] Largest sweep, {}: {} ticks, worst server tick {} ms, average {} ms",
                name, ticks, worst, sum / ticks);
        check(!sweeping(), "the largest sweep never ended");
    }

    /** A hollow square tower around the shifter. */
    private static void buildTower(ServerLevel level, BlockState wall, int half, int height) {
        for (BlockPos p : BlockPos.betweenClosed(at(-16, 0, -16), at(16, 31, 16))) {
            if (level.getBlockState(p).hasBlockEntity()) continue;
            boolean onWall = Math.max(Math.abs(p.getX() - ERA.getX()), Math.abs(p.getZ() - ERA.getZ())) == half;
            put(level, p, onWall && p.getY() < ERA.getY() + height ? wall : Blocks.AIR.defaultBlockState());
        }
    }

    // ---- Multiplayer and the bugfix pass ----

    private void testMultiplayer() {
        TestSingleplayerContext world = context.worldBuilder().create();
        try {
            use(world);
            context.waitTicks(30);
            testLedgerNeighbours(false);
            testLedgerNeighbours(true);
            testPickedCopies();
            testStaleFinish();
            testTwoPlayers();
            testRestartMidSweep(world);
        } finally {
            sp.close();
        }
        testDedicatedServer();
    }

    private void use(TestSingleplayerContext world) {
        sp = world;
        host = world.getServer();
    }

    private static final BlockPos MP_BASE = new BlockPos(3000, 80, 3000);

    private static void floor(ServerLevel level, BlockPos center, int reach) {
        for (BlockPos p : BlockPos.betweenClosed(center.offset(-reach, -1, -reach), center.offset(reach, 4, reach))) {
            level.setBlock(p, p.getY() == center.getY() - 1 ? Blocks.SMOOTH_STONE.defaultBlockState()
                    : Blocks.AIR.defaultBlockState(), 2);
        }
    }

    private void standOnMpBase() {
        server((level, player) -> player.teleportTo(level, MP_BASE.getX() + 0.5, MP_BASE.getY(), MP_BASE.getZ() + 0.5,
                Set.of(), 0.0f, 30.0f, true));
        context.waitTicks(20);
        server((level, player) -> floor(level, MP_BASE, 8));
        standAgain();
    }

    private void standAgain() {
        server((level, player) -> player.teleportTo(level, MP_BASE.getX() + 0.5, MP_BASE.getY(), MP_BASE.getZ() + 0.5,
                Set.of(), 0.0f, 30.0f, true));
        context.waitTicks(5);
    }

    private static int diamondsIn(Container container) {
        int count = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (container.getItem(i).is(Items.DIAMOND)) count += container.getItem(i).getCount();
        }
        return count;
    }

    /**
     * Ten diamonds are taken from one of two barrels. Without {@code moved} the neighbour has its own ten and
     * must keep them; with it, the ten taken came from the neighbour and must not be there again.
     */
    private void testLedgerNeighbours(boolean moved) {
        BlockPos taken = MP_BASE.offset(1, 0, 2);
        BlockPos other = MP_BASE.offset(-1, 0, 2);
        server((level, player) -> player.setGameMode(GameType.SURVIVAL));
        standOnMpBase();
        server((level, player) -> {
            player.getInventory().clearContent();
            for (BlockPos pos : new BlockPos[] {taken, other}) {
                level.setBlockAndUpdate(pos, Blocks.BARREL.defaultBlockState());
                if (!moved || pos.equals(other)) {
                    ((Container) level.getBlockEntity(pos)).setItem(0, new ItemStack(Items.DIAMOND, 10));
                }
            }
            ChronoFieldManager.get(level).createBoxField("v18_mp_ledger", new AABB(MP_BASE).inflate(6),
                    TimeMode.DILATION, 1.0, true);
        });
        context.waitTicks(5);
        // Opening a barrel changes its state, so the Rewind has both to restore; the neighbour to before the taking
        for (BlockPos pos : new BlockPos[] {other, taken}) {
            server((level, player) -> {
                player.openMenu((MenuProvider) level.getBlockEntity(pos));
                if (pos.equals(taken)) player.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, player);
            });
            context.waitTicks(3);
            server((level, player) -> player.closeContainer());
            context.waitTicks(10);
            // The way droppers and crafters do it, after the neighbour was recorded with the diamonds in it
            if (moved && pos.equals(other)) {
                server((level, player) -> {
                    Container from = (Container) level.getBlockEntity(other);
                    HopperBlockEntity.addItem(from, (Container) level.getBlockEntity(taken), from.removeItem(0, 10), null);
                });
                context.waitTicks(3);
            }
        }
        // Added behind the field's back: it disappears only if the Rewind restored that barrel
        server((level, player) -> {
            for (BlockPos pos : new BlockPos[] {taken, other}) {
                ((Container) level.getBlockEntity(pos)).setItem(5, new ItemStack(Items.DIRT));
            }
            ChronoFieldManager.get(level).getField("v18_mp_ledger").startRewind(100, -1.0);
        });
        context.waitTicks(60);
        server((level, player) -> {
            ChronoFieldManager.get(level).removeField("v18_mp_ledger");
            int left = diamondsIn((Container) level.getBlockEntity(other));
            int source = diamondsIn((Container) level.getBlockEntity(taken));
            int held = diamondsIn(player.getInventory());
            for (BlockPos pos : new BlockPos[] {taken, other}) {
                check((moved && pos.equals(other)) || ((Container) level.getBlockEntity(pos)).getItem(5).isEmpty(),
                        "the Rewind did not restore " + pos);
            }
            check(left == (moved ? 0 : 10) && source == 0 && held == 10, (moved ? "moved first: " : "") + "a Rewind after taking from one barrel: it has " + source
                    + ", its neighbour " + left + ", the player " + held);
            for (BlockPos pos : new BlockPos[] {taken, other}) {
                // Emptied first: diamonds dropped here could be picked up in the next round
                ((Container) level.getBlockEntity(pos)).clearContent();
                level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
            }
        });
    }

    /** The data on the item a Creative player gets with Ctrl + pick block. */
    private CompoundTag pickedData(BlockPos pos) {
        return compute((level, player) -> {
            player.getInventory().clearContent();
            player.connection.handlePickItemFromBlock(new ServerboundPickItemFromBlockPacket(pos, true));
            var data = player.getMainHandItem().get(DataComponents.BLOCK_ENTITY_DATA);
            return data == null ? new CompoundTag() : data.copyTagWithoutId();
        });
    }

    private void testPickedCopies() {
        BlockPos shifterPos = MP_BASE.offset(2, 0, 0);
        BlockPos gatePos = MP_BASE.offset(-2, 0, 0);
        server((level, player) -> player.setGameMode(GameType.CREATIVE));
        standAgain();
        server((level, player) -> {
            level.setBlockAndUpdate(shifterPos, ModRegistry.ERA_SHIFTER_BLOCK.defaultBlockState());
            EraShifterBlockEntity shifter = (EraShifterBlockEntity) level.getBlockEntity(shifterPos);
            shifter.setPlacer(player);
            shifter.apply(new EraRegion(2, 2, 2), true);
            shifter.save(player);
            shifter.credit().add(Items.STONE, 5);
            shifter.startSweep();
            level.setBlockAndUpdate(gatePos, ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState());
            level.setBlockAndUpdate(gatePos.north(3), ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState());
            ChronoGateBlockEntity.pair(gateAt(level, gatePos), gateAt(level, gatePos.north(3)));
            GateRecording run = new GateRecording("v18");
            run.add(0, new GateRecording.Pose(0, 0, 0, 0, 0, 0, ""));
            run.add(20, new GateRecording.Pose(1, 0, 0, 0, 0, 0, ""));
            gateAt(level, gatePos).store(run);
        });
        CompoundTag era = pickedData(shifterPos);
        check(era.contains("Radius") && !era.contains("Credit") && !era.contains("Era") && !era.contains("Palette")
                && !era.contains("Cursor"), "a picked Era Shifter carries " + era.keySet());
        CompoundTag gate = pickedData(gatePos);
        check(gate.contains("Width") && !gate.contains("Last") && !gate.contains("Best") && !gate.contains("Partner"),
                "a picked gate carries " + gate.keySet());
        server((level, player) -> {
            ((EraShifterBlockEntity) level.getBlockEntity(shifterPos)).credit().clear();
            level.setBlockAndUpdate(shifterPos, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(gatePos, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(gatePos.north(3), Blocks.AIR.defaultBlockState());
            player.getInventory().clearContent();
        });
    }

    /** A finish that was unloaded while its start paired anew wakes up still pointing at it. */
    private void testStaleFinish() {
        BlockPos start = MP_BASE.offset(3, 0, -3);
        BlockPos oldFinish = MP_BASE.offset(3, 0, 3);
        BlockPos newFinish = MP_BASE.offset(-3, 0, 3);
        server((level, player) -> {
            for (BlockPos pos : new BlockPos[] {start, oldFinish, newFinish}) {
                level.setBlockAndUpdate(pos, ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState());
            }
            ChronoGateBlockEntity.pair(gateAt(level, start), gateAt(level, oldFinish));
            CompoundTag stale = gateAt(level, oldFinish).saveWithFullMetadata(level.registryAccess());
            ChronoGateBlockEntity.pair(gateAt(level, start), gateAt(level, newFinish));
            gateAt(level, oldFinish).loadWithComponents(
                    TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), stale));
            ChronoGates.startRun(level, gateAt(level, start), player);
        });
        context.waitTicks(25);
        server((level, player) -> {
            check(gateAt(level, oldFinish).partner() == null, "the stale finish kept its partner");
            check(ChronoGates.hasRuns(level, start), "a stale finish aborted the run of the new track");
            for (BlockPos pos : new BlockPos[] {start, oldFinish, newFinish}) {
                level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
            }
        });
    }

    /** Server stop in the middle of a paid sweep, then a new server in the same JVM. */
    private void testRestartMidSweep(TestSingleplayerContext world) {
        server((level, player) -> player.teleportTo(level, ERA.getX() + 0.5, ERA.getY() + 1, ERA.getZ() + 5.5,
                Set.of(), 180.0f, 10.0f, true));
        context.waitTicks(30);
        Map<Item, Integer> total = survivalEra();
        host.runCommand("tick freeze");
        context.waitTicks(3);
        shift();
        host.runCommand("tick step 2");
        context.waitTicks(8);
        check(sweeping() && compute((level, player) -> shifter(level).cursor()) > 0, "the sweep is not half done");
        world.close();
        use(world.getWorldSave().open());
        context.waitTicks(40);
        finishSweep();
        checkBuilt(buildingA(), "after a restart mid-sweep");
        check(materials().equals(total), "a restart mid-sweep changed the materials: " + total + " -> " + materials());
    }

    // ---- Two players ----

    /** The second player; the first is the client's own. */
    private MockPlayer second;

    private void testTwoPlayers() {
        UUID id = UUID.randomUUID();
        server((level, player) -> player.setGameMode(GameType.SURVIVAL));
        standOnMpBase();
        server((level, player) -> {
            floor(level, MP_BASE, 14);
            player.getInventory().clearContent();
            second = MockPlayer.join(level.getServer(), id);
            second.player.setGameMode(GameType.SURVIVAL);
        });
        context.waitTicks(10);
        server((level, player) -> check(level.getServer().getPlayerList().getPlayers().size() == 2
                && level.players().contains(second.player) && second.player.tickCount > 5,
                "the second player is not on the server"));
        testTwoRunners(id);
        testTwoLinked(id);
        testTwoPearls(id);
        testSecondInPhaseBlock();
        testSecondSeesOffset(id);
        testSecondAtShifter();
        server((level, player) -> second.leave());
        context.waitTicks(5);
    }

    private void rejoin(UUID id) {
        server((level, player) -> second = MockPlayer.join(level.getServer(), id));
        context.waitTicks(10);
    }

    private void leave() {
        server((level, player) -> second.leave());
        context.waitTicks(3);
        server((level, player) -> check(level.getServer().getPlayerList().getPlayers().size() == 1
                && second.player.isRemoved(), "the second player did not leave"));
    }

    private static void place(ServerPlayer player, double x, double y, double z, float yRot, float xRot) {
        player.teleportTo(player.level(), x, y, z, Set.of(), yRot, xRot, true);
    }

    private static int gateGhosts(ServerLevel level) {
        return level.getEntitiesOfClass(EchoPhantomEntity.class, new AABB(MP_BASE).inflate(24),
                ghost -> ghost.isGateGhost() && !ghost.isRemoved()).size();
    }

    private int gateGhosts() {
        return compute((level, player) -> gateGhosts(level));
    }

    private static boolean told(MockPlayer mock, String key, String firstArg) {
        return mock.chat.stream().anyMatch(message -> message.getContents() instanceof TranslatableContents text
                && text.getKey().equals(key) && text.getArgs()[0].equals(firstArg));
    }

    /** Both runners to the near side of the start gate, around the outside of the track. */
    private void toStartLine(BlockPos start) {
        for (double[] spot : new double[][] {{Double.NaN, 6.5}, {-1.5, 6.5}, {-1.5, 0.0}}) {
            server((level, player) -> {
                int side = 0;
                for (ServerPlayer runner : new ServerPlayer[] {player, second.player}) {
                    if (runner.isRemoved()) continue;
                    double x = Double.isNaN(spot[0]) ? runner.getX() - start.getX() : spot[0];
                    double z = spot[1] == 0.0 ? side : spot[1];
                    place(runner, start.getX() + x, start.getY(), start.getZ() + z, -90.0f, 0.0f);
                    side++;
                }
            });
            context.waitTicks(3);
        }
    }

    /** One step of 2 ticks; a runner at {@code x} blocks east of the start gate. */
    private void step(BlockPos start, double first, double other) {
        server((level, player) -> {
            place(player, start.getX() + first, start.getY(), start.getZ(), -90.0f, 0.0f);
            if (!second.player.isRemoved()) {
                place(second.player, start.getX() + other, start.getY(), start.getZ() + 1.0, -90.0f, 0.0f);
            }
        });
        context.waitTicks(2);
    }

    private void testTwoRunners(UUID id) {
        BlockPos start = MP_BASE.offset(-4, 0, -6);
        BlockPos finish = start.east(8);
        server((level, player) -> {
            BlockState gate = ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState()
                    .setValue(ChronoGateBlock.FACING, Direction.EAST);
            level.setBlockAndUpdate(start, gate);
            level.setBlockAndUpdate(finish, gate);
            ChronoGateBlockEntity.pair(gateAt(level, start), gateAt(level, finish));
            gateAt(level, start).setOwner(player.getUUID());
            // No automatic replay, so that every ghost counted is a race ghost
            gateAt(level, start).apply(new GateSettings(true, false, true, true, true, 3), false);
        });

        // Overlapping runs, the second runner at half the speed
        toStartLine(start);
        server((level, player) -> second.forget());
        for (int i = 0; i < 48; i++) {
            step(start, Math.min(-1.5 + i / 2.0, 10.5), Math.clamp(-1.5 + (i - 4) / 4.0, -1.5, 10.5));
        }
        server((level, player) -> {
            GateRecording last = gateAt(level, start).last();
            GateRecording best = gateAt(level, start).best();
            check(last != null && best != null, "two runners left no recording");
            if (last == null || best == null) return;
            check(best.runner().equals(player.getGameProfile().name()) && last.runner().equals("mp-second")
                    && last.duration() > best.duration() + 10, "best " + best.runner() + " " + best.duration()
                    + ", last " + last.runner() + " " + last.duration());
            second.received(CustomPacketPayload.class);
            check(told(second, "message.chronofield.gate_finish", GateMath.formatTime(last.duration())),
                    "the second runner was not told their own time: " + second.chat);
            check(!ChronoGates.hasRuns(level, start), "a run is still going after both finished");
        });

        // Racing the best: a ghost each, gone when its runner finishes
        toStartLine(start);
        for (int i = 0; i < 4; i++) step(start, -1.5 + i, -1.5 + i);
        check(gateGhosts() == 2, "two runners race " + gateGhosts() + " ghosts");
        for (int i = 4; i < 12; i++) step(start, -1.5 + i, 1.5);
        check(gateGhosts() == 1, "after one of two racers finished: " + gateGhosts() + " ghosts");
        for (int i = 4; i < 12; i++) step(start, 10.5, -1.5 + i);
        check(gateGhosts() == 0, "after both racers finished: " + gateGhosts() + " ghosts");

        // One leaves in the middle
        toStartLine(start);
        for (int i = 0; i < 4; i++) step(start, -1.5 + i, -1.5 + i);
        leave();
        server((level, player) -> check(ChronoGates.hasRuns(level, start) && gateGhosts(level) == 1,
                "a runner leaving touched the other run, ghosts " + gateGhosts(level)));
        for (int i = 4; i < 12; i++) step(start, -1.5 + i, 0.0);
        server((level, player) -> {
            GateRecording last = gateAt(level, start).last();
            check(!ChronoGates.hasRuns(level, start) && last != null
                    && last.runner().equals(player.getGameProfile().name()) && last.duration() < 30,
                    "the run beside a leaver did not finish");
            level.setBlockAndUpdate(start, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(finish, Blocks.AIR.defaultBlockState());
        });
        rejoin(id);
    }

    private static final BlockPos SECOND_SPOT = MP_BASE.offset(10, 0, 0);

    private void apart() {
        server((level, player) -> {
            place(player, MP_BASE.getX() + 0.5, MP_BASE.getY(), MP_BASE.getZ() + 0.5, 0.0f, 30.0f);
            place(second.player, SECOND_SPOT.getX() + 0.5, SECOND_SPOT.getY(), SECOND_SPOT.getZ() + 0.5, 0.0f, 30.0f);
        });
        context.waitTicks(10);
    }

    private void link() {
        server((level, player) -> {
            SyncLinks.hit(level, null, player);
            SyncLinks.hit(level, null, second.player);
        });
        context.waitTicks(6);
    }

    private static boolean held(ServerLevel level, ServerPlayer player) {
        return ChronoFieldManager.get(level).isStasisFrozen(player.getUUID());
    }

    private static boolean borrowing(ServerLevel level, ServerPlayer player) {
        return ChronoFieldManager.get(level).getLinkedTime(player.getUUID()) != null;
    }

    /** A moved player who is still held is put back within a tick. */
    private void checkFree(boolean firstFree, boolean secondFree, String when) {
        Vec3[] to = new Vec3[2];
        server((level, player) -> {
            ServerPlayer[] both = {player, second.player};
            boolean[] free = {firstFree, secondFree};
            for (int i = 0; i < 2; i++) {
                if (!free[i] || both[i].isRemoved()) continue;
                to[i] = both[i].position().add(0.0, 0.0, 1.0);
                place(both[i], to[i].x, to[i].y, to[i].z, both[i].getYRot(), both[i].getXRot());
            }
        });
        context.waitTicks(5);
        server((level, player) -> {
            ServerPlayer[] both = {player, second.player};
            for (int i = 0; i < 2; i++) {
                if (to[i] == null) continue;
                check(!held(level, both[i]) && !borrowing(level, both[i]) && both[i].position().distanceTo(to[i]) < 0.1,
                        when + ": player " + i + " held " + held(level, both[i]) + " linked " + borrowing(level, both[i])
                                + " at " + both[i].position() + " instead of " + to[i]);
            }
        });
        if (firstFree) check(clientTimeScale() == 1.0, when + ": the client still runs at " + clientTimeScale());
    }

    private String stasisOn(Vec3 at, UUID exempt) {
        return compute((level, player) -> ChronoFieldManager.get(level).createTemporarySphereField(
                "v18_mp_", at.add(0.0, 1.0, 0.0), 3.0, TimeMode.STASIS, 0.0, 2000, exempt).getId());
    }

    private void removeField(String field) {
        server((level, player) -> ChronoFieldManager.get(level).removeField(field));
        context.waitTicks(5);
    }

    private void testTwoLinked(UUID id) {
        Vec3 firstAt = Vec3.atBottomCenterOf(MP_BASE);
        Vec3 secondAt = Vec3.atBottomCenterOf(SECOND_SPOT);

        // The one in the field leaves
        apart();
        String field = stasisOn(secondAt, null);
        link();
        server((level, player) -> check(held(level, player) && borrowing(level, player) && held(level, second.player),
                "a link did not hold the partner of a player in Stasis"));
        check(clientTimeScale() == 0.0, "the held partner's client runs at " + clientTimeScale());
        leave();
        checkFree(true, false, "after the partner left");
        server((level, player) -> check(!held(level, second.player) && !borrowing(level, second.player),
                "the leaver kept frozen state"));
        rejoin(id);
        server((level, player) -> check(held(level, second.player) && !borrowing(level, second.player)
                && !held(level, player), "rejoining into the field: the link came back or the field lost its hold"));

        // The link runs out
        apart();
        link();
        server((level, player) -> {
            second.forget();
            check(held(level, player), "not held after linking again");
        });
        context.waitTicks(SyncLinks.LINK_TICKS);
        checkFree(true, false, "after the link ran out");
        server((level, player) -> {
            var sent = second.received(EntityTimeOverridePayload.class).stream()
                    .filter(payload -> payload.linked() && payload.entityId() == player.getId()).toList();
            check(!sent.isEmpty() && sent.getLast().remainingTicks() <= 0,
                    "the other client was not told the link ended: " + sent);
        });
        removeField(field);
        checkFree(true, true, "after the field went");

        // The other way round, ended by the field
        apart();
        server((level, player) -> second.forget());
        field = stasisOn(firstAt, null);
        link();
        server((level, player) -> {
            check(held(level, player) && held(level, second.player) && borrowing(level, second.player),
                    "the second player was not held through the link");
            check(second.received(EntityTimeOverridePayload.class).stream().anyMatch(payload -> payload.linked()
                    && payload.entityId() == second.player.getId() && payload.scale() == 0.0f),
                    "the second player's client was not told it is held");
        });
        // Spectating ends the link
        server((level, player) -> second.player.setGameMode(GameType.SPECTATOR));
        context.waitTicks(5);
        server((level, player) -> {
            check(!held(level, second.player) && !borrowing(level, second.player), "a spectator stayed held");
            var own = second.received(EntityTimeOverridePayload.class).stream()
                    .filter(payload -> payload.linked() && payload.entityId() == second.player.getId()).toList();
            check(own.getLast().remainingTicks() <= 0, "the second player's client was not told they are free: " + own);
        });
        server((level, player) -> second.player.setGameMode(GameType.CREATIVE));
        apart();
        // Creative is not exempt from this field, so a link holds them as the field would
        link();
        server((level, player) -> check(held(level, second.player), "a Creative partner was not held"));
        removeField(field);
        checkFree(true, true, "Creative partner, after the field went");
        server((level, player) -> {
            SyncLinks.clearAll();
            second.player.setGameMode(GameType.SURVIVAL);
        });

        // A player the field leaves alone passes nothing on
        apart();
        field = stasisOn(firstAt, compute((level, player) -> player.getUUID()));
        link();
        checkFree(true, true, "one linked player exempt from the field");
        removeField(field);
        server((level, player) -> SyncLinks.clearAll());
    }

    private static void usePearl(ServerPlayer player) {
        player.gameMode.useItem(player, player.level(), player.getMainHandItem(), InteractionHand.MAIN_HAND);
    }

    private static int pearls(ServerPlayer player) {
        int count = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (stack.is(ModRegistry.RETURN_PEARL_ITEM)) count += stack.getCount();
        }
        return count;
    }

    private static int loosePearls(ServerLevel level) {
        AABB area = new AABB(MP_BASE).inflate(48);
        return level.getEntitiesOfClass(ReturnPearlEntity.class, area).size() + level.getEntitiesOfClass(
                ItemEntity.class, area, item -> item.getItem().is(ModRegistry.RETURN_PEARL_ITEM)).size();
    }

    private static final Vec3 PEARL_FIRST = Vec3.atBottomCenterOf(MP_BASE.offset(-5, 0, 0));
    private static final Vec3 PEARL_SECOND = Vec3.atBottomCenterOf(MP_BASE.offset(5, 0, 0));

    private void throwBoth(float secondPitch) {
        server((level, player) -> {
            second.player.setShiftKeyDown(false);
            ServerPlayer[] both = {player, second.player};
            Vec3[] spots = {PEARL_FIRST, PEARL_SECOND};
            for (int i = 0; i < 2; i++) {
                both[i].getCooldowns().removeCooldown(both[i].getCooldowns()
                        .getCooldownGroup(new ItemStack(ModRegistry.RETURN_PEARL_ITEM)));
                place(both[i], spots[i].x, spots[i].y, spots[i].z, 0.0f, i == 0 ? 50.0f : secondPitch);
            }
        });
        context.waitTicks(10);
        server((level, player) -> {
            usePearl(player);
            usePearl(second.player);
        });
    }

    private void testTwoPearls(UUID id) {
        server((level, player) -> {
            floor(level, MP_BASE, 14);
            for (ServerPlayer each : new ServerPlayer[] {player, second.player}) {
                each.getInventory().clearContent();
                each.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModRegistry.RETURN_PEARL_ITEM));
            }
        });
        throwBoth(50.0f);
        context.waitTicks(20);
        Vec3[] away = new Vec3[1];
        server((level, player) -> {
            check(player.position().distanceTo(PEARL_FIRST) > 0.8 && second.player.position().distanceTo(PEARL_SECOND) > 0.8,
                    "both did not teleport: " + player.position() + " " + second.player.position());
            away[0] = second.player.position();
            second.player.setShiftKeyDown(true);
            usePearl(second.player);
        });
        context.waitTicks(80);
        server((level, player) -> {
            check(player.position().distanceTo(PEARL_FIRST) < 0.1, "one cancelling touched the other: " + player.position());
            check(second.player.position().distanceTo(away[0]) < 0.6, "the cancelled player moved: " + second.player.position());
        });

        // Both away again; one leaves
        throwBoth(50.0f);
        context.waitTicks(20);
        server((level, player) -> away[0] = second.player.position());
        leave();
        context.waitTicks(80);
        server((level, player) -> check(player.position().distanceTo(PEARL_FIRST) < 0.1 && loosePearls(level) == 0,
                "after the other left while away: " + player.position() + ", loose pearls " + loosePearls(level)));
        rejoin(id);
        context.waitTicks(20);
        server((level, player) -> check(second.player.position().distanceTo(away[0]) < 0.6 && pearls(second.player) == 1
                && second.player.getMainHandItem().getDamageValue() == 2, "back after leaving while away at "
                + second.player.position() + " (left at " + away[0] + ") with " + pearls(second.player) + " pearls"));

        // Leaving with the pearl still in the air
        throwBoth(-70.0f);
        context.waitTicks(3);
        server((level, player) -> check(level.getEntitiesOfClass(ReturnPearlEntity.class,
                new AABB(MP_BASE).inflate(48), pearl -> pearl.getOwner() == second.player).size() == 1,
                "the pearl is not in the air"));
        leave();
        context.waitTicks(100);
        server((level, player) -> check(loosePearls(level) == 0 && player.position().distanceTo(PEARL_FIRST) < 0.1,
                "a leaver's pearl stayed behind or the other run broke"));
        rejoin(id);
        server((level, player) -> {
            check(second.player.position().distanceTo(PEARL_SECOND) < 0.6 && pearls(second.player) == 1,
                    "back after leaving mid-flight at " + second.player.position() + " with " + pearls(second.player) + " pearls");
            second.player.getInventory().clearContent();
            player.getInventory().clearContent();
        });
    }

    private void testSecondInPhaseBlock() {
        BlockPos pos = MP_BASE.offset(4, 0, 4);
        server((level, player) -> place(second.player, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0.0f, 0.0f));
        context.waitTicks(3);
        server((level, player) -> level.setBlockAndUpdate(pos, phase(PhaseBlock.Phase.NORMAL, false)));
        context.waitTicks(60);
        check(!solid(pos), "a phase block closed on the second player");
        server((level, player) -> place(second.player, pos.getX() + 3.5, pos.getY(), pos.getZ() + 0.5, 0.0f, 0.0f));
        context.waitTicks(5);
        check(solid(pos), "a phase block stayed open after the second player left it");
        server((level, player) -> level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState()));
    }

    private void testSecondSeesOffset(UUID id) {
        BlockPos anchor = MP_BASE.offset(0, 0, 4);
        String fieldId = ChronoAnchorBlockEntity.defaultFieldId(anchor);
        standAgain();
        server((level, player) -> {
            level.setBlockAndUpdate(anchor, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState());
            place(second.player, anchor.getX() + 3.5, anchor.getY(), anchor.getZ() + 0.5, 0.0f, 0.0f);
        });
        context.waitTicks(10);
        server((level, player) -> {
            second.forget();
            configure(level, player, anchor, TimeMode.DILATION, FieldShape.SPHERE, 8.0, new Vec3i(2, 6, 0));
        });
        context.waitTicks(5);
        checkSecondField(fieldId, anchor, "when it moved");
        leave();
        rejoin(id);
        checkSecondField(fieldId, anchor, "on joining");
        server((level, player) -> level.setBlockAndUpdate(anchor, Blocks.AIR.defaultBlockState()));
        context.waitTicks(5);
    }

    private void checkSecondField(String fieldId, BlockPos anchor, String when) {
        server((level, player) -> {
            var sent = second.received(FieldSyncPayload.class).stream()
                    .filter(payload -> payload.fieldId().equals(fieldId)).toList();
            Vec3 wanted = Vec3.atCenterOf(anchor).add(2.0, 6.0, 0.0);
            check(!sent.isEmpty() && new Vec3(sent.getLast().cx(), sent.getLast().cy(), sent.getLast().cz())
                    .distanceTo(wanted) < 0.01, "the second player did not get the moved field " + when + ": " + sent);
        });
    }

    /** Puts the second player beside the shifter, on the side away from the first. */
    private void secondByShifter() {
        server((level, player) -> place(second.player, ERA.getX() + 5.5, ERA.getY(), ERA.getZ() + 0.5, 90.0f, 0.0f));
        context.waitTicks(5);
    }

    private void testSecondAtShifter() {
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            place(player, ERA.getX() + 0.5, ERA.getY() + 1, ERA.getZ() + 5.5, 180.0f, 10.0f);
        });
        context.waitTicks(30);
        resetEra(GameType.CREATIVE);
        build(buildingA());
        server((level, player) -> shifter(level).save(player));
        build(buildingB());
        secondByShifter();

        // Settings packets and the screen belong to the owner
        ChronoFieldConfig config = ChronoFieldConfig.get();
        boolean ownerOnly = config.anchorOwnerOnly;
        EraRegion other = new EraRegion(2, 2, 0);
        try {
            server((level, player) -> {
                config.anchorOwnerOnly = true;
                second.forget();
                second.player.gameMode.useItemOn(second.player, level, ItemStack.EMPTY, InteractionHand.MAIN_HAND,
                        hitOn(ERA, Direction.UP));
                for (UpdateEraPayload.Action action : UpdateEraPayload.Action.values()) {
                    second.send(new UpdateEraPayload(ERA, action, other, false));
                }
            });
            context.waitTicks(5);
            server((level, player) -> check(second.received(OpenEraScreenPayload.class).isEmpty()
                    && shifter(level).region().equals(ERA_REGION) && shifter(level).outline() && !shifter(level).sweeping(),
                    "someone else opened or changed a locked shifter"));
            checkBuilt(buildingB(), "after a stranger's packets");
            // The era was not overwritten either: the owner's shift still brings the first build
            shift();
            finishSweep();
            checkBuilt(buildingA(), "the owner's shift after a stranger's SAVE");
            server((level, player) -> {
                config.anchorOwnerOnly = false;
                second.send(new UpdateEraPayload(ERA, UpdateEraPayload.Action.APPLY, other, false));
            });
            context.waitTicks(5);
            server((level, player) -> check(shifter(level).region().equals(other),
                    "the unlocked shifter did not take the second player's packet, so the locked case proves nothing"));
        } finally {
            config.anchorOwnerOnly = ownerOnly;
        }

        // Standing where a pillar is about to appear
        resetEra(GameType.CREATIVE);
        for (int y = 0; y < 3; y++) {
            int height = y;
            server((level, player) -> put(level, at(2, height, 1), Blocks.STONE.defaultBlockState()));
        }
        server((level, player) -> {
            shifter(level).save(player);
            for (int y = 0; y < 3; y++) put(level, at(2, y, 1), Blocks.AIR.defaultBlockState());
            place(second.player, ERA.getX() + 2.5, ERA.getY(), ERA.getZ() + 1.5, 0.0f, 0.0f);
        });
        context.waitTicks(5);
        shift();
        finishSweep();
        server((level, player) -> check(level.noCollision(second.player) && second.player.getY() == ERA.getY() + 3,
                "the second player is at " + second.player.position().subtract(Vec3.atLowerCornerOf(ERA))
                        + " after a pillar appeared around them"));

        testSecondMiningMidSweep();
    }

    private Map<Item, Integer> materialsOfBoth() {
        Map<Item, Integer> count = materials();
        server((level, player) -> {
            for (int i = 0; i < second.player.getInventory().getContainerSize(); i++) {
                ItemStack stack = second.player.getInventory().getItem(i);
                if (!stack.is(Items.DIAMOND_PICKAXE)) add(count, stack);
            }
        });
        return count;
    }

    private void testSecondMiningMidSweep() {
        secondByShifter();
        server((level, player) -> second.player.getInventory().clearContent());
        survivalEra();
        secondByShifter();
        server((level, player) -> {
            second.player.getInventory().setItem(1, new ItemStack(Items.STONE, 8));
            second.player.getInventory().setItem(2, new ItemStack(Items.OAK_PLANKS, 8));
        });
        Map<Item, Integer> total = materialsOfBoth();
        host.runCommand("tick freeze");
        context.waitTicks(3);
        shift();
        host.runCommand("tick step 2");
        context.waitTicks(8);
        server((level, player) -> {
            int cursor = shifter(level).cursor();
            int area = ERA_REGION.layerArea();
            check(shifter(level).sweeping() && cursor >= area && cursor <= 3 * area, "the sweep is not half done: " + cursor);
            // One block already swapped in, one still waiting, then a block put where each kind was
            mine(level, at(0, 0, 2), Blocks.STONE_SLAB);
            mine(level, at(-2, 3, 0), Blocks.OAK_PLANKS);
            build(level, at(0, 0, 2), 2);
            build(level, at(-2, 3, 0), 1);
            build(level, at(0, 4, 0), 1);
        });
        host.runCommand("tick unfreeze");
        finishSweep();
        context.waitTicks(20);
        Map<Item, Integer> after = materialsOfBoth();
        check(after.equals(total), "a second player building mid-sweep changed the materials: " + total + " -> " + after);
        shift();
        finishSweep();
        after = materialsOfBoth();
        check(after.equals(total), "the shift back changed the materials: " + total + " -> " + after);
        server((level, player) -> second.player.getInventory().clearContent());
    }

    private void mine(ServerLevel level, BlockPos pos, Block expected) {
        second.player.getInventory().setSelectedSlot(0);
        second.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
        check(level.getBlockState(pos).is(expected) && second.player.gameMode.destroyBlock(pos),
                "the second player could not mine " + pos.subtract(ERA) + ": " + level.getBlockState(pos));
    }

    private void build(ServerLevel level, BlockPos pos, int slot) {
        second.player.getInventory().setSelectedSlot(slot);
        second.player.gameMode.useItemOn(second.player, level, second.player.getMainHandItem(), InteractionHand.MAIN_HAND,
                hitOn(pos, Direction.UP));
        check(!level.getBlockState(pos).isAir(), "the second player could not build at " + pos.subtract(ERA));
    }

    private static final BlockPos SERVER_BASE = new BlockPos(300, -60, 300);

    /** Every feature once on a dedicated server, then leaving in the middle of all of them and coming back. */
    private void testDedicatedServer() {
        Properties properties = new Properties();
        properties.setProperty("level-type", "minecraft:flat");
        properties.setProperty("gamemode", "survival");
        properties.setProperty("spawn-protection", "8");
        properties.setProperty("pause-when-empty-seconds", "0");
        BlockPos anchor = SERVER_BASE.offset(0, 0, 20);
        BlockPos phase = SERVER_BASE.offset(2, 0, 0);
        BlockPos start = SERVER_BASE.offset(0, 0, -8);
        BlockPos finish = start.offset(8, 0, 0);
        BlockPos foreign = SERVER_BASE.offset(-3, 0, 0);
        BlockPos era = SERVER_BASE.offset(14, 0, 0);
        UUID[] husk = new UUID[1];
        Vec3[] leftAt = new Vec3[1];
        try (TestDedicatedServerContext dedicated = context.worldBuilder().createServer(properties)) {
            host = dedicated;
            try (TestDedicatedServerConnection connection = dedicated.connect()) {
                connection.waitForChunksDownload();
                standAt(SERVER_BASE, 0.0f, 30.0f);
                context.waitTicks(30);
                server((level, player) -> {
                    check(level.getServer().isDedicatedServer() && !player.permissions()
                            .hasPermission(Permissions.COMMANDS_GAMEMASTER), "not a plain player on a dedicated server");
                    floor(level, SERVER_BASE, 22);
                    player.getInventory().clearContent();
                    level.setBlockAndUpdate(anchor, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState());
                    level.setBlockAndUpdate(phase, ModRegistry.PHASE_BLOCK.defaultBlockState());
                    BlockState gate = ModRegistry.CHRONO_GATE_BLOCK.defaultBlockState()
                            .setValue(ChronoGateBlock.FACING, Direction.EAST);
                    for (BlockPos pos : new BlockPos[] {start, finish, foreign, foreign.north(2)}) {
                        level.setBlockAndUpdate(pos, gate);
                    }
                    ChronoGateBlockEntity.pair(gateAt(level, start), gateAt(level, finish));
                    ChronoGateBlockEntity.pair(gateAt(level, foreign), gateAt(level, foreign.north(2)));
                    gateAt(level, start).setOwner(player.getUUID());
                    gateAt(level, foreign).setOwner(UUID.randomUUID());
                });
                standAt(SERVER_BASE, 0.0f, 30.0f);
                context.waitTicks(10);
                server((level, player) -> configure(level, player, anchor, TimeMode.DILATION, FieldShape.SPHERE, 8.0,
                        new Vec3i(0, 6, 0)));
                context.waitTicks(10);
                expectClientField(anchor, "on a dedicated server");

                // Settings packets: someone else's gate, a gate out of reach, then an own one
                GateSettings wide = new GateSettings(true, false, false, true, true, 7);
                context.runOnClient(mc -> ClientPlayNetworking.send(new UpdateGatePayload(foreign, wide, false)));
                context.runOnClient(mc -> ClientPlayNetworking.send(new UpdateGatePayload(start.offset(40, 0, 0), wide, false)));
                context.waitTicks(10);
                server((level, player) -> check(gateAt(level, foreign).settings().width() == 3,
                        "a player changed someone else's gate"));
                standAt(start.offset(0, 0, 2), 180.0f, 30.0f);
                context.runOnClient(mc -> ClientPlayNetworking.send(new UpdateGatePayload(start, wide, false)));
                context.waitTicks(10);
                server((level, player) -> check(gateAt(level, start).settings().width() == 7, "an own gate's width did not change"));

                cycleFromClient(phase);
                server((level, player) -> check(level.getBlockState(phase).getValue(PhaseBlock.PHASE) == PhaseBlock.Phase.SLOW,
                        "the phase block did not cycle"));
                context.runOnClient(mc -> check(mc.level.getBlockState(phase).getValue(PhaseBlock.PHASE) == PhaseBlock.Phase.SLOW,
                        "the client does not see the phase block's setting"));
                testSpawnProtection();

                // A finished run, so that there is a ghost
                runTrack(start);
                server((level, player) -> check(gateAt(level, start).last() != null, "no run was recorded on the server"));
                expectClientGhost("after a run");

                // Return Pearl: the return takes a rider off their horse
                standAt(SERVER_BASE, 180.0f, 40.0f);
                throwFromClient();
                Vec3 origin = Vec3.atBottomCenterOf(SERVER_BASE);
                server((level, player) -> {
                    check(player.position().distanceTo(origin) > 0.8, "the pearl did not teleport: " + player.position());
                    Horse horse = EntityTypes.HORSE.create(level, EntitySpawnReason.COMMAND);
                    horse.setNoAi(true);
                    horse.snapTo(player.getX(), player.getY(), player.getZ());
                    level.addFreshEntity(horse);
                    player.startRiding(horse, true, true);
                    check(player.isPassenger(), "could not mount the horse");
                });
                context.waitTicks(90);
                server((level, player) -> check(!player.isPassenger() && player.position().distanceTo(origin) < 0.1,
                        "a rider was not returned: " + player.position() + " riding " + player.isPassenger()));
                context.runOnClient(mc -> check(!mc.player.isPassenger() && mc.player.position().distanceTo(origin) < 0.5,
                        "the client disagrees about the return: " + mc.player.position()));
                server((level, player) -> level.getEntitiesOfClass(Horse.class, new AABB(SERVER_BASE).inflate(16))
                        .forEach(Entity::discard));

                // Now everything at once, and leave
                server((level, player) -> {
                    ItemStack pearl = new ItemStack(ModRegistry.RETURN_PEARL_ITEM);
                    player.getCooldowns().removeCooldown(player.getCooldowns().getCooldownGroup(pearl));
                    player.setGameMode(GameType.CREATIVE);
                    level.setBlockAndUpdate(era, ModRegistry.ERA_SHIFTER_BLOCK.defaultBlockState());
                    EraShifterBlockEntity shifter = (EraShifterBlockEntity) level.getBlockEntity(era);
                    shifter.setPlacer(player);
                    player.setGameMode(GameType.SURVIVAL);
                    shifter.apply(new EraRegion(3, 12, 0), true);
                    level.setBlockAndUpdate(era.east(), Blocks.STONE.defaultBlockState());
                    shifter.save(player);
                    level.setBlockAndUpdate(era.east(), Blocks.OAK_PLANKS.defaultBlockState());
                    Husk mob = EntityTypes.HUSK.create(level, EntitySpawnReason.COMMAND);
                    mob.setNoAi(true);
                    mob.setPersistenceRequired();
                    mob.snapTo(SERVER_BASE.getX() + 0.5, SERVER_BASE.getY(), SERVER_BASE.getZ() + 6.5);
                    level.addFreshEntity(mob);
                    husk[0] = mob.getUUID();
                });
                standAt(SERVER_BASE, 180.0f, 40.0f);
                throwFromClient();
                server((level, player) -> player.teleportTo(level, start.getX() - 1.5, start.getY(), start.getZ() + 0.5,
                        Set.of(), -90.0f, 0.0f, true));
                context.waitTicks(2);
                walk(start, -1.5, 2.5);
                UUID self = compute((level, player) -> player.getUUID());
                shootInto(husk[0], ModRegistry.SYNC_ARROW_ITEM, false);
                shootInto(self, ModRegistry.SYNC_ARROW_ITEM, false);
                freeze(husk[0], 600);
                context.waitTicks(5);
                check(clientTimeScale() == 0.0, "a player linked to a frozen mob runs on their client at " + clientTimeScale());
                server((level, player) -> {
                    check(ChronoGates.hasRuns(level, start), "no run to leave in the middle of");
                    check(ChronoFieldManager.get(level).getLinkedTime(player.getUUID()) != null, "no link to leave");
                    leftAt[0] = player.position();
                });
                host.runCommand("tick freeze");
                context.waitTicks(3);
                server((level, player) -> ((EraShifterBlockEntity) level.getBlockEntity(era)).shift(level));
                host.runCommand("tick step 2");
                context.waitTicks(6);
                server((level, player) -> check(((EraShifterBlockEntity) level.getBlockEntity(era)).sweeping(),
                        "no sweep to leave in the middle of"));
            }
            host.runCommand("tick unfreeze");
            context.waitTicks(30);
            host.runOnServer(server -> {
                ServerLevel level = server.overworld();
                check(server.getPlayerList().getPlayers().isEmpty(), "the player did not leave");
                check(!ChronoGates.hasRuns(level, start), "the run outlived its runner");
                check(ChronoFieldManager.get(level).isEntityInLocalStasis(husk[0]), "the mob lost its own freeze");
                check(ChronoFieldManager.get(level).getLinkedTime(husk[0]) == null, "the mob kept borrowed time");
                check(level.getEntitiesOfClass(ReturnPearlEntity.class, new AABB(SERVER_BASE).inflate(32)).isEmpty(),
                        "a pearl stayed behind");
            });
            try (TestDedicatedServerConnection connection = dedicated.connect()) {
                connection.waitForChunksDownload();
                context.waitTicks(100);
                server((level, player) -> {
                    check(player.position().distanceTo(leftAt[0]) < 0.6,
                            "rejoining moved the player: " + leftAt[0] + " -> " + player.position());
                    check(ChronoFieldManager.get(level).getLinkedTime(player.getUUID()) == null, "the link came back");
                    check(!((EraShifterBlockEntity) level.getBlockEntity(era)).sweeping(), "the sweep stalled");
                    check(level.getBlockState(era.east()).is(Blocks.STONE), "the sweep did not finish");
                });
                check(clientTimeScale() == 1.0, "the rejoined client still runs at " + clientTimeScale());
                expectClientField(anchor, "for a player joining late");
                context.runOnClient(mc -> {
                    check(mc.level.getBlockState(phase).getValue(PhaseBlock.PHASE) == PhaseBlock.Phase.SLOW,
                            "a late joiner does not see the phase block's setting");
                    check(mc.level.getBlockState(era.east()).is(Blocks.STONE), "a late joiner does not see the shifted era");
                });
                expectClientGhost("for a player joining late");
            }
        }
    }

    private void standAt(BlockPos pos, float yRot, float xRot) {
        server((level, player) -> player.teleportTo(level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5,
                Set.of(), yRot, xRot, true));
        context.waitTicks(10);
    }

    private void walk(BlockPos gate, double fromX, double toX) {
        for (double x = fromX + 1.0; x <= toX; x += 1.0) {
            double at = x;
            server((level, player) -> player.teleportTo(level, gate.getX() + at, gate.getY(), gate.getZ() + 0.5,
                    Set.of(), -90.0f, 0.0f, true));
            context.waitTicks(2);
        }
    }

    private void runTrack(BlockPos start) {
        server((level, player) -> player.teleportTo(level, start.getX() - 1.5, start.getY(), start.getZ() + 0.5,
                Set.of(), -90.0f, 0.0f, true));
        context.waitTicks(5);
        walk(start, -1.5, 10.5);
    }

    private void expectClientField(BlockPos anchor, String when) {
        Vec3 center = host.computeOnServer(server -> fieldAt(server.overworld(), anchor).getCenter());
        String id = ChronoAnchorBlockEntity.defaultFieldId(anchor);
        context.runOnClient(mc -> {
            var field = ClientFieldCache.getField(id);
            check(field != null && field.center.distanceTo(center) < 0.01,
                    "the offset field is wrong on the client " + when);
        });
    }

    private void expectClientGhost(String when) {
        for (int i = 0; i < 100; i++) {
            boolean seen = context.computeOnClient(mc -> {
                for (Entity entity : mc.level.entitiesForRendering()) {
                    if (entity instanceof EchoPhantomEntity ghost && ghost.isGateGhost()) return true;
                }
                return false;
            });
            if (seen) return;
            context.waitTicks(1);
        }
        check(false, "the client sees no gate ghost " + when);
    }

    private void cycleFromClient(BlockPos pos) {
        standAt(pos.offset(0, 0, -2), 0.0f, 30.0f);
        context.runOnClient(mc -> mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hitOn(pos, Direction.NORTH)));
        context.waitTicks(10);
    }

    /** Spawn protection only exists on a dedicated server with at least one operator. */
    private void testSpawnProtection() {
        NameAndId operator = new NameAndId(UUID.randomUUID(), "v18operator");
        BlockPos spawn = compute((level, player) -> level.getRespawnData().pos());
        standAt(spawn.offset(0, 0, -2), 0.0f, 30.0f);
        context.waitTicks(20);
        server((level, player) -> {
            floor(level, spawn, 3);
            level.setBlockAndUpdate(spawn, ModRegistry.PHASE_BLOCK.defaultBlockState());
            level.getServer().getPlayerList().op(operator);
            check(!level.mayInteract(player, spawn), "the test spot is not spawn protected");
        });
        cycleFromClient(spawn);
        server((level, player) -> {
            check(level.getBlockState(spawn).getValue(PhaseBlock.PHASE) == PhaseBlock.Phase.STASIS,
                    "a phase block was cycled inside spawn protection");
            level.getServer().getPlayerList().deop(operator);
        });
    }

    private void throwFromClient() {
        server((level, player) -> player.setItemInHand(InteractionHand.MAIN_HAND,
                new ItemStack(ModRegistry.RETURN_PEARL_ITEM)));
        context.waitTicks(5);
        context.runOnClient(mc -> mc.gameMode.useItem(mc.player, InteractionHand.MAIN_HAND));
        context.waitTicks(20);
    }
}
