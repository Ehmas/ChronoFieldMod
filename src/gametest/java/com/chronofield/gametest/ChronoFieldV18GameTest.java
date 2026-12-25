package com.chronofield.gametest;

import com.chronofield.ChronoFieldMod;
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
        if (!offset && !phase && !pearl && !sync && !gate) return;
        this.context = context;
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            this.sp = world;
            context.waitTicks(30);
            if (offset) testAnchorFieldOffset();
            if (phase) testPhaseBlock();
            if (pearl) testReturnPearl();
            if (sync) testSyncArrow();
            if (gate) testChronoGate();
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
}
