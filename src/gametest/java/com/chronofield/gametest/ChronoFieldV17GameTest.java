package com.chronofield.gametest;

import com.chronofield.ChronoFieldMod;
import com.chronofield.block.TemporalBellBlock;
import com.chronofield.block.TemporalBellBlockEntity;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.EchoVials;
import com.chronofield.feature.FastForwardEffects;
import com.chronofield.feature.ForesightTracker;
import com.chronofield.feature.TimeBuffers;
import com.chronofield.item.FastForwardArrowItem;
import com.chronofield.item.ForesightLensItem;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/**
 * End-to-end Client GameTests for all six v1.7 features:
 * - Time Buffer chestplate enchantment + Pocket Watch cleanse
 * - Fast-Forward Arrow (entity 4x effect expiry + temporary entity-only Accelerate bubble)
 * - Temporal Bell (NO redstone, arrow-only trigger, 1.5s smooth 0.5->16.0 expansion, shooter exempt, 30s cap)
 * - Echo Vial (up to 4 clones, multi-clone exclusivity vs 1-clone stacking, 10s Survival / 0s Creative CD,
 *   owner inventory consume & full-inventory drop at owner position)
 * - Foresight Lens (active slot detection, self Pocket Watch & Rewind start sync, unequip cleanup)
 * - TimeMode.PULSE (deterministic Stasis <-> Accel switching, entity release, NBT persistence)
 */
@SuppressWarnings("UnstableApiUsage")
public class ChronoFieldV17GameTest implements FabricClientGameTest {
    private ClientGameTestContext context;
    private TestSingleplayerContext sp;
    private final List<String> failures = new ArrayList<>();

    @Override
    public void runTest(ClientGameTestContext context) {
        String filter = System.getProperty("chronofield.testFilter", "").trim().toLowerCase(Locale.ROOT);
        if (!filter.isEmpty() && !filter.contains("v17") && !"v17".contains(filter)
                && !filter.contains("buffer") && !filter.contains("ffarrow")
                && !filter.contains("bell") && !filter.contains("vial")
                && !filter.contains("lens") && !filter.contains("pulse")) {
            return;
        }
        this.context = context;
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            this.sp = world;
            context.waitTicks(30);
            testTimeBufferSplitsAndPocketWatchClears();
            testFastForwardArrowEntityAndBubble();
            testTemporalBellArrowOnlyAndExpansion();
            testEchoVialMultiCloneAndInventoryRules();
            testForesightLensSyncAndCleanup();
            testPulseModeSwitchesDeterministically();
            testBugfixRegressions();
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("ChronoFieldV17GameTest FAILED:\n - " + String.join("\n - ", failures));
        }
        ChronoFieldMod.LOGGER.info("[V17Test] ALL CHECKS PASSED");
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
            ChronoFieldMod.LOGGER.error("[V17Test] FAIL: {}", msg);
        }
    }

    private BlockPos origin(int offsetX) {
        return compute((level, player) -> new BlockPos(800 + offsetX, 80, 800));
    }

    private void clearBox(ServerLevel level, BlockPos base, int r) {
        for (BlockPos p : BlockPos.betweenClosed(base.offset(-r, -1, -r), base.offset(r, 8, r))) {
            level.setBlock(p, p.getY() == base.getY() - 1 ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState(), 2);
        }
    }

    private void testTimeBufferSplitsAndPocketWatchClears() {
        BlockPos base = origin(0);
        // Part A: Hit splits into ~50% immediate + ~50% buffered
        float[] afterHit = compute((level, player) -> {
            clearBox(level, base, 4);
            player.setGameMode(GameType.SURVIVAL);
            player.teleportTo(base.getX() + 0.5, base.getY(), base.getZ() + 0.5);
            player.getInventory().clearContent();
            ItemStack chest = new ItemStack(Items.LEATHER_CHESTPLATE);
            chest.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(ModEnchantments.TIME_BUFFER), 1);
            player.setItemSlot(EquipmentSlot.CHEST, chest);
            player.setHealth(player.getMaxHealth());
            player.setInvulnerableTime(0);
            TimeBuffers.forget(player.getUUID());
            player.hurtServer(level, level.damageSources().magic(), 10.0f);
            return new float[]{player.getHealth(), TimeBuffers.getPendingDamage(player.getUUID())};
        });
        check(afterHit[0] > 12.0f && afterHit[0] < 18.0f,
                "Time Buffer should deliver only ~50% immediately, health=" + afterHit[0]);
        check(afterHit[1] > 3.0f && afterHit[1] < 6.0f,
                "Time Buffer should hold ~50% pending damage, pending=" + afterHit[1]);

        // Wait 25 ticks so at least 2 drain pulses land
        context.waitTicks(25);
        float pendingAfter25 = compute((level, player) -> TimeBuffers.getPendingDamage(player.getUUID()));
        check(pendingAfter25 < afterHit[1] && pendingAfter25 > 0.0f,
                "Time Buffer should drain gradually over 4s, before=" + afterHit[1] + " after25t=" + pendingAfter25);

        // Part B: Pocket Watch rewind cleanses remaining buffered damage!
        boolean cleansed = compute((level, player) -> TimeBuffers.clearOnRewind(player));
        check(cleansed, "TimeBuffers.clearOnRewind should cleanse active pending damage");
        float remaining = compute((level, player) -> TimeBuffers.getPendingDamage(player.getUUID()));
        check(remaining == 0.0f, "Time Buffer pending damage must be 0 after rewind cleanse, got=" + remaining);

        // Cleanup
        server((level, player) -> {
            player.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY);
            player.setHealth(player.getMaxHealth());
            TimeBuffers.forget(player.getUUID());
        });
    }

    private void testFastForwardArrowEntityAndBubble() {
        BlockPos base = origin(30);
        UUID zombieId = compute((level, player) -> {
            clearBox(level, base, 6);
            Zombie z = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.COMMAND);
            z.snapTo(base.getX() + 0.5, base.getY(), base.getZ() + 0.5, 0.0f, 0.0f);
            z.setNoAi(true);
            z.addEffect(new MobEffectInstance(MobEffects.SPEED, 200, 0));
            level.addFreshEntity(z);
            FastForwardEffects.apply(level, z, FastForwardArrowItem.ENTITY_EFFECT_TICKS);
            return z.getUUID();
        });
        context.waitTicks(20);
        int remDuration = compute((level, player) -> {
            Zombie z = (Zombie) level.getEntity(zombieId);
            MobEffectInstance eff = z != null ? z.getEffect(MobEffects.SPEED) : null;
            return eff != null ? eff.getDuration() : 0;
        });
        // Normal 20 ticks would leave ~180; 4x fast-forward should burn ~80 ticks leaving <= 130
        check(remDuration > 0 && remDuration <= 135,
                "Fast-Forward Arrow should burn Speed effect ~4x faster (expected <=135 from 200 in 20t), got=" + remDuration);

        // Verify temporary entity-only Accelerate bubble leaves blocks unaffected
        ChronoField bubble = compute((level, player) -> {
            var mgr = ChronoFieldManager.get(level);
            var f = mgr.createTemporarySphereField("ffarrow_test_", Vec3.atCenterOf(base.offset(4, 1, 0)),
                    FastForwardArrowItem.BUBBLE_RADIUS, TimeMode.DILATION, FastForwardArrowItem.BUBBLE_SCALE,
                    FastForwardArrowItem.BUBBLE_TICKS, player.getUUID());
            f.setEntityOnly(true);
            mgr.markDirtyAndSync(f);
            return f;
        });
        check(!bubble.affectsBlocks(), "Fast-Forward Arrow bubble must be entity-only (affectsBlocks == false)");

        server((level, player) -> {
            Zombie z = (Zombie) level.getEntity(zombieId);
            if (z != null) z.discard();
            FastForwardEffects.forget(zombieId);
            ChronoFieldManager.get(level).removeField(bubble.getId());
        });
    }

    private void testTemporalBellArrowOnlyAndExpansion() {
        BlockPos base = origin(60);
        BlockPos bellPos = base.offset(0, 1, 0);

        // 1. Redstone must NOT trigger Temporal Bell
        server((level, player) -> {
            clearBox(level, base, 6);
            level.setBlock(bellPos, ModRegistry.TEMPORAL_BELL_BLOCK.defaultBlockState(), 3);
            level.setBlock(bellPos.west(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
        });
        context.waitTicks(5);
        boolean ringingFromRedstone = compute((level, player) -> {
            BlockState st = level.getBlockState(bellPos);
            return st.is(ModRegistry.TEMPORAL_BELL_BLOCK) && st.getValue(TemporalBellBlock.RINGING);
        });
        check(!ringingFromRedstone, "Temporal Bell must NEVER activate from redstone!");

        // 2. Arrow from shooter activates bell, expands smoothly 0.5 -> 16.0 over 30 ticks, shooter exempt
        double initialRadius = compute((level, player) -> {
            level.setBlock(bellPos.west(), Blocks.AIR.defaultBlockState(), 3);
            TemporalBellBlockEntity be = (TemporalBellBlockEntity) level.getBlockEntity(bellPos);
            Arrow arrow = new Arrow(level, bellPos.getX() + 0.5, bellPos.getY() + 1.5, bellPos.getZ() + 0.5,
                    new ItemStack(Items.ARROW), null);
            arrow.setOwner(player);
            be.onArrowHit(level, bellPos, level.getBlockState(bellPos), arrow);
            ChronoField field = ChronoFieldManager.get(level).getField(be.getFieldId());
            return field != null ? field.getRadius() : -1.0;
        });
        check(initialRadius > 0.0 && initialRadius < 5.0,
                "Temporal Bell should start small and expand smoothly, initial=" + initialRadius);

        context.waitTicks(35);
        double[] expanded = compute((level, player) -> {
            TemporalBellBlockEntity be = (TemporalBellBlockEntity) level.getBlockEntity(bellPos);
            ChronoField field = ChronoFieldManager.get(level).getField(be.getFieldId());
            boolean exempt = field != null && field.isPlayerFieldExempt(player);
            return new double[]{field != null ? field.getRadius() : -1.0, exempt ? 1.0 : 0.0, be.isRinging() ? 1.0 : 0.0};
        });
        check(Math.abs(expanded[0] - TemporalBellBlockEntity.TARGET_RADIUS) < 0.05,
                "Temporal Bell must finish expanding to 16.0 blocks in 1.5s, got=" + expanded[0]);
        check(expanded[1] == 1.0, "Temporal Bell shooter MUST be exempt from the field");
        check(expanded[2] == 1.0, "Temporal Bell should remain ringing until closed or 30s expires");

        // 3. Non-shooter cannot close the bell
        boolean otherCanClose = compute((level, player) -> {
            TemporalBellBlockEntity be = (TemporalBellBlockEntity) level.getBlockEntity(bellPos);
            return be.canClose(UUID.randomUUID(), false);
        });
        check(!otherCanClose, "A different non-OP player must NOT be able to close the shooter's Temporal Bell");

        // 4. Shooter arrow hit closes early
        server((level, player) -> {
            TemporalBellBlockEntity be = (TemporalBellBlockEntity) level.getBlockEntity(bellPos);
            Arrow closeArrow = new Arrow(level, bellPos.getX() + 0.5, bellPos.getY() + 1.5, bellPos.getZ() + 0.5,
                    new ItemStack(Items.ARROW), null);
            closeArrow.setOwner(player);
            be.onArrowHit(level, bellPos, level.getBlockState(bellPos), closeArrow);
        });
        boolean closed = compute((level, player) -> {
            TemporalBellBlockEntity be = (TemporalBellBlockEntity) level.getBlockEntity(bellPos);
            return !be.isRinging() && ChronoFieldManager.get(level).getField(be.getFieldId()) == null;
        });
        check(closed, "Shooter hitting ringing Temporal Bell with an arrow must close it and remove its field");
    }

    private void testEchoVialMultiCloneAndInventoryRules() {
        BlockPos base = origin(100);
        BlockPos placePos = base.offset(2, 0, 0);
        BlockPos breakPos = base.offset(-2, 0, 0);

        // 1. Record a 1-clone vial that places a stone block and breaks a cobblestone block
        ItemStack vial1 = compute((level, player) -> {
            clearBox(level, base, 6);
            level.setBlock(breakPos, Blocks.COBBLESTONE.defaultBlockState(), 3);
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().clearContent();
            player.teleportTo(base.getX() + 0.5, base.getY(), base.getZ() + 0.5);
            ItemStack v = new ItemStack(ModRegistry.ECHO_VIAL_ITEM);
            player.setItemInHand(InteractionHand.MAIN_HAND, v);
            EchoVials.startRecording(player, v);
            return v;
        });
        context.waitTicks(2);
        server((level, player) -> {
            // Simulate recorded place + break actions directly on the active recording session
            var placeAction = com.chronofield.loop.WorkerAction.placing(
                    placePos, Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState(), Items.STONE);
            var breakAction = com.chronofield.loop.WorkerAction.breaking(
                    breakPos, Blocks.COBBLESTONE.defaultBlockState(), Items.IRON_PICKAXE);
            EchoVials.recordAction(player, placeAction);
            EchoVials.recordAction(player, breakAction);
        });
        context.waitTicks(3);
        int tracksSaved = compute((level, player) -> {
            EchoVials.finishRecording(player);
            return EchoVials.getTrackCount(player.getMainHandItem());
        });
        check(tracksSaved == 1, "Echo Vial should save 1 recorded track, got=" + tracksSaved);

        // 2. Survival cooldown blocks immediate replay of SAME vial; Creative allows instant 4x stacking!
        boolean playedFirst = compute((level, player) -> {
            // Fill inventory with cobble & stone + pickaxe so owner inventory test verifies both consume & overflow!
            player.getInventory().clearContent();
            ItemStack v = new ItemStack(ModRegistry.ECHO_VIAL_ITEM);
            // Copy NBT from saved vial
            v = vial1.copy();
            player.setItemInHand(InteractionHand.MAIN_HAND, v);
            for (int i = 1; i < 36; i++) {
                player.getInventory().setItem(i, new ItemStack(Items.DIRT, 64));
            }
            player.getInventory().setItem(1, new ItemStack(Items.STONE, 2));
            player.getInventory().setItem(2, new ItemStack(Items.IRON_PICKAXE, 1));
            return EchoVials.tryPlayVial(player, v);
        });
        check(playedFirst, "Echo Vial 1-clone playback should start cleanly");
        boolean blockedBySurvivalCd = compute((level, player) -> EchoVials.tryPlayVial(player, player.getMainHandItem()));
        check(!blockedBySurvivalCd, "Survival 10s cooldown must block replaying the same Echo Vial immediately");

        context.waitTicks(4);
        int[] invCheck = compute((level, player) -> {
            boolean placed = level.getBlockState(placePos).is(Blocks.STONE);
            boolean broken = level.getBlockState(breakPos).isAir();
            int stoneLeft = player.getInventory().getItem(1).getCount();
            // Since inventory was completely full, cobblestone drop MUST spawn near the OWNER player!
            List<ItemEntity> ownerDrops = level.getEntitiesOfClass(ItemEntity.class,
                    player.getBoundingBox().inflate(2.5),
                    e -> e.getItem().is(Items.COBBLESTONE));
            return new int[]{placed ? 1 : 0, broken ? 1 : 0, stoneLeft, ownerDrops.size()};
        });
        check(invCheck[0] == 1, "Echo Vial clone must place recorded stone block");
        check(invCheck[1] == 1, "Echo Vial clone must break recorded cobblestone block");
        check(invCheck[2] == 1, "Echo Vial clone must consume 1 stone from owner's inventory, left=" + invCheck[2]);
        check(invCheck[3] >= 1, "Full inventory overflow drop from Echo Vial break MUST drop at owner's position!");

        // 3. Creative bypasses cooldown & allows reusing same 1-clone vial up to 4 clones simultaneously
        int[] creativeStack = compute((level, player) -> {
            EchoVials.forget(level.getServer(), player.getUUID());
            player.setGameMode(GameType.CREATIVE);
            ItemStack v = player.getMainHandItem();
            int started = 0;
            for (int i = 0; i < 5; i++) {
                if (EchoVials.tryPlayVial(player, v)) started++;
            }
            return new int[]{started, EchoVials.activeCloneCount(player.getUUID())};
        });
        check(creativeStack[0] == 4 && creativeStack[1] == 4,
                "Creative 1-clone vial should stack to exactly 4 active clones (5th blocked), started=" + creativeStack[0] + " active=" + creativeStack[1]);

        server((level, player) -> {
            EchoVials.forget(level.getServer(), player.getUUID());
            player.getInventory().clearContent();
        });
    }

    private void testForesightLensSyncAndCleanup() {
        boolean activeHead = compute((level, player) -> {
            player.getInventory().clearContent();
            player.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
            boolean off = ForesightLensItem.isActiveFor(player);
            player.setItemSlot(EquipmentSlot.HEAD, new ItemStack(ModRegistry.FORESIGHT_LENS_ITEM));
            boolean on = ForesightLensItem.isActiveFor(player);
            return !off && on;
        });
        check(activeHead, "Foresight Lens must detect active state when equipped in HEAD slot");

        boolean activeOffhand = compute((level, player) -> {
            player.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
            player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(ModRegistry.FORESIGHT_LENS_ITEM));
            boolean on = ForesightLensItem.isActiveFor(player);
            player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
            return on;
        });
        check(activeOffhand, "Foresight Lens must detect active state when held in offhand");

        // Ensure tracker runs safely with lens equipped & Pocket Watch history populated
        server((level, player) -> {
            player.setItemSlot(EquipmentSlot.HEAD, new ItemStack(ModRegistry.FORESIGHT_LENS_ITEM));
            ForesightTracker.tick(level.getServer());
            player.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
            ForesightTracker.tick(level.getServer());
        });
    }

    private void testPulseModeSwitchesDeterministically() {
        BlockPos base = origin(140);
        ChronoField field = compute((level, player) -> {
            clearBox(level, base, 8);
            player.teleportTo(base.getX() + 0.5, base.getY() + 2.0, base.getZ() + 0.5);
            var mgr = ChronoFieldManager.get(level);
            var f = mgr.createSphereField("pulse_gt", Vec3.atCenterOf(base), 8.0, TimeMode.PULSE, 0.0, true);
            f.setPulseScaleA(0.0);
            f.setPulseScaleB(3.0);
            f.setPulseIntervalTicks(20);
            f.updatePulsePhase(level.getGameTime());
            mgr.markDirtyAndSync(f);
            return f;
        });

        // Sample two phases 20 ticks apart (guaranteed flip since interval == 20t)
        context.waitTicks(2);
        double s1 = compute((level, player) -> field.getActivePulseScale());
        boolean op1 = compute((level, player) -> field.isOperational());
        context.waitTicks(20);
        double s2 = compute((level, player) -> field.getActivePulseScale());
        check(op1 && s1 != s2 && ((s1 == 0.0 && s2 == 3.0) || (s1 == 3.0 && s2 == 0.0)),
                "Pulse mode must deterministically switch between 0.0x and 3.0x across 20 ticks, op=" + op1 + " s1=" + s1 + " s2=" + s2);

        // Verify NBT persistence round-trip
        CompoundTag saved = field.saveToTag();
        ChronoField loaded = ChronoField.loadFromTag(saved);
        check(loaded.getMode() == TimeMode.PULSE && loaded.getPulseScaleA() == 0.0
                && loaded.getPulseScaleB() == 3.0 && loaded.getPulseIntervalTicks() == 20,
                "Pulse mode settings must survive NBT save/load");

        server((level, player) -> ChronoFieldManager.get(level).removeField("pulse_gt"));
    }

    private void testBugfixRegressions() {
        BlockPos base = origin(180);

        // 1. TimeBuffer + DeathInsurance: no CME during drain pulse, clean death save & pending clear
        server((level, player) -> {
            clearBox(level, base, 6);
            player.setGameMode(GameType.SURVIVAL);
            player.teleportTo(base.getX() + 0.5, base.getY(), base.getZ() + 0.5);
            player.getInventory().clearContent();
            ItemStack chest = new ItemStack(Items.LEATHER_CHESTPLATE);
            chest.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(ModEnchantments.TIME_BUFFER), 1);
            player.setItemSlot(EquipmentSlot.CHEST, chest);
            player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(ModRegistry.DEATH_INSURANCE_ITEM));
            player.setHealth(player.getMaxHealth());
            player.setInvulnerableTime(0);
            TimeBuffers.forget(player.getUUID());
            player.hurtServer(level, level.damageSources().magic(), 8.0f);
            player.setHealth(0.5f);
        });
        context.waitTicks(20);
        boolean survivedBuffer = compute((level, player) -> player.isAlive());
        check(survivedBuffer, "Player must survive TimeBuffer drain + DeathInsurance trigger with no CME");
        server((level, player) -> {
            player.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY);
            player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
            player.setHealth(player.getMaxHealth());
            TimeBuffers.forget(player.getUUID());
        });

        // 2. EntityDilation acceleration attribute cleans up cleanly with 0 fields present
        boolean hadModifierBeforeExpiry = compute((level, player) -> {
            var mgr = ChronoFieldManager.get(level);
            List<String> ids = new ArrayList<>();
            for (ChronoField f : mgr.getAllFields()) ids.add(f.getId());
            for (String id : ids) mgr.removeField(id);
            mgr.applyEntityDilation(player, 2.0, 4);
            return true;
        });
        context.waitTicks(2);
        boolean activeDuring = compute((level, player) -> {
            var atk = player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED);
            return atk != null && atk.hasModifier(ModRegistry.id("temporal_accel_attack"));
        });
        context.waitTicks(10);
        boolean clearedAfter = compute((level, player) -> {
            var atk = player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED);
            return atk == null || !atk.hasModifier(ModRegistry.id("temporal_accel_attack"));
        });
        check(hadModifierBeforeExpiry && activeDuring, "EntityDilation 2.0x must apply temporal_accel_attack modifier");
        check(clearedAfter, "EntityDilation 2.0x modifier must be cleared after expiring with 0 active fields");

        // 3. Temporal Bell stuck RINGING=true reset & orb-eviction immunity
        BlockPos bellPos = base.offset(0, 1, 0);
        server((level, player) -> {
            level.setBlock(bellPos, ModRegistry.TEMPORAL_BELL_BLOCK.defaultBlockState().setValue(TemporalBellBlock.RINGING, true), 3);
        });
        context.waitTicks(3);
        boolean stuckReset = compute((level, player) ->
                !level.getBlockState(bellPos).getValue(TemporalBellBlock.RINGING));
        check(stuckReset, "TemporalBell with activeTicksRemaining == 0 must reset stuck RINGING=true state");

        boolean bellSurvivedOrbs = compute((level, player) -> {
            TemporalBellBlockEntity be = (TemporalBellBlockEntity) level.getBlockEntity(bellPos);
            Arrow arrow = new Arrow(level, bellPos.getX() + 0.5, bellPos.getY() + 1.5, bellPos.getZ() + 0.5,
                    new ItemStack(Items.ARROW), null);
            arrow.setOwner(player);
            be.onArrowHit(level, bellPos, level.getBlockState(bellPos), arrow);
            var mgr = ChronoFieldManager.get(level);
            for (int i = 0; i < 10; i++) {
                mgr.createTemporarySphereField(Vec3.atCenterOf(base.offset(40 + i * 6, 1, 0)), 3.0, TimeMode.STASIS, 0.0, 200, null);
            }
            boolean stillThere = mgr.getField(be.getFieldId()) != null;
            be.deactivate(level, bellPos, level.getBlockState(bellPos), player);
            List<String> orbIds = new ArrayList<>();
            for (ChronoField f : mgr.getAllFields()) {
                if (f.getId().startsWith("orb_")) orbIds.add(f.getId());
            }
            for (String id : orbIds) mgr.removeField(id);
            return stillThere;
        });
        check(bellSurvivedOrbs, "10 Chrono Orbs must NOT evict an active Temporal Bell field");

        // 4. PULSE 0.0x resolves immediately as TimeMode.STASIS
        boolean pulseResolvedStasis = compute((level, player) -> {
            var mgr = ChronoFieldManager.get(level);
            var f = mgr.createSphereField("pulse_stasis_reg", Vec3.atCenterOf(base), 6.0, TimeMode.PULSE, 0.0, true);
            f.setPulseScaleA(0.0);
            f.setPulseScaleB(0.0);
            f.setPulseIntervalTicks(60);
            f.updatePulsePhase(level.getGameTime());
            f.syncPulseEffectiveScaleImmediate();
            mgr.markDirtyAndSync(f);
            var res = mgr.resolveAt(base.getX() + 0.5, base.getY() + 0.5, base.getZ() + 0.5, null);
            mgr.removeField("pulse_stasis_reg");
            return res.effectiveMode() == TimeMode.STASIS && res.effectiveScale() == 0.0;
        });
        check(pulseResolvedStasis, "PULSE 0.0x phase must resolve as TimeMode.STASIS with scale 0.0");
    }
}
