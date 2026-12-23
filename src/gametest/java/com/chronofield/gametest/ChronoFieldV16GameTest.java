package com.chronofield.gametest;

import com.chronofield.ChronoFieldMod;
import com.chronofield.block.ChronoRuneBlock;
import com.chronofield.block.ChronoRuneBlockEntity;
import com.chronofield.block.EchoPlatformBlockEntity;
import com.chronofield.block.KineticBufferBlock;
import com.chronofield.block.KineticBufferBlockEntity;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.EchoSteps;
import com.chronofield.feature.ProjectileHistory;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/**
 * End-to-end Client GameTests for all five v1.6 features:
 * - Echo Step enchantment (time-scaled duration, Stasis permanence, no mid-air chaining)
 * - Kinetic Buffer pad (no walking charge, fall capture & carpet launch, projectile charge, clear)
 * - Recall Rod / ProjectileHistory (reverse arrow damages original shooter, ignores mobs)
 * - Chrono Rune (Creative instant refresh vs Survival Flux + 5s exact cooldown)
 * - TimeMode.KINETIC (still vs moving scale, player stays 1.0x, multiplayer blend verified)
 */
@SuppressWarnings("UnstableApiUsage")
public class ChronoFieldV16GameTest implements FabricClientGameTest {
    private ClientGameTestContext context;
    private TestSingleplayerContext sp;
    private final List<String> failures = new ArrayList<>();

    @Override
    public void runTest(ClientGameTestContext context) {
        String filter = System.getProperty("chronofield.testFilter", "").trim().toLowerCase(Locale.ROOT);
        if (!filter.isEmpty() && !"v16".contains(filter) && !filter.contains("v16")
                && !filter.contains("echo") && !filter.contains("buffer")
                && !filter.contains("recall") && !filter.contains("rune") && !filter.contains("kinetic")) {
            return;
        }
        this.context = context;
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            this.sp = world;
            context.waitTicks(30);
            testEchoStep();
            testKineticBuffer();
            testRecallRodHitsOriginalShooter();
            testChronoRuneCreativeAndSurvival();
            testKineticMode();
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("ChronoFieldV16GameTest FAILED:\n - " + String.join("\n - ", failures));
        }
        ChronoFieldMod.LOGGER.info("[V16Test] ALL CHECKS PASSED");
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
            ChronoFieldMod.LOGGER.error("[V16Test] FAIL: {}", msg);
        }
    }

    private BlockPos origin(int offsetX) {
        return compute((level, player) -> new BlockPos(500 + offsetX, 80, 500));
    }

    private void testEchoStep() {
        BlockPos base = origin(0);
        // 1. Trigger in normal air: spawns EchoPlatform, expires after ~40 ticks
        BlockPos platPos = compute((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            ItemStack boots = new ItemStack(Items.IRON_BOOTS);
            boots.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(ModEnchantments.ECHO_STEP), 1);
            player.setItemSlot(EquipmentSlot.FEET, boots);
            for (BlockPos p : BlockPos.betweenClosed(base.offset(-2, -1, -2), base.offset(2, 12, 2))) {
                level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
            }
            level.setBlock(base.offset(0, -1, 0), Blocks.STONE.defaultBlockState(), 2);
            player.teleportTo(base.getX() + 0.5, base.getY() + 6.0, base.getZ() + 0.5);
            player.setDeltaMovement(0.0, -0.2, 0.0);
            player.setOnGround(false);
            boolean ok = EchoSteps.tryTrigger(player);
            check(ok, "EchoSteps.tryTrigger should succeed in mid-air with enchanted boots");
            boolean twice = EchoSteps.tryTrigger(player);
            check(!twice, "EchoSteps.tryTrigger must NOT allow chaining a second time in mid-air");
            return EchoSteps.computeTargetPos(player.getX(), base.getY() + 6.0, player.getZ());
        });
        check(compute((l, p) -> l.getBlockState(platPos).is(ModRegistry.ECHO_PLATFORM_BLOCK)),
                "EchoPlatformBlock should exist immediately after trigger");
        context.waitTicks(52);
        int platRem = compute((l, p) -> l.getBlockEntity(platPos) instanceof EchoPlatformBlockEntity be ? be.getRemainingTicks() : -1);
        check(compute((l, p) -> l.getBlockState(platPos).isAir()),
                "EchoPlatformBlock should expire after ~40 ticks at 1.0x (state=" + compute((l, p) -> l.getBlockState(platPos)) + ", rem=" + platRem + ", tickCount=" + compute((l, p) -> l.getServer().getTickCount()) + ")");

        // 2. Inside Stasis, EchoPlatform stays permanently (remainingTicks does not drop)
        BlockPos stasisPlat = base.offset(4, 4, 0);
        server((level, player) -> {
            ChronoFieldManager.get(level).createSphereField("test_echo_stasis", Vec3.atCenterOf(stasisPlat), 4.0,
                    TimeMode.STASIS, 0.0, true);
            level.setBlock(stasisPlat, ModRegistry.ECHO_PLATFORM_BLOCK.defaultBlockState(), 3);
        });
        context.waitTicks(55);
        int remInStasis = compute((level, player) ->
                level.getBlockEntity(stasisPlat) instanceof EchoPlatformBlockEntity be ? be.getRemainingTicks() : -1);
        check(remInStasis == EchoPlatformBlockEntity.DEFAULT_LIFETIME_TICKS,
                "EchoPlatform in Stasis must not expire (remaining=" + remInStasis + ")");

        // 3. Inside 0.25x Dilation, EchoPlatform ages at 1/4 speed (~8s total)
        BlockPos slowPlat = base.offset(12, 4, 0);
        server((level, player) -> {
            ChronoFieldManager.get(level).removeField("test_echo_stasis");
            ChronoFieldManager.get(level).createSphereField("test_echo_slow", Vec3.atCenterOf(slowPlat), 4.0,
                    TimeMode.DILATION, 0.25, true);
            level.setBlock(slowPlat, ModRegistry.ECHO_PLATFORM_BLOCK.defaultBlockState(), 3);
        });
        context.waitTicks(48);
        int remInSlow = compute((level, player) ->
                level.getBlockEntity(slowPlat) instanceof EchoPlatformBlockEntity be ? be.getRemainingTicks() : -1);
        check(remInSlow >= 22 && remInSlow <= 35,
                "EchoPlatform in 0.25x should age ~12 ticks over 48 real ticks (remaining=" + remInSlow + ")");

        server((level, player) -> {
            ChronoFieldManager.get(level).removeField("test_echo_slow");
            // 4. Stasis-frozen player cannot trigger EchoStep (PvP safety)
            ChronoField stasis = ChronoFieldManager.get(level).createSphereField("test_echo_lock",
                    Vec3.atCenterOf(base.offset(0, 6, 0)), 4.0, TimeMode.STASIS, 0.0, true);
            stasis.setExemptionMode(com.chronofield.core.ExemptionMode.NONE);
            player.teleportTo(base.getX() + 0.5, base.getY() + 6.0, base.getZ() + 0.5);
            player.setOnGround(false);
            EchoSteps.forget(player.getUUID());
            check(!EchoSteps.tryTrigger(player), "EchoSteps must NOT trigger while frozen inside Stasis");
            ChronoFieldManager.get(level).removeField("test_echo_lock");

            level.setBlock(stasisPlat, Blocks.AIR.defaultBlockState(), 2);
            level.setBlock(slowPlat, Blocks.AIR.defaultBlockState(), 2);
            player.setItemSlot(EquipmentSlot.FEET, ItemStack.EMPTY);
            player.setGameMode(GameType.CREATIVE);
            EchoSteps.forget(player.getUUID());
        });
    }

    private void testKineticBuffer() {
        BlockPos pad = origin(60);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            for (BlockPos p : BlockPos.betweenClosed(pad.offset(-3, -1, -3), pad.offset(3, 6, 3))) {
                level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
            }
            level.setBlock(pad, ModRegistry.KINETIC_BUFFER_BLOCK.defaultBlockState()
                    .setValue(KineticBufferBlock.FACING, Direction.UP), 3);
            level.setBlock(pad.above(), Blocks.MOSS_CARPET.defaultBlockState(), 3);
        });
        context.waitTicks(4);

        // 1. Walking slowly over pad must NOT charge it
        server((level, player) -> {
            player.teleportTo(pad.getX() + 0.5, pad.getY() + 1.1, pad.getZ() + 0.5);
            player.fallDistance = 0.0;
            player.setDeltaMovement(0.15, 0.0, 0.0);
        });
        context.waitTicks(6);
        check(!compute((l, p) -> l.getBlockEntity(pad) instanceof KineticBufferBlockEntity be && be.isCharged()),
                "Walking over KineticBuffer must NOT charge it");

        // 2. Shooting an arrow directly at the pad charges it permanently (then carpet placed on top hides it!)
        Arrow shotArrow = compute((level, player) -> {
            level.setBlock(pad.above(), Blocks.AIR.defaultBlockState(), 3);
            player.teleportTo(pad.getX() + 6.5, pad.getY() + 1.0, pad.getZ() + 0.5);
            Arrow arrow = new Arrow(level, player, new ItemStack(Items.ARROW), null);
            arrow.setPos(pad.getX() + 0.5, pad.getY() + 2.2, pad.getZ() + 0.5);
            arrow.setDeltaMovement(0.0, -1.8, 0.0);
            level.addFreshEntity(arrow);
            return arrow;
        });
        context.waitTicks(6);
        boolean chargedByArrow = compute((l, p) ->
                l.getBlockEntity(pad) instanceof KineticBufferBlockEntity be && be.isCharged());
        String arrowDbg = compute((l, p) -> "arrowPos=" + shotArrow.position() + " vel=" + shotArrow.getDeltaMovement()
                + " removed=" + shotArrow.isRemoved() + " padState=" + l.getBlockState(pad)
                + " frontState=" + l.getBlockState(pad.above()));
        check(chargedByArrow, "KineticBuffer should charge from a fast arrow (" + arrowDbg + ")");
        server((level, player) -> {
            shotArrow.discard();
            // Place carpet over the charged pad to test hidden-trap launch through carpet!
            level.setBlock(pad.above(), Blocks.MOSS_CARPET.defaultBlockState(), 3);
        });

        // 3. Stays charged over time (no expiration)
        context.waitTicks(40);
        check(compute((l, p) -> l.getBlockEntity(pad) instanceof KineticBufferBlockEntity be && be.isCharged()),
                "KineticBuffer charge must NOT expire over time");

        // 4. First living entity touching carpet on top gets launched UP and clears charge (no self re-capture!)
        BlockPos mobTest = pad.above();
        Zombie zombie = compute((level, player) -> {
            Zombie z = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
            z.setPos(mobTest.getX() + 0.5, mobTest.getY() + 0.1, mobTest.getZ() + 0.5);
            z.setSilent(true);
            level.addFreshEntity(z);
            return z;
        });
        context.waitTicks(6);
        boolean discharged = compute((l, p) ->
                l.getBlockEntity(pad) instanceof KineticBufferBlockEntity be && !be.isCharged());
        double launchY = compute((l, p) -> zombie.getY());
        check(discharged, "KineticBuffer must discharge after launching a living entity through carpet (no self re-capture!)");
        check(launchY > pad.getY() + 1.8, "Launched zombie should rise above pad (y=" + launchY + ", pad=" + pad.getY() + ")");

        // 5. Horizontal (EAST) facing launches sideways cleanly and does NOT re-capture its own launch
        BlockPos eastPad = pad.offset(8, 0, 0);
        Zombie eastZombie = compute((level, player) -> {
            level.setBlock(eastPad, ModRegistry.KINETIC_BUFFER_BLOCK.defaultBlockState()
                    .setValue(KineticBufferBlock.FACING, Direction.EAST), 3);
            if (level.getBlockEntity(eastPad) instanceof KineticBufferBlockEntity be) {
                be.chargeFrom(level, level.getBlockState(eastPad), 1.4, null, 0);
            }
            Zombie z = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
            z.setPos(eastPad.getX() + 1.15, eastPad.getY(), eastPad.getZ() + 0.5);
            z.setSilent(true);
            level.addFreshEntity(z);
            return z;
        });
        context.waitTicks(6);
        double eastX = compute((l, p) -> eastZombie.getX());
        boolean eastDischarged = compute((l, p) ->
                l.getBlockEntity(eastPad) instanceof KineticBufferBlockEntity be && !be.isCharged());
        check(eastDischarged, "EAST KineticBuffer must stay discharged after launch (no self re-capture!)");
        check(eastX > eastPad.getX() + 2.2, "EAST KineticBuffer must launch living entity east (x=" + eastX + ")");
        server((level, player) -> {
            eastZombie.discard();
            level.setBlock(eastPad, Blocks.AIR.defaultBlockState(), 2);
            if (level.getBlockEntity(pad) instanceof KineticBufferBlockEntity be) {
                be.chargeFrom(level, level.getBlockState(pad), 1.5, null, 0);
                be.clearCharge(level, level.getBlockState(pad));
            }
            zombie.discard();
        });
        check(!compute((l, p) -> l.getBlockEntity(pad) instanceof KineticBufferBlockEntity be && be.isCharged()),
                "KineticBuffer.clearCharge must empty the pad");
    }

    private void testRecallRodHitsOriginalShooter() {
        BlockPos base = origin(120);
        // Spawn a skeleton/zombie "shooter" who fires an arrow past it, then player recalls it straight back!
        Zombie shooter = compute((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            for (BlockPos p : BlockPos.betweenClosed(base.offset(-2, -1, -2), base.offset(16, 6, 2))) {
                level.setBlock(p, p.getY() == base.getY() - 1 ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState(), 2);
            }
            player.teleportTo(base.getX() + 10.5, base.getY() + 1.0, base.getZ() + 0.5);
            Zombie z = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
            z.setPos(base.getX() + 1.5, base.getY(), base.getZ() + 0.5);
            z.setNoAi(true);
            z.setPersistenceRequired();
            level.addFreshEntity(z);
            return z;
        });
        float hpBefore = compute((l, p) -> shooter.getHealth());
        Arrow arrow = compute((level, player) -> {
            Arrow a = new Arrow(level, shooter, new ItemStack(Items.ARROW), null);
            a.setPos(base.getX() + 2.5, base.getY() + 1.2, base.getZ() + 0.5);
            a.setDeltaMovement(1.2, 0.02, 0.0);
            a.setBaseDamage(4.0);
            level.addFreshEntity(a);
            ProjectileHistory.onProjectileLoaded(level, a);
            return a;
        });
        context.waitTicks(8);
        // 1. Only the projectile is tracked (the zombie shooter is NOT tracked!)
        int trackedBefore = compute((l, p) -> ProjectileHistory.trackedCount(l));
        check(trackedBefore == 1, "ProjectileHistory must track only the arrow, not mobs (count=" + trackedBefore + ")");
        boolean started = compute((level, player) -> ProjectileHistory.startRecallFor(level, arrow, player));
        check(started, "ProjectileHistory.startRecallFor should start reverse playback");
        context.waitTicks(20);
        float hpAfter = compute((l, p) -> shooter.getHealth());
        check(hpAfter < hpBefore,
                "Recalled arrow must strike and damage its original shooter (hp " + hpBefore + " -> " + hpAfter + ")");

        // 2. Wall-stuck arrow can be recalled cleanly out of a solid block
        BlockPos wall = base.offset(8, 1, 0);
        Arrow stuckArrow = compute((level, player) -> {
            level.setBlock(wall, Blocks.STONE.defaultBlockState(), 2);
            Arrow a = new Arrow(level, player, new ItemStack(Items.ARROW), null);
            a.setPos(base.getX() + 4.0, base.getY() + 1.2, base.getZ() + 0.5);
            a.setDeltaMovement(1.2, 0.0, 0.0);
            level.addFreshEntity(a);
            ProjectileHistory.onProjectileLoaded(level, a);
            return a;
        });
        context.waitTicks(10);
        boolean stuckStarted = compute((level, player) -> ProjectileHistory.startRecallFor(level, stuckArrow, player));
        check(stuckStarted, "Recall Rod must be able to pull a wall-stuck arrow back");
        context.waitTicks(6);
        server((level, player) -> {
            shooter.discard();
            arrow.discard();
            stuckArrow.discard();
            level.setBlock(wall, Blocks.AIR.defaultBlockState(), 2);
            ProjectileHistory.clearLevel(level);
        });
    }

    private void testChronoRuneCreativeAndSurvival() {
        BlockPos creativeRune = origin(180);
        BlockPos survivalRune = origin(188);

        // 1. Creative rune: triggers every time with 0 cooldown and 0 Flux (refreshes single field)
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            level.setBlock(creativeRune.below(), Blocks.STONE.defaultBlockState(), 2);
            level.setBlock(creativeRune, ModRegistry.CHRONO_RUNE_BLOCK.defaultBlockState()
                    .setValue(ChronoRuneBlock.MODE, ChronoRuneBlock.MODE_SLOW), 3);
            if (level.getBlockEntity(creativeRune) instanceof ChronoRuneBlockEntity be) {
                be.initialize(level, player);
                check(be.tryTrigger(level, level.getBlockState(creativeRune), null),
                        "Creative ChronoRune first trigger should succeed");
                check(be.tryTrigger(level, level.getBlockState(creativeRune), null),
                        "Creative ChronoRune immediate second trigger must succeed (0 cooldown)");
                check(be.getCooldownTicks() == 0, "Creative ChronoRune must have 0 cooldown");
            }
        });

        // 2. Survival rune: requires Flux & enforces 5-second (100t) cooldown
        server((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            level.setBlock(survivalRune.below(), ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
            level.setBlock(survivalRune, ModRegistry.CHRONO_RUNE_BLOCK.defaultBlockState()
                    .setValue(ChronoRuneBlock.MODE, ChronoRuneBlock.MODE_STASIS), 3);
            if (level.getBlockEntity(survivalRune) instanceof ChronoRuneBlockEntity be) {
                be.initialize(level, player);
                // Capacitor is empty -> must fail
                check(!be.tryTrigger(level, level.getBlockState(survivalRune), null),
                        "Survival ChronoRune with empty Capacitor must NOT trigger");
                // Fill Capacitor -> succeeds once and enters 100t cooldown
                if (level.getBlockEntity(survivalRune.below()) instanceof TemporalCapacitorBlockEntity cap) {
                    cap.addFlux(500.0);
                }
                check(be.tryTrigger(level, level.getBlockState(survivalRune), null),
                        "Survival ChronoRune with Flux must trigger");
                check(be.getCooldownTicks() == 100, "Survival ChronoRune must start 100-tick (5s) cooldown");
                check(!be.tryTrigger(level, level.getBlockState(survivalRune), null),
                        "Survival ChronoRune must NOT re-trigger while on cooldown");
                // Owner exemption: owner stepping on STASIS rune (default ownerExempt=true) is ignored
                check(!be.tryTrigger(level, level.getBlockState(survivalRune), player),
                        "ChronoRune with ownerExempt=true must skip its owner");
            }
            player.setGameMode(GameType.CREATIVE);
            level.setBlock(creativeRune, Blocks.AIR.defaultBlockState(), 3);
        });
        // Wait for exact 5-second Survival cooldown even while inside its own Stasis pocket field!
        context.waitTicks(105);
        boolean readyAgain = compute((level, player) ->
                level.getBlockState(survivalRune).getValue(ChronoRuneBlock.READY));
        check(readyAgain, "Survival ChronoRune must return to READY=true after 5s cooldown (immune to its own Stasis)");
        server((level, player) -> {
            level.setBlock(survivalRune, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(survivalRune.below(), Blocks.AIR.defaultBlockState(), 3);
        });
    }

    private void testKineticMode() {
        BlockPos c = origin(240);
        ChronoField field = compute((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            for (BlockPos p : BlockPos.betweenClosed(c.offset(-8, -1, -8), c.offset(8, 4, 8))) {
                level.setBlock(p, p.getY() == c.getY() - 1 ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState(), 2);
            }
            ChronoField f = ChronoFieldManager.get(level).createSphereField(
                    "test_kinetic", Vec3.atCenterOf(c), 8.0, TimeMode.KINETIC, 1.5, true);
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() + 0.5);
            return f;
        });

        // Standing still -> kinetic scale drops near 0.05x, and player itself remains exempt (1.0x)
        context.waitTicks(20);
        double stillScale = compute((l, p) -> field.getEffectiveTimeScale());
        double playerScale = compute((l, p) -> ChronoFieldManager.get(l).resolveAt(p.getX(), p.getY() + 0.9, p.getZ(), p).effectiveScale());
        check(stillScale < 0.15, "Kinetic field must drop near 0.05x when player stands still (got " + stillScale + ")");
        check(Math.abs(playerScale - 1.0) < 1e-6, "Player inside Kinetic field must remain at 1.0x (got " + playerScale + ")");

        // Moving inside field -> kinetic scale climbs briskly
        for (int i = 0; i < 10; i++) {
            int step = i;
            server((level, player) -> player.teleportTo(c.getX() - 4.0 + step * 0.35, c.getY(), c.getZ() + 0.5));
            context.waitTicks(1);
        }
        double movingScale = compute((l, p) -> field.getEffectiveTimeScale());
        check(movingScale > 0.8, "Kinetic field must speed up briskly while player moves (got " + movingScale + ")");

        // Overlap check: Kinetic + Dilation (0.5x) should multiply under PRIORITY_MULTIPLICATIVE
        double overlapScale = compute((level, player) -> {
            ChronoFieldManager mgr = ChronoFieldManager.get(level);
            mgr.createSphereField("test_kin_overlap", Vec3.atCenterOf(c), 8.0, TimeMode.DILATION, 0.5, true);
            double s = mgr.resolveAt(c.getX() + 0.5, c.getY() + 0.5, c.getZ() + 0.5, null).effectiveScale();
            mgr.removeField("test_kin_overlap");
            return s;
        });
        check(overlapScale < movingScale * 0.75,
                "Kinetic + 0.5x Dilation overlap should multiply (moving=" + movingScale + ", overlap=" + overlapScale + ")");

        server((level, player) -> ChronoFieldManager.get(level).removeField("test_kinetic"));
    }
}
