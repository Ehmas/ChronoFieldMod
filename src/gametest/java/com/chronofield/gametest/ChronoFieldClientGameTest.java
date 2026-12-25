package com.chronofield.gametest;

import com.chronofield.ChronoFieldMod;
import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.client.ClientFieldCache;
import com.chronofield.client.screen.ChronoAnchorScreen;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.PhaseShiftPhysics;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import com.chronofield.entity.ChronoOrbEntity;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.registry.ModRegistry;
import com.chronofield.watch.PocketWatchRewinder;
import com.chronofield.item.DeathInsuranceItem;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Real End-to-End Minecraft 26.4 Client + Integrated Server GameTest!
 * Verifies every major mode & bug fix on the REAL Vulkan client + integrated server:
 * 1. Stasis: Arrow & ItemEntity have ZERO client-side rubber-banding over 25 ticks,
 *    then cleanly restore original momentum on release.
 * 2. Slow-Motion Dilation (0.10x): Smooth continuous client sub-tick partialTick without stutter.
 * 3. Rewind (TNT + Mob Animation): TNT explodes -> Rewind restores TNT block & crater with ZERO
 *    re-explosion after 120 ticks, AND client Zombie walkAnimation actively animates during Rewind!
 * 4. Stasis -> Rewind -> Normal transition: Arrow NoGravity cleanly returns to false.
 * 5. Loop Mode & EchoPhantom + ChronoAnchorScreen + PhaseCaliper HUD.
 */
@SuppressWarnings("UnstableApiUsage")
public class ChronoFieldClientGameTest implements FabricClientGameTest {

    @Override
    public void runTest(ClientGameTestContext context) {
        String filter = System.getProperty("chronofield.testFilter", "").trim().toLowerCase(java.util.Locale.ROOT);
        if (!filter.isEmpty() && !"client".contains(filter)) {
            ChronoFieldMod.LOGGER.info("[ClientGameTest] Skipped by chronofield.testFilter={}", filter);
            return;
        }
        TestWorldSave save;
        BlockPos persistAnchor;
        try (TestSingleplayerContext sp = context.worldBuilder().create()) {
            context.waitTicks(30);
            ChronoFieldMod.LOGGER.info("[ClientGameTest] Singleplayer world loaded.");

            AtomicReference<BlockPos> originRef = new AtomicReference<>();
            sp.getServer().runOnServer(server -> {
                ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
                player.setGameMode(GameType.CREATIVE);
                ServerLevel level = player.level();
                // Place flat stone test pad directly on the superflat ground in front of player (South, +Z)
                BlockPos playerPos = player.blockPosition();
                BlockPos padOrigin = new BlockPos(playerPos.getX(), playerPos.getY(), playerPos.getZ() + 10);
                for (int dx = -8; dx <= 8; dx++) {
                    for (int dz = -8; dz <= 8; dz++) {
                        level.setBlock(padOrigin.offset(dx, -1, dz), Blocks.STONE.defaultBlockState(), 3);
                        for (int dy = 0; dy <= 6; dy++) {
                            level.setBlock(padOrigin.offset(dx, dy, dz), Blocks.AIR.defaultBlockState(), 3);
                        }
                    }
                }
                player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModRegistry.PHASE_CALIPER_ITEM));
                player.teleportTo(padOrigin.getX() + 0.5, padOrigin.getY() + 1.0, padOrigin.getZ() - 10.0);
                originRef.set(padOrigin);
            });
            // Aim client camera directly South (+Z) toward the test pad so screenshots frame the fields!
            context.runOnClient(client -> {
                if (client.player != null) {
                    client.player.setYRot(0.0f);
                    client.player.setXRot(8.0f);
                }
            });
            context.waitTicks(5);
            BlockPos pad = originRef.get();

            // =========================================================================
            // TEST 1: STASIS — ZERO CLIENT RUBBER-BANDING FOR ARROWS & DROPPED ITEMS
            // =========================================================================
            AtomicInteger arrowIdRef = new AtomicInteger(-1);
            AtomicInteger itemIdRef = new AtomicInteger(-1);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Vec3 center = Vec3.atCenterOf(pad.above(2));
                ChronoField stasis = ChronoFieldManager.get(level)
                        .createSphereField("gt_stasis", center, 6.0, TimeMode.STASIS, 0.0, true);
                stasis.setExemptionMode(ExemptionMode.ALL_PLAYERS);
                ChronoFieldManager.get(level).markDirtyAndSync(stasis);

                Arrow arrow = EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND);
                arrow.setPos(center.x - 1.0, center.y, center.z);
                arrow.setDeltaMovement(1.4, 0.25, 0.0);
                level.addFreshEntity(arrow);
                arrowIdRef.set(arrow.getId());

                ItemEntity item = new ItemEntity(level, center.x + 1.0, center.y, center.z, new ItemStack(Items.DIAMOND));
                item.setDeltaMovement(0.35, 0.3, 0.0);
                level.addFreshEntity(item);
                itemIdRef.set(item.getId());
            });

            context.waitTicks(4);
            Vec3[] frozenClientPos = new Vec3[2];
            context.runOnClient(client -> {
                Entity clientArrow = client.level.getEntity(arrowIdRef.get());
                Entity clientItem = client.level.getEntity(itemIdRef.get());
                assertTrue(clientArrow != null, "Client arrow must exist in ClientLevel");
                assertTrue(clientItem != null, "Client item must exist in ClientLevel");
                frozenClientPos[0] = clientArrow.position();
                frozenClientPos[1] = clientItem.position();
            });

            for (int t = 0; t < 25; t++) {
                context.waitTick();
                int tickNum = t;
                context.runOnClient(client -> {
                    Entity ca = client.level.getEntity(arrowIdRef.get());
                    Entity ci = client.level.getEntity(itemIdRef.get());
                    assertTrue(ca != null && ci != null, "Frozen entities disappeared at tick " + tickNum);
                    double arrowDrift = ca.position().distanceTo(frozenClientPos[0]);
                    double itemDrift = ci.position().distanceTo(frozenClientPos[1]);
                    assertTrue(arrowDrift < 0.01,
                            "Client arrow rubber-banded/fell in Stasis at tick " + tickNum + "! drift=" + arrowDrift);
                    assertTrue(itemDrift < 0.01,
                            "Client item rubber-banded/fell in Stasis at tick " + tickNum + "! drift=" + itemDrift);
                });
            }
            context.takeScreenshot("chronofield_01_stasis_frozen");
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 1A: Zero client rubber-banding in Stasis!");

            // Release Stasis -> verify Arrow immediately shoots forward with original momentum!
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoField f = ChronoFieldManager.get(level).getField("gt_stasis");
                f.setMode(TimeMode.DILATION);
                f.setConfiguredTimeScale(1.0);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });
            context.waitTicks(15);
            context.runOnClient(client -> {
                Entity ca = client.level.getEntity(arrowIdRef.get());
                assertTrue(ca != null, "Arrow should still exist after release");
                double moved = ca.position().distanceTo(frozenClientPos[0]);
                assertTrue(moved > 4.0, "Arrow did not restore momentum after Stasis ended! moved=" + moved);
            });
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoFieldManager.get(level).removeField("gt_stasis");
                Entity a = level.getEntity(arrowIdRef.get());
                Entity i = level.getEntity(itemIdRef.get());
                if (a != null) a.discard();
                if (i != null) i.discard();
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 1B: Stasis momentum release verified on client!");

            // =========================================================================
            // TEST 1C: 4.0x ACCELERATION — ZERO TELEPORTATION FOR MOBS & ARROWS!
            // =========================================================================
            AtomicInteger fastZombieIdRef = new AtomicInteger(-1);
            AtomicInteger fastArrowIdRef = new AtomicInteger(-1);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Vec3 center = Vec3.atCenterOf(pad.above(2));
                ChronoField fast = ChronoFieldManager.get(level)
                        .createSphereField("gt_fast4x", center, 12.0, TimeMode.DILATION, 4.0, true);
                fast.setExemptionMode(ExemptionMode.ALL_PLAYERS);
                ChronoFieldManager.get(level).markDirtyAndSync(fast);

                var zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
                zombie.setPos(center.x - 6.0, pad.getY(), center.z);
                level.addFreshEntity(zombie);
                fastZombieIdRef.set(zombie.getId());

                Arrow fastArrow = EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND);
                fastArrow.setPos(center.x - 8.0, center.y + 1.0, center.z);
                fastArrow.setDeltaMovement(0.35, 0.15, 0.0);
                level.addFreshEntity(fastArrow);
                fastArrowIdRef.set(fastArrow.getId());
            });
            context.waitTicks(3);

            Vec3[] prevFastEnd = new Vec3[2];
            int[] mobMovingTicks = {0};
            double[] maxArrowGap = {0.0};
            double[] maxMobGap = {0.0};
            for (int t = 0; t < 10; t++) {
                sp.getServer().runOnServer(server -> {
                    Entity z = server.overworld().getEntity(fastZombieIdRef.get());
                    if (z != null) {
                        z.setDeltaMovement(0.18, z.getDeltaMovement().y, 0.0);
                    }
                });
                context.waitTick();
                int tickIdx = t;
                context.runOnClient(client -> {
                    Entity cz = client.level.getEntity(fastZombieIdRef.get());
                    Entity ca = client.level.getEntity(fastArrowIdRef.get());
                    if (cz != null) {
                        Vec3 oldPos = cz.oldPosition();
                        Vec3 curPos = cz.position();
                        if (prevFastEnd[0] != null) {
                            double gap = oldPos.distanceTo(prevFastEnd[0]);
                            if (gap > maxMobGap[0]) maxMobGap[0] = gap;
                        }
                        if (curPos.distanceTo(oldPos) > 0.05) {
                            mobMovingTicks[0]++;
                        }
                        prevFastEnd[0] = curPos;
                    }
                    if (ca != null && tickIdx < 5) {
                        Vec3 oldPos = ca.oldPosition();
                        Vec3 curPos = ca.position();
                        if (prevFastEnd[1] != null) {
                            double gap = oldPos.distanceTo(prevFastEnd[1]);
                            if (gap > maxArrowGap[0]) maxArrowGap[0] = gap;
                        }
                        prevFastEnd[1] = curPos;
                    }
                });
            }
            assertTrue(maxArrowGap[0] < 0.05,
                    "4.0x Arrow had a tick-skipping teleport gap between prevEnd and oldPos! maxGap=" + maxArrowGap[0]);
            assertTrue(maxMobGap[0] < 0.05,
                    "4.0x Zombie had a tick-skipping teleport gap between prevEnd and oldPos! maxGap=" + maxMobGap[0]);
            assertTrue(mobMovingTicks[0] >= 7,
                    "4.0x Zombie froze between server sync packets instead of gliding continuously! movingTicks=" + mobMovingTicks[0]);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoFieldManager.get(level).removeField("gt_fast4x");
                Entity z = level.getEntity(fastZombieIdRef.get());
                Entity a = level.getEntity(fastArrowIdRef.get());
                if (z != null) z.discard();
                if (a != null) a.discard();
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 1C: 4.0x Mob & Arrow smooth C0-continuous motion verified (mobGap={}, arrowGap={}, mobMovingTicks={})!",
                    maxMobGap[0], maxArrowGap[0], mobMovingTicks[0]);

            // =========================================================================
            // TEST 2: REWIND — MOB WALK ANIMATION + TNT EXPLOSION NO RE-EXPLOSION
            // =========================================================================
            AtomicInteger zombieIdRef = new AtomicInteger(-1);
            BlockPos tntPos = pad.above(0);
            BlockPos underTntPos = pad.below(1);

            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                level.setBlock(underTntPos, Blocks.STONE.defaultBlockState(), 3);
                level.setBlock(tntPos, Blocks.TNT.defaultBlockState(), 3);

                Vec3 center = Vec3.atCenterOf(pad.above(1));
                ChronoField rwField = ChronoFieldManager.get(level)
                        .createSphereField("gt_rewind", center, 9.0, TimeMode.DILATION, 1.0, true);
                rwField.setExemptionMode(ExemptionMode.ALL_PLAYERS);
                ChronoFieldManager.get(level).markDirtyAndSync(rwField);

                var zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
                zombie.setPos(pad.getX() - 3.0, pad.getY(), pad.getZ() + 2.0);
                level.addFreshEntity(zombie);
                zombieIdRef.set(zombie.getId());
            });

            for (int i = 0; i < 25; i++) {
                sp.getServer().runOnServer(server -> {
                    Entity z = server.overworld().getEntity(zombieIdRef.get());
                    if (z != null) {
                        z.setDeltaMovement(0.18, z.getDeltaMovement().y, 0.0);
                    }
                });
                context.waitTick();
            }

            // Ignite TNT with redstone pulse!
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                level.setBlock(tntPos.east(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
                level.setBlock(tntPos.east(), Blocks.AIR.defaultBlockState(), 3);
            });

            context.waitTicks(95);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                assertTrue(level.getBlockState(underTntPos).isAir(), "TNT should have blown crater in stone floor");
                ChronoField f = ChronoFieldManager.get(level).getField("gt_rewind");
                f.startRewind(100, -2.0);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });

            float[] maxObservedWalkSpeed = {0.0f};
            // A zombie the TNT spared stood still afterwards: its walk is only reached near the end of the rewind
            for (int t = 0; t < 64; t++) {
                context.waitTick();
                context.runOnClient(client -> {
                    Entity cz = client.level.getEntity(zombieIdRef.get());
                    if (cz instanceof LivingEntity living) {
                        float spd = living.walkAnimation.speed();
                        if (spd > maxObservedWalkSpeed[0]) {
                            maxObservedWalkSpeed[0] = spd;
                        }
                    }
                });
                if (t == 15) {
                    context.takeScreenshot("chronofield_02_rewind_active");
                }
            }
            assertTrue(maxObservedWalkSpeed[0] > 0.05f,
                    "Zombie walkAnimation did NOT play on client during Rewind! maxSpeed=" + maxObservedWalkSpeed[0]);
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 2A: Mob walk animation active during Rewind (maxSpeed={})!", maxObservedWalkSpeed[0]);

            context.waitTicks(120);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                assertTrue(level.getBlockState(tntPos).is(Blocks.TNT),
                        "TNT block must be restored intact and unlit! actual=" + level.getBlockState(tntPos));
                assertTrue(level.getBlockState(underTntPos).is(Blocks.STONE),
                        "Stone crater must be fully restored! actual=" + level.getBlockState(underTntPos));
                List<PrimedTnt> burningTnts = level.getEntitiesOfClass(PrimedTnt.class,
                        ChronoFieldManager.get(level).getField("gt_rewind").getBoundingBox().inflate(5.0));
                assertTrue(burningTnts.isEmpty(),
                        "Found leftover burning PrimedTnt after Rewind! count=" + burningTnts.size());
                ChronoFieldManager.get(level).removeField("gt_rewind");
                level.setBlock(tntPos, Blocks.AIR.defaultBlockState(), 3);
                Entity z = level.getEntity(zombieIdRef.get());
                if (z != null) z.discard();
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 2B: TNT restored unlit with ZERO re-explosion!");

            // =========================================================================
            // TEST 2C: REWIND KILLED MOB RESURRECTION (LivingEntity.dead MUST CLEAR!)
            // =========================================================================
            AtomicReference<UUID> sheepUuidRef = new AtomicReference<>();
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Vec3 center = Vec3.atCenterOf(pad.above(1));
                var sheep = EntityTypes.SHEEP.create(level, EntitySpawnReason.COMMAND);
                sheep.setPos(center.x, pad.getY(), center.z);
                level.addFreshEntity(sheep);
                sheepUuidRef.set(sheep.getUUID());

                ChronoField rwMob = ChronoFieldManager.get(level)
                        .createSphereField("gt_rewind_mob", center, 7.0, TimeMode.DILATION, 1.0, true);
                rwMob.setExemptionMode(ExemptionMode.ALL_PLAYERS);
                ChronoFieldManager.get(level).markDirtyAndSync(rwMob);
            });
            context.waitTicks(15);
            // Kill the sheep, wait 5 ticks (mid-death animation where dead=true, deathTime=5!), then Rewind!
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Entity s = level.getEntity(sheepUuidRef.get());
                assertTrue(s instanceof LivingEntity, "Sheep must exist before kill");
                s.kill(level);
            });
            context.waitTicks(5);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoField f = ChronoFieldManager.get(level).getField("gt_rewind_mob");
                f.startRewind(15, -1.0);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });
            // Wait for Rewind to finish (15t) + 35 more ticks (> 20t tickDeath threshold) to prove it doesn't re-die!
            context.waitTicks(50);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Entity s = level.getEntity(sheepUuidRef.get());
                assertTrue(s instanceof LivingEntity living && living.isAlive() && !living.isDeadOrDying() && living.getHealth() > 0.0f,
                        "Rewound sheep must be resurrected alive and NOT re-die after Rewind! sheep=" + s);
                ChronoFieldManager.get(level).removeField("gt_rewind_mob");
                s.discard();
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 2C: Killed mob resurrected cleanly without re-dying!");

            // =========================================================================
            // TEST 2D: REWOUND ARROWS DESPAWN AT ORIGIN (BOTH OUTSIDE & INSIDE SHOTS!)
            // =========================================================================
            AtomicReference<UUID> outsideArrowUuid = new AtomicReference<>();
            AtomicReference<UUID> insideArrowUuid = new AtomicReference<>();
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Vec3 center = Vec3.atCenterOf(pad.above(2));
                ChronoField arrowField = ChronoFieldManager.get(level)
                        .createSphereField("gt_arrow_rw", center, 6.0, TimeMode.DILATION, 0.25, true);
                arrowField.setExemptionMode(ExemptionMode.ALL_PLAYERS);
                arrowField.setVisibility(FieldVisibility.HIDDEN);
                ChronoFieldManager.get(level).markDirtyAndSync(arrowField);
            });
            // Let field build 10 ticks of prior history & verify HIDDEN visibility synced to client
            context.waitTicks(10);
            context.runOnClient(client -> {
                var cf = ClientFieldCache.getField("gt_arrow_rw");
                assertTrue(cf != null && cf.visibility == FieldVisibility.HIDDEN,
                        "FieldVisibility.HIDDEN must sync to ClientFieldCache!");
            });
            // Shoot Arrow #1 from OUTSIDE the sphere flying INTO it (tickCount > 3 on entry!),
            // and Arrow #2 from INSIDE the sphere!
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Vec3 center = Vec3.atCenterOf(pad.above(2));
                Arrow outArrow = EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND);
                outArrow.setPos(center.x - 10.0, center.y + 0.5, center.z);
                outArrow.setDeltaMovement(0.9, 0.15, 0.0);
                level.addFreshEntity(outArrow);
                outsideArrowUuid.set(outArrow.getUUID());

                Arrow inArrow = EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND);
                inArrow.setPos(center.x - 2.0, center.y + 0.5, center.z);
                inArrow.setDeltaMovement(0.8, 0.1, 0.0);
                level.addFreshEntity(inArrow);
                insideArrowUuid.set(inArrow.getUUID());
            });
            context.waitTicks(25);
            // Trigger full Rewind past when arrows were fired/entered
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoField f = ChronoFieldManager.get(level).getField("gt_arrow_rw");
                f.startRewind(40, -1.0);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });
            context.waitTicks(45);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Entity a1 = level.getEntity(outsideArrowUuid.get());
                Entity a2 = level.getEntity(insideArrowUuid.get());
                assertTrue(a1 == null, "Outside-fired arrow must despawn when rewound past entry! found=" + a1);
                assertTrue(a2 == null, "Inside-fired arrow must despawn when rewound past origin! found=" + a2);
                ChronoFieldManager.get(level).removeField("gt_arrow_rw");
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 2D: Rewound arrows cleanly despawned at origin (zero floating arrows) & HIDDEN visibility synced!");

            // =========================================================================
            // TEST 3: STASIS -> REWIND -> NORMAL (NO STUCK NoGravity!)
            // =========================================================================
            AtomicReference<UUID> srArrowUuid = new AtomicReference<>();
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Vec3 center = Vec3.atCenterOf(pad.above(3));
                // Spawn arrow FIRST so it exists before field creation, then create field around it
                Arrow arrow = EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND);
                arrow.setPos(center.x - 2.0, center.y, center.z);
                arrow.setDeltaMovement(0.25, 0.1, 0.0);
                level.addFreshEntity(arrow);
                srArrowUuid.set(arrow.getUUID());

                ChronoField f = ChronoFieldManager.get(level)
                        .createSphereField("gt_sr", center, 7.0, TimeMode.DILATION, 1.0, true);
                f.setExemptionMode(ExemptionMode.ALL_PLAYERS);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });
            context.waitTicks(6);
            // Switch to Stasis
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoField f = ChronoFieldManager.get(level).getField("gt_sr");
                f.setMode(TimeMode.STASIS);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });
            context.waitTicks(5);
            // Switch directly from Stasis -> Rewind (6 ticks back, keeping arrow alive inside history)
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoField f = ChronoFieldManager.get(level).getField("gt_sr");
                f.startRewind(6, -1.0);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });
            context.waitTicks(12);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Entity a = level.getEntity(srArrowUuid.get());
                assertTrue(a != null, "Arrow should exist after Stasis->Rewind->Normal");
                assertTrue(!a.isNoGravity(), "Arrow stayed stuck with NoGravity=true after Stasis->Rewind->Normal!");
                ChronoFieldManager.get(level).removeField("gt_sr");
                a.discard();
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 3: Stasis->Rewind->Normal cleanly restored gravity!");

            // =========================================================================
            // TEST 4: CHRONO ANCHOR BLOCK + GUI SCREEN + CAPACITOR + LOOP ECHO PHANTOM
            // =========================================================================
            BlockPos anchorPos = pad.above(0);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
                level.setBlock(anchorPos.below(), ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
                level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
                if (level.getBlockEntity(anchorPos) instanceof ChronoAnchorBlockEntity anchor) {
                    anchor.initializeField(level, player);
                    ChronoField field = anchor.getOrCreateField(level);
                    player.teleportTo(anchorPos.getX() + 2.0, anchorPos.getY() + 1.0, anchorPos.getZ() + 0.5);
                    field.setMode(TimeMode.LOOP);
                    field.getLoopRecorder().setMaxLayers(2, level);
                    field.getLoopRecorder().startRecording(level, field, 20);
                    ChronoFieldManager.get(level).markDirtyAndSync(field);
                }
            });
            context.waitTicks(23);
            // Overdub Layer 2 while Layer 1 is PLAYING!
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
                if (level.getBlockEntity(anchorPos) instanceof ChronoAnchorBlockEntity anchor) {
                    ChronoField field = anchor.getOrCreateField(level);
                    player.teleportTo(anchorPos.getX() - 2.0, anchorPos.getY() + 1.0, anchorPos.getZ() + 0.5);
                    field.getLoopRecorder().startRecording(level, field, 20);
                    ChronoFieldManager.get(level).markDirtyAndSync(field);
                }
            });
            context.waitTicks(23);
            // Step back so camera can see the Anchor + both EchoPhantoms clearly
            sp.getServer().runOnServer(server -> {
                ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
                player.teleportTo(anchorPos.getX() + 0.5, anchorPos.getY() + 1.5, anchorPos.getZ() - 7.0);
            });
            context.runOnClient(client -> {
                if (client.player != null) {
                    client.player.setYRot(0.0f);
                    client.player.setXRot(10.0f);
                }
            });
            context.waitTicks(6);
            context.runOnClient(client -> {
                boolean foundLayer1 = false;
                boolean foundLayer2 = false;
                for (Entity e : client.level.entitiesForRendering()) {
                    if (e instanceof EchoPhantomEntity echo) {
                        if (echo.getLayerIndex() == 1) foundLayer1 = true;
                        if (echo.getLayerIndex() == 2) foundLayer2 = true;
                    }
                }
                assertTrue(foundLayer1 && foundLayer2,
                        "Multi-Echo Loop must render BOTH Echo #1 and Echo #2 on client! l1=" + foundLayer1 + " l2=" + foundLayer2);
                assertTrue(!ClientFieldCache.getFields().isEmpty(), "ClientFieldCache must have synced anchor field!");
            });
            context.takeScreenshot("chronofield_03_loop_echo_and_hud");
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 4A: Multi-Echo Loop (2 EchoPhantoms) spawned and rendered on client!");

            // Open ChronoAnchorScreen on client, verify it pauses game & defers edits until Done!
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
                if (level.getBlockEntity(anchorPos) instanceof ChronoAnchorBlockEntity anchor) {
                    anchor.openScreenFor(player);
                }
            });
            context.waitForScreen(ChronoAnchorScreen.class);
            context.waitTicks(2);
            context.runOnClient(client -> {
                ChronoAnchorScreen scr = ChronoAnchorScreen.getActiveInstanceForTest();
                assertTrue(scr != null, "ChronoAnchorScreen must be open");
                assertTrue(scr.isPauseScreen(), "ChronoAnchorScreen must declare isPauseScreen=true!");
                assertTrue(client.isPaused(), "Singleplayer game must be PAUSED while Anchor GUI is open!");
                // Modify draft radius inside GUI WITHOUT clicking Done yet!
                scr.setDraftRadiusForTest(11.0);
            });
            context.takeScreenshot("chronofield_04_anchor_screen");
            // Verify server field still has original radius (6.0) while GUI is open (not applied yet!)
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                if (level.getBlockEntity(anchorPos) instanceof ChronoAnchorBlockEntity anchor) {
                    ChronoField f = anchor.getOrCreateField(level);
                    assertTrue(Math.abs(f.getRadius() - 6.0) < 0.01,
                            "Anchor edits must NOT be applied before clicking Done! radius=" + f.getRadius());
                }
            });
            // Now click Done -> closes GUI & applies radius=11.0!
            context.runOnClient(client -> {
                ChronoAnchorScreen scr = ChronoAnchorScreen.getActiveInstanceForTest();
                if (scr != null) {
                    scr.commitAndClose();
                }
            });
            context.waitTicks(3);
            context.runOnClient(client ->
                    assertTrue(!client.isPaused(), "Game must unpause after closing Anchor GUI!"));
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                if (level.getBlockEntity(anchorPos) instanceof ChronoAnchorBlockEntity anchor) {
                    ChronoField f = anchor.getOrCreateField(level);
                    assertTrue(Math.abs(f.getRadius() - 11.0) < 0.01,
                            "Anchor edits MUST be applied after clicking Done! radius=" + f.getRadius());
                }
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 4B: Anchor GUI pauses game & defers changes until Done!");

            // =========================================================================
            // TEST 5: THROWABLE CHRONO ORB — TEMPORARY STASIS FIELD + AUTO-EXPIRE
            // =========================================================================
            AtomicReference<String> orbFieldIdRef = new AtomicReference<>();
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
                // Clean up anchor so only the Chrono Orb field is active
                level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
                ChronoOrbEntity orb = new ChronoOrbEntity(
                        level, pad.getX() + 0.5, pad.getY() + 1.5, pad.getZ() + 0.5,
                        new ItemStack(ModRegistry.CHRONO_ORB_ITEM), com.chronofield.item.ChronoOrbItem.OrbMode.STASIS
                );
                orb.setOwner(player);
                orb.setDeltaMovement(0.0, -0.8, 0.0);
                level.addFreshEntity(orb);
            });
            context.waitTicks(8);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoField tempField = null;
                for (ChronoField f : ChronoFieldManager.get(level).getAllFields()) {
                    if (f.isTemporary()) {
                        tempField = f;
                        break;
                    }
                }
                assertTrue(tempField != null, "Chrono Orb impact must spawn a temporary ChronoField!");
                assertTrue(tempField.getMode() == TimeMode.STASIS, "Stasis Chrono Orb must create a STASIS field!");
                assertTrue(tempField.getCausalityRecorder().recordedTickCount() == 0,
                        "Temporary Chrono Orb field must NOT waste RAM recording causality history!");
                orbFieldIdRef.set(tempField.getId());
                // Shorten remaining lifetime to 5 ticks so we can verify auto-expiry quickly
                tempField.setTemporaryTicksRemaining(5);
            });
            context.waitTicks(8);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                assertTrue(ChronoFieldManager.get(level).getField(orbFieldIdRef.get()) == null,
                        "Temporary Chrono Orb field must auto-expire cleanly!");
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 5: Throwable Chrono Orb spawned zero-overhead temporary Stasis field & auto-expired!");

            // =========================================================================
            // TEST 6: AUTO-REWIND ON EXPLOSION (OPTIONAL SELF-HEALING FIELD!)
            // =========================================================================
            BlockPos autoTntPos = pad.above(0);
            BlockPos autoFloorPos = pad.below(1);
            BlockPos blastProofAnchorPos = autoTntPos.west();
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                level.setBlock(autoFloorPos, Blocks.STONE.defaultBlockState(), 3);
                level.setBlock(autoTntPos, Blocks.TNT.defaultBlockState(), 3);
                level.setBlock(blastProofAnchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
                if (level.getBlockEntity(blastProofAnchorPos) instanceof ChronoAnchorBlockEntity anchorBe) {
                    ChronoField anchorField = anchorBe.getOrCreateField(level);
                    if (anchorField != null) {
                        anchorField.setActive(false);
                        ChronoFieldManager.get(level).markDirtyAndSync(anchorField);
                    }
                }

                Vec3 center = Vec3.atCenterOf(pad.above(1));
                ChronoField autoField = ChronoFieldManager.get(level)
                        .createSphereField("gt_auto_boom", center, 8.0, TimeMode.DILATION, 1.0, true);
                autoField.setExemptionMode(ExemptionMode.ALL_PLAYERS);
                autoField.setAutoRewindOnExplosion(true);
                autoField.setRewindSpeed(-2.0);
                ChronoFieldManager.get(level).markDirtyAndSync(autoField);
            });
            context.waitTicks(20);
            // Ignite TNT with redstone pulse!
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                level.setBlock(autoTntPos.east(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
                level.setBlock(autoTntPos.east(), Blocks.AIR.defaultBlockState(), 3);
            });
            // Wait 95 ticks for TNT explosion (80t fuse + 15t)
            context.waitTicks(95);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                assertTrue(level.getBlockState(autoFloorPos).isAir(), "TNT must blow crater before Auto-Rewind fires");
                assertTrue(level.getBlockState(blastProofAnchorPos).is(ModRegistry.CHRONO_ANCHOR_BLOCK),
                        "ChronoAnchor must survive point-blank TNT explosion!");
                ChronoField f = ChronoFieldManager.get(level).getField("gt_auto_boom");
                assertTrue(f.hasPendingAutoRewind(), "Auto-Rewind countdown must be armed after explosion!");
            });
            // Wait 120 ticks for 40t countdown + 2x rewind (~70t) + settle — NO manual trigger!
            context.waitTicks(120);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                assertTrue(level.getBlockState(autoTntPos).is(Blocks.TNT),
                        "Auto-Rewind must restore TNT block unlit! actual=" + level.getBlockState(autoTntPos));
                assertTrue(level.getBlockState(autoFloorPos).is(Blocks.STONE),
                        "Auto-Rewind must automatically heal stone crater! actual=" + level.getBlockState(autoFloorPos));
                assertTrue(level.getBlockState(blastProofAnchorPos).is(ModRegistry.CHRONO_ANCHOR_BLOCK),
                        "ChronoAnchor must still be intact after Auto-Rewind!");
                List<PrimedTnt> leftover = level.getEntitiesOfClass(PrimedTnt.class,
                        ChronoFieldManager.get(level).getField("gt_auto_boom").getBoundingBox().inflate(4.0));
                assertTrue(leftover.isEmpty(), "Auto-Rewind must leave zero PrimedTnt behind!");
                ChronoFieldManager.get(level).removeField("gt_auto_boom");
                level.setBlock(autoTntPos, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(blastProofAnchorPos, Blocks.AIR.defaultBlockState(), 3);
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 6: Auto-Rewind on Explosion healed TNT crater automatically!");

            // =========================================================================
            // TEST 7: SYNCHRONIZED ANCHOR CHAIN (A -> B -> C + CYCLE SAFETY + UNLINK)
            // =========================================================================
            BlockPos chainBlockA = pad.offset(-4, 0, 0);
            BlockPos chainBlockC = pad.offset(4, 0, 0);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoFieldManager mgr = ChronoFieldManager.get(level);
                level.setBlock(chainBlockA, Blocks.GOLD_BLOCK.defaultBlockState(), 3);
                level.setBlock(chainBlockC, Blocks.DIAMOND_BLOCK.defaultBlockState(), 3);

                ChronoField fa = mgr.createSphereField("gt_chain_a", Vec3.atCenterOf(chainBlockA), 3.0, TimeMode.DILATION, 1.0, true);
                ChronoField fb = mgr.createSphereField("gt_chain_b", Vec3.atCenterOf(pad), 3.0, TimeMode.DILATION, 1.0, true);
                ChronoField fc = mgr.createSphereField("gt_chain_c", Vec3.atCenterOf(chainBlockC), 3.0, TimeMode.DILATION, 1.0, true);
                fb.setLinkedRedstoneFieldId("gt_chain_a");
                fc.setLinkedRedstoneFieldId("gt_chain_b");
                mgr.markDirtyAndSync(fa);
                mgr.markDirtyAndSync(fb);
                mgr.markDirtyAndSync(fc);
            });
            context.waitTicks(8);
            // Break both blocks in A and C, wait 5 ticks, verify Stasis chain propagation, then Rewind chain propagation!
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoFieldManager mgr = ChronoFieldManager.get(level);
                ChronoField fb = mgr.getField("gt_chain_b");
                ChronoField fc = mgr.getField("gt_chain_c");
                assertTrue(Math.abs(fb.getEffectiveTimeScale() - 1.0) < 0.01 && Math.abs(fc.getEffectiveTimeScale() - 1.0) < 0.01,
                        "Linked followers must NOT get pinned to 0.05x when master is not in Analog Redstone mode!");
                level.setBlock(chainBlockA, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(chainBlockC, Blocks.AIR.defaultBlockState(), 3);
            });
            context.waitTicks(5);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoFieldManager mgr = ChronoFieldManager.get(level);
                ChronoField fa = mgr.getField("gt_chain_a");
                // Test Mode/Stasis propagation across A -> B -> C
                fa.setMode(TimeMode.STASIS);
                mgr.markDirtyAndSync(fa);
                mgr.propagateChainModeAndStatus(fa);
                assertTrue(mgr.getField("gt_chain_b").getMode() == TimeMode.STASIS
                                && mgr.getField("gt_chain_c").getMode() == TimeMode.STASIS,
                        "STASIS must propagate across the entire synchronized Anchor Chain A -> B -> C!");

                // Test synchronized Rewind propagation across A -> B -> C
                fa.startRewind(20, -1.0);
                mgr.markDirtyAndSync(fa);
                int chained = mgr.propagateChainRewind(fa, 20, -1.0);
                assertTrue(chained == 2, "Synchronized Rewind must trigger on both B and C! chained=" + chained);
            });
            context.waitTicks(25);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ChronoFieldManager mgr = ChronoFieldManager.get(level);
                assertTrue(level.getBlockState(chainBlockA).is(Blocks.GOLD_BLOCK),
                        "Chain master A must restore its Gold Block!");
                assertTrue(level.getBlockState(chainBlockC).is(Blocks.DIAMOND_BLOCK),
                        "Transitive chain follower C must simultaneously restore its Diamond Block!");

                // Verify cycle safety (A -> B -> C -> A must never infinite-loop)
                mgr.getField("gt_chain_a").setLinkedRedstoneFieldId("gt_chain_c");
                List<ChronoField> followers = mgr.collectChainFollowers("gt_chain_a");
                assertTrue(followers.size() == 2, "Cycle-safe BFS must return exactly 2 followers! size=" + followers.size());

                // Verify removing B automatically clears C's dangling link
                mgr.removeField("gt_chain_b");
                assertTrue(mgr.getField("gt_chain_c").getLinkedRedstoneFieldId() == null,
                        "Removing middle Anchor B must clear C's dangling link!");
                mgr.removeField("gt_chain_a");
                mgr.removeField("gt_chain_c");
                level.setBlock(chainBlockA, Blocks.AIR.defaultBlockState(), 3);
                level.setBlock(chainBlockC, Blocks.AIR.defaultBlockState(), 3);
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 7: Synchronized Anchor Chain (A->B->C Stasis/Rewind/CycleSafety/Cleanup) verified!");

            // =========================================================================
            // TEST 8: KINETIC STORAGE (PROJECTILES ONLY!) + AREA REDIRECT
            // =========================================================================
            AtomicReference<UUID> kinArrow1Ref = new AtomicReference<>();
            AtomicReference<UUID> kinArrow2Ref = new AtomicReference<>();
            AtomicReference<UUID> kinZombieRef = new AtomicReference<>();
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Vec3 center = Vec3.atCenterOf(pad.above(2));
                ChronoField stasis = ChronoFieldManager.get(level)
                        .createSphereField("gt_kinetic", center, 6.0, TimeMode.STASIS, 0.0, true);
                stasis.setExemptionMode(ExemptionMode.ALL_PLAYERS);
                ChronoFieldManager.get(level).markDirtyAndSync(stasis);

                Arrow a1 = EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND);
                a1.setPos(center.x - 1.5, center.y, center.z - 1.0);
                a1.setDeltaMovement(0.0, 0.0, 0.6);
                level.addFreshEntity(a1);
                kinArrow1Ref.set(a1.getUUID());

                Arrow a2 = EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND);
                a2.setPos(center.x - 1.5, center.y, center.z + 1.0);
                a2.setDeltaMovement(0.0, 0.0, -0.6);
                level.addFreshEntity(a2);
                kinArrow2Ref.set(a2.getUUID());

                var z = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
                z.setPos(center.x, pad.getY(), center.z);
                level.addFreshEntity(z);
                kinZombieRef.set(z.getUUID());
            });
            context.waitTicks(3);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
                PhaseShiftPhysics physics = ChronoFieldManager.get(level).getPhaseShiftPhysics();
                Arrow a1 = (Arrow) level.getEntity(kinArrow1Ref.get());
                Arrow a2 = (Arrow) level.getEntity(kinArrow2Ref.get());
                Entity z = level.getEntity(kinZombieRef.get());
                assertTrue(a1 != null && a2 != null && z != null, "Kinetic test entities must exist");
                assertTrue(!physics.isMomentumSubject(z), "Mobs must NEVER be kinetic momentum subjects!");

                // Punch-charge Arrow #1 three times toward +X
                Vec3 aimTarget = Vec3.atCenterOf(pad.above(2)).add(16.0, 0.0, 0.0);
                for (int hit = 1; hit <= 3; hit++) {
                    int charges = physics.chargeFrozenProjectile(level, a1, aimTarget.subtract(a1.position()), player);
                    assertTrue(charges == hit, "Expected kinetic charge " + hit + " got " + charges);
                }
                Vec3 v1 = physics.getStoredVelocity(a1.getUUID());
                assertTrue(v1 != null && v1.length() > 1.8 && v1.x > 1.5,
                        "Charged arrow must store boosted velocity toward aim! v1=" + v1);

                // Area-redirect Arrow #2 toward the same aimTarget
                physics.redirectFrozenEntity(a2, aimTarget.subtract(a2.position()), 1.15);
                Vec3 v2 = physics.getStoredVelocity(a2.getUUID());
                assertTrue(v2 != null && v2.x > 0.4,
                        "Area-redirected arrow #2 must aim toward +X target! v2=" + v2);

                // Release Stasis -> unleash charged & redirected projectiles!
                ChronoField f = ChronoFieldManager.get(level).getField("gt_kinetic");
                f.setMode(TimeMode.DILATION);
                f.setConfiguredTimeScale(1.0);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
            });
            context.waitTicks(8);
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Entity a1 = level.getEntity(kinArrow1Ref.get());
                Entity a2 = level.getEntity(kinArrow2Ref.get());
                Entity z = level.getEntity(kinZombieRef.get());
                double startX = pad.getX() + 0.5 - 1.5;
                assertTrue(a1 != null && (a1.getX() - startX) > 6.0,
                        "Kinetically charged arrow must blast far forward on release! dx=" + (a1 != null ? a1.getX() - startX : -1));
                assertTrue(a2 != null && (a2.getX() - startX) > 2.0,
                        "Redirected arrow #2 must fly toward +X target! dx=" + (a2 != null ? a2.getX() - startX : -1));
                ChronoFieldManager.get(level).removeField("gt_kinetic");
                if (a1 != null) a1.discard();
                if (a2 != null) a2.discard();
                if (z != null) z.discard();
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 8: Kinetic Storage (projectiles only) & Area Redirect verified!");

            // =========================================================================
            // TEST 9: ANCHOR TARGET FILTER (WHITELIST & BLACKLIST + CLIENT SYNC)
            // =========================================================================
            AtomicReference<UUID> fltZombieRef = new AtomicReference<>();
            AtomicReference<UUID> fltSheepRef = new AtomicReference<>();
            Vec3[] fltStartPos = new Vec3[2];
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Vec3 center = Vec3.atCenterOf(pad.above(1));
                ChronoField filterField = ChronoFieldManager.get(level)
                        .createSphereField("gt_filter", center, 8.0, TimeMode.STASIS, 0.0, true);
                filterField.setExemptionMode(ExemptionMode.ALL_PLAYERS);
                filterField.setFilterMode(TargetFilterMode.WHITELIST);
                filterField.addFilteredEntityType(Identifier.parse("minecraft:zombie"));
                ChronoFieldManager.get(level).markDirtyAndSync(filterField);

                var zombie = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
                zombie.setPos(center.x - 2.0, pad.getY(), center.z - 1.5);
                level.addFreshEntity(zombie);
                fltZombieRef.set(zombie.getUUID());
                fltStartPos[0] = zombie.position();

                var sheep = EntityTypes.SHEEP.create(level, EntitySpawnReason.COMMAND);
                sheep.setPos(center.x - 2.0, pad.getY(), center.z + 1.5);
                level.addFreshEntity(sheep);
                fltSheepRef.set(sheep.getUUID());
                fltStartPos[1] = sheep.position();
            });
            context.waitTicks(2);
            context.runOnClient(client -> {
                var cf = ClientFieldCache.getField("gt_filter");
                assertTrue(cf != null && cf.filterMode == TargetFilterMode.WHITELIST
                                && cf.filteredEntityTypes.contains(Identifier.parse("minecraft:zombie")),
                        "TargetFilterMode & filtered entities must sync to ClientFieldCache!");
            });
            // Push both Zombie & Sheep in WHITELIST=[zombie] Stasis -> Zombie freezes, Sheep moves freely!
            for (int t = 0; t < 8; t++) {
                sp.getServer().runOnServer(server -> {
                    ServerLevel level = server.overworld();
                    Entity z = level.getEntity(fltZombieRef.get());
                    Entity s = level.getEntity(fltSheepRef.get());
                    if (z != null) z.setDeltaMovement(0.35, z.getDeltaMovement().y, 0.0);
                    if (s != null) s.setDeltaMovement(0.35, s.getDeltaMovement().y, 0.0);
                });
                context.waitTick();
            }
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Entity z = level.getEntity(fltZombieRef.get());
                Entity s = level.getEntity(fltSheepRef.get());
                double zMoved = z.position().distanceTo(fltStartPos[0]);
                double sMoved = s.position().distanceTo(fltStartPos[1]);
                assertTrue(zMoved < 0.15, "WHITELIST=[zombie] must freeze Zombie! moved=" + zMoved);
                assertTrue(sMoved > 1.0, "WHITELIST=[zombie] must NOT freeze Sheep! moved=" + sMoved);

                // Now switch to BLACKLIST=[zombie] -> Zombie moves freely, Sheep freezes!
                ChronoField f = ChronoFieldManager.get(level).getField("gt_filter");
                f.setFilterMode(TargetFilterMode.BLACKLIST);
                ChronoFieldManager.get(level).markDirtyAndSync(f);
                fltStartPos[0] = z.position();
                fltStartPos[1] = s.position();
            });
            for (int t = 0; t < 8; t++) {
                sp.getServer().runOnServer(server -> {
                    ServerLevel level = server.overworld();
                    Entity z = level.getEntity(fltZombieRef.get());
                    Entity s = level.getEntity(fltSheepRef.get());
                    if (z != null) z.setDeltaMovement(0.35, z.getDeltaMovement().y, 0.0);
                    if (s != null) s.setDeltaMovement(0.35, s.getDeltaMovement().y, 0.0);
                });
                context.waitTick();
            }
            sp.getServer().runOnServer(server -> {
                ServerLevel level = server.overworld();
                Entity z = level.getEntity(fltZombieRef.get());
                Entity s = level.getEntity(fltSheepRef.get());
                double zMoved = z.position().distanceTo(fltStartPos[0]);
                double sMoved = s.position().distanceTo(fltStartPos[1]);
                assertTrue(zMoved > 1.0, "BLACKLIST=[zombie] must let Zombie move freely! moved=" + zMoved);
                assertTrue(sMoved < 0.15, "BLACKLIST=[zombie] must freeze Sheep! moved=" + sMoved);

                ChronoFieldManager.get(level).removeField("gt_filter");
                z.discard();
                s.discard();
            });
            ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 9: Anchor Target Filter (WHITELIST & BLACKLIST + Client Sync) verified!");

            testPocketWatch(context, sp, pad);
            testGhostWorkers(context, sp, pad);
            testLoopCannotDuplicate(context, sp, pad);
            testDeathInsurance(context, sp, pad);
            testCombatEcho(context, sp, pad);
            persistAnchor = pad.offset(5, 0, -5);
            recordPersistentWorkers(context, sp, persistAnchor);
            save = sp.getWorldSave();

        }
        try (TestSingleplayerContext sp = save.open()) {
            testWorkersSurviveReload(context, sp, persistAnchor);
            ChronoFieldMod.LOGGER.info("[ClientGameTest] ALL END-TO-END CLIENT GAMETESTS PASSED 100%!");
        }
    }

    private static void testPocketWatch(ClientGameTestContext context, TestSingleplayerContext sp, BlockPos pad) {
        Vec3 start = new Vec3(pad.getX() + 0.5, pad.getY(), pad.getZ() - 4.5);
        Vec3 later = start.add(6.0, 0.0, 0.0);
        BlockPos mined = BlockPos.containing(start).offset(0, 0, 3);
        BlockPos kept = mined.east();
        BlockPos placed = mined.west(2);
        ItemStack watch = new ItemStack(ModRegistry.POCKET_WATCH_ITEM);
        AtomicReference<UUID> cowRef = new AtomicReference<>();
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().clearContent();
            player.setHealth(20.0f);
            player.teleportTo(start.x, start.y, start.z);
            level.setBlock(mined, Blocks.DIRT.defaultBlockState(), 3);
            level.setBlock(kept, Blocks.SAND.defaultBlockState(), 3);
            level.setBlock(placed, Blocks.AIR.defaultBlockState(), 3);
        });
        context.waitTicks(120);
        // Break two blocks, place one, walk away, get hurt
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            player.gameMode.destroyBlock(mined);
            player.gameMode.destroyBlock(kept);
            placeFromHand(player, Items.COBBLESTONE, placed);
            assertTrue(player.getMainHandItem().isEmpty(), "Placing in survival must consume the block");
            player.setItemInHand(InteractionHand.MAIN_HAND, watch);
            var cow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
            cow.setPos(later.x, later.y, later.z + 2.0);
            cow.setNoAi(true);
            level.addFreshEntity(cow);
            cowRef.set(cow.getUUID());
        });
        context.waitTicks(3);
        sp.getServer().runOnServer(server -> {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            player.teleportTo(later.x, later.y, later.z);
            player.setHealth(6.0f);
        });
        context.waitTicks(10);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            // Throw away what the sand dropped, wherever it is now: that block must then stay broken
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                if (player.getInventory().getItem(i).is(Items.SAND)) player.getInventory().setItem(i, ItemStack.EMPTY);
            }
            level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(kept).inflate(8.0),
                    e -> e.getItem().is(Items.SAND)).forEach(Entity::discard);
            watch.use(level, player, InteractionHand.MAIN_HAND);
            assertTrue(player.position().distanceTo(later) < 1.0, "Rewind must not jump straight to the past");
            assertTrue(player.getCooldowns().isOnCooldown(watch), "Watch must go on cooldown");
        });
        context.waitTicks(3);
        sp.getServer().runOnServer(server -> {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            assertTrue(PocketWatchRewinder.isRewinding(player.getUUID()), "Rewind must take several ticks");
        });
        context.waitTicks(70);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            Inventory inventory = player.getInventory();
            assertTrue(!PocketWatchRewinder.isRewinding(player.getUUID()), "Rewind must have finished");
            assertTrue(player.position().distanceTo(start) < 0.5, "Watch must restore position, at " + player.position());
            assertTrue(player.getHealth() > 19.0f, "Watch must restore health, got " + player.getHealth());
            assertTrue(level.getBlockState(mined).is(Blocks.DIRT), "Broken block must return: " + level.getBlockState(mined));
            assertTrue(level.getBlockState(placed).isAir(), "Placed block must be removed: " + level.getBlockState(placed));
            assertTrue(inventory.countItem(Items.COBBLESTONE) == 1, "Placed item must be refunded once");
            assertTrue(inventory.countItem(Items.DIRT) == 0, "Drop of the restored block must be taken back");
            assertTrue(level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(mined).inflate(8.0),
                    e -> e.getItem().is(Items.DIRT)).isEmpty(), "No dirt may be left on the ground");
            assertTrue(level.getBlockState(kept).isAir(), "Block whose drop is gone must stay broken");
            Entity cow = level.getEntity(cowRef.get());
            assertTrue(cow != null && cow.position().distanceTo(later.add(0.0, 0.0, 2.0)) < 0.5, "Mobs must be left alone");
            cow.discard();
            player.setGameMode(GameType.CREATIVE);
            inventory.clearContent();
        });
        ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 10: Pocket Watch");
    }

    private static void testGhostWorkers(ClientGameTestContext context, TestSingleplayerContext sp, BlockPos pad) {
        BlockPos anchorPos = pad.offset(5, 0, -5);
        BlockPos chestPos = anchorPos.east();
        BlockPos wheat = anchorPos.offset(-3, 0, 0);
        BlockPos stone = anchorPos.offset(-3, 0, 2);
        BlockPos placed = anchorPos.offset(-1, 0, 2);
        BlockState ripe = Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7);

        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            level.setBlock(wheat.below(), Blocks.FARMLAND.defaultBlockState(), 3);
            level.setBlock(wheat, ripe, 3);
            level.setBlock(stone, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(placed, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            ChronoAnchorBlockEntity anchor = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
            anchor.initializeField(level, player);
            ChronoField field = anchor.getOrCreateField(level);
            field.setMode(TimeMode.LOOP);
            field.getLoopRecorder().setWorkerMode(true, level);
            field.getLoopRecorder().startRecording(level, field, 20);
            ChronoFieldManager.get(level).markDirtyAndSync(field);
        });
        context.waitTicks(3);
        // The player harvests and replants, mines stone with a pickaxe and places a block
        sp.getServer().runOnServer(server -> {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            player.gameMode.destroyBlock(wheat);
            placeFromHand(player, Items.WHEAT_SEEDS, wheat);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_PICKAXE));
            player.gameMode.destroyBlock(stone);
            placeFromHand(player, Items.COBBLESTONE, placed);
            player.getInventory().clearContent();
        });
        context.waitTicks(24);
        // Reset the world and stock the depot
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            Container chest = (Container) level.getBlockEntity(chestPos);
            chest.setItem(0, new ItemStack(Items.WHEAT_SEEDS, 4));
            chest.setItem(1, new ItemStack(Items.IRON_PICKAXE));
            chest.setItem(2, new ItemStack(Items.COBBLESTONE, 1));
            level.setBlock(wheat, ripe, 3);
            level.setBlock(stone, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(placed, Blocks.AIR.defaultBlockState(), 3);
        });
        context.waitTicks(45);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            Container chest = (Container) level.getBlockEntity(chestPos);
            assertTrue(chest.countItem(Items.WHEAT) == 1, "Workers must harvest wheat exactly once, got " + chest.countItem(Items.WHEAT));
            assertTrue(level.getBlockState(wheat).is(Blocks.WHEAT) && level.getBlockState(wheat).getValue(CropBlock.AGE) < 7,
                    "Workers must replant, found " + level.getBlockState(wheat));
            assertTrue(level.getBlockState(stone).isAir(), "Workers must break stone when the chest has a pickaxe");
            assertTrue(chest.getItem(1).getDamageValue() == 1, "Pickaxe must take one point of damage");
            assertTrue(level.getBlockState(placed).is(Blocks.COBBLESTONE), "Workers must place the recorded block");
            // One cobblestone stocked, one placed, one gained from the mined stone
            assertTrue(chest.countItem(Items.COBBLESTONE) == 1, "Items must be conserved, cobblestone=" + chest.countItem(Items.COBBLESTONE));

            chest.clearContent();
            level.setBlock(stone, Blocks.STONE.defaultBlockState(), 3);
            level.setBlock(placed, Blocks.AIR.defaultBlockState(), 3);
        });
        context.waitTicks(45);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            assertTrue(level.getBlockState(stone).is(Blocks.STONE), "No pickaxe in the chest: stone must stay");
            assertTrue(level.getBlockState(placed).isAir(), "No blocks in the chest: nothing may be placed");
            String status = echoStatus(level, anchorPos);
            assertTrue(status.contains("status.chronofield.no_"), "Echo must say why it is idle, got '" + status + "'");
            level.setBlock(chestPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(wheat, ripe, 3);
        });
        context.waitTicks(45);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            assertTrue(level.getBlockState(wheat) == ripe, "Without a depot chest workers must do nothing");
            level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
        });
        ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 11: Ghost Workers");
    }

    private static void testLoopCannotDuplicate(ClientGameTestContext context, TestSingleplayerContext sp, BlockPos pad) {
        BlockPos center = pad.offset(-5, 0, -5);
        BlockPos mined = center.offset(1, 0, 0);
        BlockPos unrelated = center.offset(-1, 0, 0);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            level.setBlock(mined, Blocks.STONE.defaultBlockState(), 3);
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            ChronoField field = manager.createSphereField("gt_dupe", Vec3.atCenterOf(center), 4.0, TimeMode.LOOP, 1.0, true);
            field.getLoopRecorder().startRecording(level, field, 20);
        });
        context.waitTicks(3);
        sp.getServer().runOnServer(server ->
                server.getPlayerList().getPlayers().getFirst().gameMode.destroyBlock(mined));
        context.waitTicks(24);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            assertTrue(manager.isLoopVirtualAt(mined), "Replayed block must not drop items");
            assertTrue(!manager.isLoopVirtualAt(unrelated), "Blocks the loop does not restore must still drop");
            manager.getField("gt_dupe").getLoopRecorder().stop(level);
            assertTrue(level.getBlockState(mined).isAir(), "Stopping must return the real world, found " + level.getBlockState(mined));

            manager.getField("gt_dupe").getLoopRecorder().startPlayback(level, manager.getField("gt_dupe"));
            assertTrue(level.getBlockState(mined).is(Blocks.STONE), "Playback must show the past");
            manager.getField("gt_dupe").setActive(false);
        });
        context.waitTicks(3);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            assertTrue(level.getBlockState(mined).isAir(), "Switching the field off must return the real world");
            ChronoFieldManager.get(level).removeField("gt_dupe");
        });
        ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 12: Loop cannot duplicate items");
    }

    private static String echoStatus(ServerLevel level, BlockPos around) {
        return level.getEntitiesOfClass(EchoPhantomEntity.class, new net.minecraft.world.phys.AABB(around).inflate(12.0))
                .stream().map(e -> e.getStatus().getContents().toString()).reduce("", String::concat);
    }

    private static void testDeathInsurance(ClientGameTestContext context, TestSingleplayerContext sp, BlockPos pad) {
        Vec3 start = new Vec3(pad.getX() - 5.5, pad.getY(), pad.getZ() + 4.5);
        Vec3 later = start.add(6.0, 0.0, 0.0);
        BlockPos placed = BlockPos.containing(start).offset(0, 0, 2);
        ItemStack insurance = new ItemStack(ModRegistry.DEATH_INSURANCE_ITEM);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().clearContent();
            player.setHealth(20.0f);
            player.teleportTo(start.x, start.y, start.z);
            level.setBlock(placed, Blocks.AIR.defaultBlockState(), 3);
        });
        context.waitTicks(230);
        sp.getServer().runOnServer(server -> {
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            placeFromHand(player, Items.COBBLESTONE, placed);
            player.teleportTo(later.x, later.y, later.z);
        });
        context.waitTicks(160); // 8 seconds: out of the watch's reach, within the insurance's
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            player.getInventory().setItem(20, insurance.copy());
            assertTrue(!DeathInsuranceItem.trySave(player, level.damageSources().generic()),
                    "Insurance must do nothing unless it is held");
            player.getInventory().setItem(20, ItemStack.EMPTY);
            player.setItemInHand(InteractionHand.OFF_HAND, insurance);
            player.hurtServer(level, level.damageSources().generic(), 1000.0f);
            assertTrue(player.isAlive(), "Insurance must cancel the death");
            assertTrue(PocketWatchRewinder.isRewinding(player.getUUID()), "Insurance must start a rewind");
            assertTrue(player.getCooldowns().isOnCooldown(insurance), "Insurance must go on cooldown");
        });
        context.waitTicks(115);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            assertTrue(player.isAlive() && player.position().distanceTo(start) < 0.5,
                    "Insurance must go back 10 seconds, at " + player.position());
            assertTrue(player.getHealth() > 19.0f, "Health must be restored, got " + player.getHealth());
            assertTrue(level.getBlockState(placed).isAir(), "Block placed 8 seconds ago must be undone");
            assertTrue(player.getInventory().countItem(Items.COBBLESTONE) == 1, "Placed item must be refunded");
            player.setGameMode(GameType.CREATIVE);
            player.getInventory().clearContent();
        });
        ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 13: Death Insurance");
    }

    private static Husk spawnHusk(ServerLevel level, Vec3 pos) {
        Husk husk = (Husk) EntityTypes.HUSK.create(level, EntitySpawnReason.COMMAND);
        husk.setPos(pos.x, pos.y, pos.z);
        husk.setNoAi(true);
        level.addFreshEntity(husk);
        return husk;
    }

    private static void testCombatEcho(ClientGameTestContext context, TestSingleplayerContext sp, BlockPos pad) {
        BlockPos anchorPos = pad.offset(4, 0, 4);
        BlockPos chestPos = anchorPos.east();
        Vec3 stand = new Vec3(anchorPos.getX() - 1.5, anchorPos.getY(), anchorPos.getZ() + 0.5);
        Vec3 mobSpot = stand.add(-1.5, 0.0, 0.0);
        AtomicReference<UUID> huskRef = new AtomicReference<>();
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 3);
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            ChronoAnchorBlockEntity anchor = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
            anchor.initializeField(level, player);
            ChronoField field = anchor.getOrCreateField(level);
            field.setMode(TimeMode.LOOP);
            field.getLoopRecorder().setWorkerMode(true, level);
            player.teleportTo(stand.x, stand.y, stand.z);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SWORD));
            huskRef.set(spawnHusk(level, mobSpot).getUUID());
        });
        context.waitTicks(30);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
            field.getLoopRecorder().startRecording(level, field, 20);
        });
        context.waitTicks(3);
        sp.getServer().runOnServer(server -> server.getPlayerList().getPlayers().getFirst()
                .attack(server.overworld().getEntity(huskRef.get())));
        context.waitTicks(24);
        // No sword in the chest yet: the echo must leave a fresh husk alone and say so
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            level.getEntity(huskRef.get()).discard();
            huskRef.set(spawnHusk(level, mobSpot).getUUID());
        });
        context.waitTicks(45);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            Husk husk = (Husk) level.getEntity(huskRef.get());
            assertTrue(husk.getHealth() == husk.getMaxHealth(), "Without the sword the echo must not hit");
            String status = echoStatus(level, anchorPos);
            assertTrue(status.contains("status.chronofield.no_weapon"), "Echo must ask for the sword, got '" + status + "'");
            ((Container) level.getBlockEntity(chestPos)).setItem(0, new ItemStack(Items.IRON_SWORD));
        });
        context.waitTicks(45);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            Husk husk = (Husk) level.getEntity(huskRef.get());
            Container chest = (Container) level.getBlockEntity(chestPos);
            assertTrue(husk == null || husk.getHealth() < husk.getMaxHealth(), "Echo must hit the husk");
            assertTrue(chest.getItem(0).getDamageValue() >= 1, "The depot sword must wear out");
            if (husk != null) husk.discard();
            Husk pet = spawnHusk(level, mobSpot);
            pet.setCustomName(net.minecraft.network.chat.Component.literal("Bob"));
            huskRef.set(pet.getUUID());
        });
        context.waitTicks(45);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            Husk pet = (Husk) level.getEntity(huskRef.get());
            assertTrue(pet.getHealth() == pet.getMaxHealth(), "Named creatures must never be attacked");
            pet.discard();
            level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(chestPos, Blocks.AIR.defaultBlockState(), 3);
        });
        ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 14: Combat echo");
    }

    private static void recordPersistentWorkers(ClientGameTestContext context, TestSingleplayerContext sp, BlockPos anchorPos) {
        BlockPos placed = anchorPos.offset(-1, 0, 2);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
            level.setBlock(placed, Blocks.AIR.defaultBlockState(), 3);
            level.setBlock(anchorPos.east(), Blocks.CHEST.defaultBlockState(), 3);
            level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
            ChronoAnchorBlockEntity anchor = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
            anchor.initializeField(level, player);
            ChronoField field = anchor.getOrCreateField(level);
            field.setMode(TimeMode.LOOP);
            field.getLoopRecorder().setWorkerMode(true, level);
            player.teleportTo(anchorPos.getX() - 2.5, anchorPos.getY(), anchorPos.getZ() + 0.5);
        });
        context.waitTicks(5);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
            field.getLoopRecorder().startRecording(level, field, 20);
        });
        context.waitTicks(3);
        sp.getServer().runOnServer(server ->
                placeFromHand(server.getPlayerList().getPlayers().getFirst(), Items.OAK_PLANKS, placed));
        context.waitTicks(30);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            level.setBlock(placed, Blocks.AIR.defaultBlockState(), 3);
            ((Container) level.getBlockEntity(anchorPos.east())).setItem(0, new ItemStack(Items.OAK_PLANKS, 1));
            // Takes effect before the workers' next turn; they stay "running" but paused
            ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level).setActive(false);
        });
        context.waitTicks(3);
    }

    private static void testWorkersSurviveReload(ClientGameTestContext context, TestSingleplayerContext sp, BlockPos anchorPos) {
        BlockPos placed = anchorPos.offset(-1, 0, 2);
        context.waitTicks(30);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            ChronoField field = ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
            assertTrue(field.getLoopRecorder().isWorkerMode(), "Worker mode must survive a reload");
            assertTrue(field.getLoopRecorder().getRecordedLayerCount() == 1, "The recording must survive a reload");
            assertTrue(level.getBlockState(placed).isAir(), "Paused workers must not act");
            field.setActive(true);
        });
        context.waitTicks(45);
        sp.getServer().runOnServer(server -> {
            ServerLevel level = server.overworld();
            assertTrue(level.getBlockState(placed).is(Blocks.OAK_PLANKS),
                    "Workers must resume by themselves after a reload, found " + level.getBlockState(placed));
        });
        ChronoFieldMod.LOGGER.info("[ClientGameTest] PASS Test 15: Workers survive reload");
    }

    private static void placeFromHand(ServerPlayer player, Item item, BlockPos target) {
        ItemStack stack = new ItemStack(item);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(target.below()).add(0.0, 0.5, 0.0), Direction.UP, target.below(), false);
        stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
    }

    private static void assertTrue(boolean cond, String message) {
        if (!cond) {
            throw new AssertionError("ChronoFieldClientGameTest FAILED: " + message);
        }
    }
}
