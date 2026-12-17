package com.chronofield.gametest;

import com.chronofield.ChronoFieldMod;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.HeldProjectiles;
import com.chronofield.feature.TimeDebts;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.registry.ModAdvancements;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import com.chronofield.watch.ParadoxTwins;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * Time Debt, marked Delay arrows, frozen water and lava, and the Paradox twin, each used the way a player
 * would: real keys where a key does it, and the client's view checked where the client predicts it.
 */
@SuppressWarnings("UnstableApiUsage")
public class ChronoFieldTimeGameTest implements FabricClientGameTest {
    /** The top of a still source block: fluids stand 8/9 of a block high. */
    private static final double SOURCE_HEIGHT = 8.0 / 9.0;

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
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            this.sp = world;
            context.waitTicks(30);
            server((level, player) -> origin = player.blockPosition().offset(-300, 0, 300));

            scenario("time debt keeps hits on a frozen creature and lands them together", this::timeDebtLands);
            scenario("time debt leaves hits outside stasis alone", this::timeDebtOutside);
            scenario("time debt keeps at most the cap", this::timeDebtCap);
            scenario("a rewind wipes time debt", this::timeDebtRewind);

            scenario("sneak and the release key mark creatures for delay arrows", this::delayMarks);
            scenario("marking with nothing in view marks nothing", this::delayMarkNothing);
            scenario("a marked arrow whose wait runs out goes at its creature", this::delayMarkTimeout);

            scenario("frozen water holds a player up on both sides", this::frozenWater);
            scenario("a swimmer in frozen water is not shut in", this::frozenWaterSwimmer);
            scenario("frozen lava can be crossed without burning", this::frozenLava);
            scenario("slowed water does not hold anyone up", this::slowWater);

            scenario("the paradox mirror calls up a twin that strikes and shoots again", this::paradoxTwin);
            scenario("a twin does not repeat what the pocket watch undid", this::paradoxTwinAfterRewind);
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("ChronoFieldTimeGameTest FAILED:\n - " + String.join("\n - ", failures));
        }
        ChronoFieldMod.LOGGER.info("[TimeTest] ALL SCENARIOS PASSED");
    }

    // ---- Framework ----

    private void scenario(String name, Scenario body) {
        if (!testFilter.isEmpty() && !name.toLowerCase(java.util.Locale.ROOT).contains(testFilter)) return;
        try {
            body.run();
            ChronoFieldMod.LOGGER.info("[TimeTest] PASS {}", name);
        } catch (Throwable t) {
            failures.add(name + ": " + t.getMessage());
            ChronoFieldMod.LOGGER.error("[TimeTest] FAIL {}", name, t);
        } finally {
            context.getInput().releaseKey(options -> options.keyShift);
            context.getInput().releaseKey(options -> options.keyJump);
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

    /** A fresh stone floor with air above; the player stands at its middle in survival, looking south. */
    private BlockPos arena() {
        int index = arenas++;
        BlockPos c = origin.offset((index % 6) * 40, 0, (index / 6) * 40);
        server((level, player) -> {
            player.setGameMode(GameType.CREATIVE);
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 14.5);
        });
        context.waitTicks(10);
        server((level, player) -> {
            for (int dx = -16; dx <= 16; dx++) {
                for (int dz = -16; dz <= 16; dz++) {
                    level.setBlock(c.offset(dx, -1, dz), Blocks.STONE.defaultBlockState(), 3);
                    for (int dy = 0; dy <= 10; dy++) {
                        level.setBlock(c.offset(dx, dy, dz), Blocks.AIR.defaultBlockState(), 3);
                    }
                }
            }
            level.getEntitiesOfClass(Entity.class, new AABB(c).inflate(18.0), e -> !(e instanceof ServerPlayer))
                    .forEach(Entity::discard);
            player.setGameMode(GameType.SURVIVAL);
            player.getInventory().clearContent();
            player.stopUsingItem();
            player.clearFire();
            player.setHealth(player.getMaxHealth());
            player.getFoodData().setFoodLevel(20);
            look(level, player, c.getX() + 0.5, c.getY(), c.getZ() + 0.5, 0.0f, 0.0f);
            player.setDeltaMovement(Vec3.ZERO);
        });
        context.waitTicks(3);
        return c;
    }

    /** Puts the player somewhere facing some way; a teleport makes the client take the rotation too. */
    private static void look(ServerLevel level, ServerPlayer player, double x, double y, double z, float yRot, float xRot) {
        player.teleportTo(level, x, y, z, java.util.Set.of(), yRot, xRot, false);
    }

    /** Turns the player, where they stand, to look at the middle of an entity. */
    private static void lookAt(ServerLevel level, ServerPlayer player, Entity target) {
        Vec3 to = target.getBoundingBox().getCenter().subtract(player.getEyePosition());
        float yRot = (float) Math.toDegrees(Math.atan2(-to.x, to.z));
        float xRot = (float) Math.toDegrees(-Math.atan2(to.y, Math.sqrt(to.x * to.x + to.z * to.z)));
        look(level, player, player.getX(), player.getY(), player.getZ(), yRot, xRot);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @SafeVarargs
    private static ItemStack enchanted(ServerLevel level, Item item, ResourceKey<Enchantment>... enchantments) {
        ItemStack stack = new ItemStack(item);
        var registry = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        for (ResourceKey<Enchantment> key : enchantments) {
            stack.enchant(registry.getOrThrow(key), 1);
        }
        return stack;
    }

    private static Cow cow(ServerLevel level, Vec3 at) {
        Cow cow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
        cow.setPos(at.x, at.y, at.z);
        cow.setNoAi(true);
        level.addFreshEntity(cow);
        return cow;
    }

    private static ChronoField field(ServerLevel level, String id, Vec3 center, double radius, TimeMode mode, double scale) {
        ChronoField field = ChronoFieldManager.get(level).createSphereField(id, center, radius, mode, scale, true);
        field.setExemptionMode(ExemptionMode.ALL_PLAYERS);
        ChronoFieldManager.get(level).markDirtyAndSync(field);
        return field;
    }

    private static void hit(ServerLevel level, ServerPlayer player, Entity victim, float damage) {
        victim.hurtServer(level, level.damageSources().playerAttack(player), damage);
    }

    private static boolean done(ServerPlayer player, String name) {
        var holder = player.level().getServer().getAdvancements().get(Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, name));
        return holder != null && player.getAdvancements().getOrStartProgress(holder).isDone();
    }

    // ---- Time Debt ----

    private void timeDebtLands() {
        BlockPos c = arena();
        AtomicReference<Cow> cow = new AtomicReference<>();
        AtomicReference<ChronoField> field = new AtomicReference<>();
        server((level, player) -> {
            cow.set(cow(level, Vec3.atBottomCenterOf(c.offset(0, 0, 3))));
            field.set(field(level, "tt_debt", Vec3.atCenterOf(c.offset(0, 0, 3)), 2.5, TimeMode.STASIS, 0.0));
        });
        context.waitTicks(3);
        server((level, player) -> {
            Cow target = cow.get();
            player.setItemInHand(InteractionHand.MAIN_HAND, enchanted(level, Items.IRON_SWORD, ModEnchantments.TIME_DEBT));
            for (int i = 0; i < 3; i++) hit(level, player, target, 2.0f);
            check(target.getHealth() == target.getMaxHealth(), "a kept hit landed at once: " + target.getHealth());
            check(TimeDebts.hitsOn(target.getUUID()) == 3, "kept " + TimeDebts.hitsOn(target.getUUID()) + " hits, expected 3");
            // Two more, so the landing earns the advancement
            for (int i = 0; i < 2; i++) hit(level, player, target, 1.0f);
        });
        context.waitTicks(10);
        server((level, player) -> {
            check(cow.get().getHealth() == cow.get().getMaxHealth(), "the debt landed while the field held time");
            field.get().setActive(false);
            ChronoFieldManager.get(level).markDirtyAndSync(field.get());
        });
        context.waitTicks(4);
        server((level, player) -> {
            Cow target = cow.get();
            check(target.getHealth() == target.getMaxHealth() - 8.0f, "the debt took " + (target.getMaxHealth() - target.getHealth())
                    + " health, expected 8");
            check(TimeDebts.hitsOn(target.getUUID()) == 0, "the debt is still kept");
            // A cow without AI keeps the push as velocity instead of walking it off
            check(target.getDeltaMovement().z > 0.3, "the landing blow did not push the cow away: " + target.getDeltaMovement());
            check(done(player, ModAdvancements.TIME_DEBT), "five landed hits did not earn the advancement");
            ChronoFieldManager.get(level).removeField("tt_debt");
        });
    }

    private void timeDebtOutside() {
        BlockPos c = arena();
        server((level, player) -> {
            Cow free = cow(level, Vec3.atBottomCenterOf(c.offset(0, 0, 3)));
            player.setItemInHand(InteractionHand.MAIN_HAND, enchanted(level, Items.IRON_SWORD, ModEnchantments.TIME_DEBT));
            hit(level, player, free, 2.0f);
            check(free.getHealth() == free.getMaxHealth() - 2.0f, "a hit outside Stasis did not land at once");
            check(TimeDebts.hitsOn(free.getUUID()) == 0, "a hit outside Stasis was kept");

            // A plain sword on a frozen creature lands at once, as before
            Cow frozen = cow(level, Vec3.atBottomCenterOf(c.offset(5, 0, 3)));
            field(level, "tt_plain", Vec3.atCenterOf(c.offset(5, 0, 3)), 2.0, TimeMode.STASIS, 0.0);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SWORD));
            hit(level, player, frozen, 2.0f);
            check(frozen.getHealth() == frozen.getMaxHealth() - 2.0f, "a plain sword's hit on a frozen cow did not land");
            check(TimeDebts.hitsOn(frozen.getUUID()) == 0, "a plain sword's hit was kept");
            ChronoFieldManager.get(level).removeField("tt_plain");
        });
    }

    private void timeDebtCap() {
        BlockPos c = arena();
        server((level, player) -> {
            // An iron golem lives through the whole debt
            var golem = EntityTypes.IRON_GOLEM.create(level, EntitySpawnReason.COMMAND);
            golem.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 4.5);
            golem.setNoAi(true);
            level.addFreshEntity(golem);
            field(level, "tt_cap", Vec3.atCenterOf(c.offset(0, 0, 4)), 3.0, TimeMode.STASIS, 0.0);
            player.setItemInHand(InteractionHand.MAIN_HAND, enchanted(level, Items.IRON_SWORD, ModEnchantments.TIME_DEBT));
            for (int i = 0; i < TimeDebts.MAX_HITS + 4; i++) hit(level, player, golem, 1.0f);
            check(TimeDebts.hitsOn(golem.getUUID()) == TimeDebts.MAX_HITS, "kept " + TimeDebts.hitsOn(golem.getUUID())
                    + " hits, expected the cap of " + TimeDebts.MAX_HITS);
            check(golem.getHealth() == golem.getMaxHealth(), "hits past the cap landed");
            ChronoFieldManager.get(level).removeField("tt_cap");
        });
        context.waitTicks(3);
    }

    private void timeDebtRewind() {
        BlockPos c = arena();
        AtomicReference<Cow> cow = new AtomicReference<>();
        server((level, player) -> {
            cow.set(cow(level, Vec3.atBottomCenterOf(c.offset(0, 0, 3))));
            field(level, "tt_rewind", Vec3.atCenterOf(c.offset(0, 0, 3)), 3.0, TimeMode.DILATION, 1.0);
        });
        // Some history to go back through
        context.waitTicks(30);
        server((level, player) -> {
            ChronoField field = ChronoFieldManager.get(level).getField("tt_rewind");
            field.setMode(TimeMode.STASIS);
            ChronoFieldManager.get(level).markDirtyAndSync(field);
        });
        context.waitTicks(3);
        server((level, player) -> {
            player.setItemInHand(InteractionHand.MAIN_HAND, enchanted(level, Items.IRON_SWORD, ModEnchantments.TIME_DEBT));
            hit(level, player, cow.get(), 3.0f);
            hit(level, player, cow.get(), 3.0f);
            check(TimeDebts.hitsOn(cow.get().getUUID()) == 2, "precondition: the hits were not kept");
            ChronoField field = ChronoFieldManager.get(level).getField("tt_rewind");
            field.startRewind(10, -1.0);
            ChronoFieldManager.get(level).markDirtyAndSync(field);
        });
        context.waitTicks(25);
        server((level, player) -> {
            check(TimeDebts.hitsOn(cow.get().getUUID()) == 0, "the rewind kept the debt");
            check(cow.get().getHealth() == cow.get().getMaxHealth(), "the rewound debt landed: " + cow.get().getHealth());
            ChronoFieldManager.get(level).removeField("tt_rewind");
        });
        context.waitTicks(3);
        server((level, player) -> check(cow.get().getHealth() == cow.get().getMaxHealth(), "the debt landed after the field went"));
    }

    // ---- Marked Delay arrows ----

    private void pressRelease(boolean sneaking) {
        if (sneaking) {
            context.getInput().holdKey(options -> options.keyShift);
            context.waitTicks(3);
        }
        context.getInput().holdKeyFor(options -> KeyMapping.get("key.chronofield.release_delayed"), 2);
        context.waitTicks(3);
        if (sneaking) {
            context.getInput().releaseKey(options -> options.keyShift);
            context.waitTicks(2);
        }
    }

    private void delayMarks() {
        BlockPos c = arena();
        List<Cow> cows = new ArrayList<>();
        List<Arrow> arrows = new ArrayList<>();
        server((level, player) -> {
            cows.add(cow(level, Vec3.atBottomCenterOf(c.offset(-6, 0, 10))));
            cows.add(cow(level, Vec3.atBottomCenterOf(c.offset(0, 0, 12))));
            cows.add(cow(level, Vec3.atBottomCenterOf(c.offset(6, 0, 10))));
            ItemStack bow = enchanted(level, Items.BOW, ModEnchantments.DELAY);
            player.setItemInHand(InteractionHand.MAIN_HAND, bow);
            // Shot up and to the side, so that no arrow could reach a cow on its own path
            for (int i = 0; i < 3; i++) {
                Arrow arrow = new Arrow(level, player, new ItemStack(Items.ARROW), bow);
                arrow.shootFromRotation(player, -50.0f, 90.0f + i * 10.0f, 0.0f, 1.0f, 0.0f);
                level.addFreshEntity(arrow);
                arrows.add(arrow);
            }
        });
        context.waitTicks(5);
        server((level, player) -> check(HeldProjectiles.count(player, HeldProjectiles.Kind.DELAYED) == 3,
                "precondition: " + HeldProjectiles.count(player, HeldProjectiles.Kind.DELAYED) + " arrows wait"));
        for (int i = 0; i < cows.size(); i++) {
            Cow target = cows.get(i);
            server((level, player) -> lookAt(level, player, target));
            context.waitTicks(3);
            pressRelease(true);
            int expected = i + 1;
            server((level, player) -> check(HeldProjectiles.markedCount(player) == expected,
                    HeldProjectiles.markedCount(player) + " arrows marked, expected " + expected));
        }
        // Every arrow is marked now: one more mark has no arrow for it
        server((level, player) -> lookAt(level, player, cows.get(1)));
        context.waitTicks(3);
        pressRelease(true);
        server((level, player) -> {
            check(HeldProjectiles.markedCount(player) == 3, "a fourth mark changed the marks");
            check(HeldProjectiles.count(player, HeldProjectiles.Kind.DELAYED) == 3, "marking let arrows go");
            for (Arrow arrow : arrows) {
                check(ChronoFieldManager.get(level).isEntityInLocalStasis(arrow.getUUID()), "a marked arrow stopped waiting");
            }
        });
        pressRelease(false);
        context.waitTicks(30);
        server((level, player) -> {
            check(HeldProjectiles.count(player, HeldProjectiles.Kind.DELAYED) == 0, "the release key left arrows waiting");
            check(HeldProjectiles.markedCount(player) == 0, "marks outlived the release");
            for (int i = 0; i < cows.size(); i++) {
                Cow target = cows.get(i);
                check(target.getHealth() < target.getMaxHealth(), "cow " + i + " was not hit by its marked arrow");
            }
            check(done(player, ModAdvancements.MARKED_VOLLEY), "three marked creatures did not earn the advancement");
            arrows.forEach(Entity::discard);
        });
    }

    private void delayMarkNothing() {
        BlockPos c = arena();
        AtomicReference<Arrow> arrow = new AtomicReference<>();
        server((level, player) -> {
            ItemStack bow = enchanted(level, Items.BOW, ModEnchantments.DELAY);
            player.setItemInHand(InteractionHand.MAIN_HAND, bow);
            Arrow a = new Arrow(level, player, new ItemStack(Items.ARROW), bow);
            a.shootFromRotation(player, 0.0f, 0.0f, 0.0f, 3.0f, 0.0f);
            level.addFreshEntity(a);
            arrow.set(a);
            // A cow behind a wall: it must not be marked through the stone
            cow(level, Vec3.atBottomCenterOf(c.offset(0, 0, 8)));
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = 0; dy <= 3; dy++) level.setBlock(c.offset(dx, dy, 5), Blocks.STONE.defaultBlockState(), 3);
            }
        });
        context.waitTicks(3);
        pressRelease(true);
        server((level, player) -> {
            check(HeldProjectiles.markedCount(player) == 0, "a cow behind a wall was marked");
            look(level, player, player.getX(), player.getY(), player.getZ(), 0.0f, -90.0f);
        });
        context.waitTicks(3);
        pressRelease(true);
        server((level, player) -> {
            check(HeldProjectiles.markedCount(player) == 0, "the empty sky was marked");
            check(ChronoFieldManager.get(level).isEntityInLocalStasis(arrow.get().getUUID()), "marking nothing let the arrow go");
            HeldProjectiles.release(player, HeldProjectiles.Kind.DELAYED);
            arrow.get().discard();
        });
    }

    private void delayMarkTimeout() {
        BlockPos c = arena();
        AtomicReference<Cow> cow = new AtomicReference<>();
        server((level, player) -> {
            cow.set(cow(level, Vec3.atBottomCenterOf(c.offset(3, 0, 9))));
            ItemStack bow = enchanted(level, Items.BOW, ModEnchantments.DELAY);
            player.setItemInHand(InteractionHand.MAIN_HAND, bow);
            Arrow arrow = new Arrow(level, player, new ItemStack(Items.ARROW), bow);
            arrow.shootFromRotation(player, -60.0f, 180.0f, 0.0f, 1.0f, 0.0f);
            level.addFreshEntity(arrow);
        });
        context.waitTicks(3);
        server((level, player) -> {
            lookAt(level, player, cow.get());
            check(HeldProjectiles.mark(player) == HeldProjectiles.MarkResult.MARKED, "the cow was not marked");
            // Skip most of the 30 seconds
            for (Arrow arrow : level.getEntitiesOfClass(Arrow.class, new AABB(c).inflate(10.0))) {
                ChronoFieldManager.get(level).applyLocalEntityStasis(arrow.getUUID(), 4);
            }
        });
        context.waitTicks(30);
        server((level, player) -> {
            check(cow.get().getHealth() < cow.get().getMaxHealth(), "the arrow flew its own way when its wait ran out");
            check(HeldProjectiles.markedCount(player) == 0, "the mark outlived the arrow's wait");
            level.getEntitiesOfClass(Arrow.class, new AABB(c).inflate(30.0)).forEach(Entity::discard);
        });
    }

    // ---- Frozen fluids ----

    /** A 5 x 5 pool three deep, its top layer level with the floor, walled with stone; returns its centre top block. */
    private static BlockPos pool(ServerLevel level, BlockPos c, BlockState fluid) {
        BlockPos top = c.offset(0, -1, 6);
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = -3; dy <= 0; dy++) {
                    boolean wall = Math.abs(dx) == 3 || Math.abs(dz) == 3 || dy == -3;
                    level.setBlock(top.offset(dx, dy, dz), wall ? Blocks.STONE.defaultBlockState() : fluid, 3);
                }
            }
        }
        return top;
    }

    private void frozenWater() {
        BlockPos c = arena();
        BlockPos top = compute((level, player) -> pool(level, c, Blocks.WATER.defaultBlockState()));
        double surface = top.getY() + SOURCE_HEIGHT;
        AtomicReference<ChronoField> field = new AtomicReference<>();
        server((level, player) -> field.set(field(level, "tt_water", Vec3.atCenterOf(top), 5.0, TimeMode.STASIS, 0.0)));
        context.waitTicks(3);
        server((level, player) -> look(level, player, top.getX() + 0.5, top.getY() + 2.0, top.getZ() + 0.5, 0.0f, 0.0f));
        context.waitTicks(30);
        server((level, player) -> {
            check(Math.abs(player.getY() - surface) < 0.01, "the player is at y " + player.getY() + ", not on the surface " + surface);
            check(player.onGround(), "the player does not stand on the frozen water");
            check(!player.isInWater(), "the player standing on frozen water is in it");
        });
        double clientY = context.computeOnClient(client -> client.player.getY());
        check(Math.abs(clientY - surface) < 0.01, "the client sees the player at y " + clientY + ", not on the surface");
        // Walk across it with the real key
        context.getInput().holdKeyFor(options -> options.keyUp, 10);
        context.waitTicks(3);
        server((level, player) -> {
            check(player.getZ() > top.getZ() + 1.5, "the player did not walk across: z " + player.getZ());
            check(Math.abs(player.getY() - surface) < 0.01, "walking on the frozen water sank the player to " + player.getY());
            look(level, player, top.getX() + 0.5, surface, top.getZ() + 0.5, 0.0f, 0.0f);
        });
        context.waitTicks(3);
        // Time runs again: it is water once more
        server((level, player) -> {
            field.get().setActive(false);
            ChronoFieldManager.get(level).markDirtyAndSync(field.get());
        });
        context.waitTicks(20);
        server((level, player) -> {
            check(player.isInWater(), "the player did not sink when time ran again");
            check(player.getY() < surface - 0.3, "the player still stands at " + player.getY());
            ChronoFieldManager.get(level).removeField("tt_water");
        });
    }

    private void frozenWaterSwimmer() {
        BlockPos c = arena();
        BlockPos top = compute((level, player) -> pool(level, c, Blocks.WATER.defaultBlockState()));
        server((level, player) -> {
            field(level, "tt_swim", Vec3.atCenterOf(top), 5.0, TimeMode.STASIS, 0.0);
            look(level, player, top.getX() + 0.5, top.getY() - 1.8, top.getZ() + 0.5, 0.0f, 0.0f);
        });
        context.waitTicks(5);
        server((level, player) -> {
            check(level.getBlockState(top).getCollisionShape(level, top, CollisionContext.of(player)).isEmpty(),
                    "the frozen surface is solid from below");
            Cow above = cow(level, new Vec3(top.getX() + 1.5, top.getY() + 1.5, top.getZ() + 0.5));
            check(!level.getBlockState(top).getCollisionShape(level, top, CollisionContext.of(above)).isEmpty(),
                    "the frozen surface is not solid from above");
            above.discard();
        });
        // Swim up with the real key: nothing stops the player inside
        context.getInput().holdKey(options -> options.keyJump);
        context.waitTicks(30);
        context.getInput().releaseKey(options -> options.keyJump);
        server((level, player) -> {
            check(player.getY() > top.getY() - 1.0, "the swimmer could not rise: y " + player.getY());
            check(player.getAirSupply() > 0, "the swimmer ran out of air");
            ChronoFieldManager.get(level).removeField("tt_swim");
        });
    }

    private void frozenLava() {
        BlockPos c = arena();
        BlockPos top = compute((level, player) -> pool(level, c, Blocks.LAVA.defaultBlockState()));
        double surface = top.getY() + SOURCE_HEIGHT;
        server((level, player) -> field(level, "tt_lava", Vec3.atCenterOf(top), 5.0, TimeMode.STASIS, 0.0));
        context.waitTicks(3);
        server((level, player) -> look(level, player, top.getX() + 0.5, top.getY() + 1.5, top.getZ() - 1.5, 0.0f, 0.0f));
        context.getInput().holdKeyFor(options -> options.keyUp, 15);
        context.waitTicks(20);
        server((level, player) -> {
            check(Math.abs(player.getY() - surface) < 0.01, "the player is at y " + player.getY() + ", not on the lava " + surface);
            check(!player.isInLava(), "the player is in the frozen lava");
            check(!player.isOnFire(), "the frozen lava set the player on fire");
            check(player.getHealth() == player.getMaxHealth(), "the frozen lava hurt the player: " + player.getHealth());
            // Out of the field's reach before it goes, so the lava cannot catch the player
            look(level, player, c.getX() + 0.5, c.getY(), c.getZ() - 4.5, 0.0f, 0.0f);
            ChronoFieldManager.get(level).removeField("tt_lava");
            for (BlockPos p : BlockPos.betweenClosed(top.offset(-2, -2, -2), top.offset(2, 0, 2))) {
                level.setBlock(p, Blocks.STONE.defaultBlockState(), 3);
            }
        });
    }

    private void slowWater() {
        BlockPos c = arena();
        BlockPos top = compute((level, player) -> pool(level, c, Blocks.WATER.defaultBlockState()));
        server((level, player) -> field(level, "tt_slow", Vec3.atCenterOf(top), 5.0, TimeMode.DILATION, 0.25));
        context.waitTicks(3);
        server((level, player) -> look(level, player, top.getX() + 0.5, top.getY() + 2.0, top.getZ() + 0.5, 0.0f, 0.0f));
        context.waitTicks(30);
        server((level, player) -> {
            check(player.isInWater(), "slowed water held the player up at " + player.getY());
            ChronoFieldManager.get(level).removeField("tt_slow");
        });
    }

    // ---- Paradox twin ----

    private void paradoxTwinAfterRewind() {
        BlockPos c = arena();
        AtomicReference<Cow> cow = new AtomicReference<>();
        server((level, player) -> {
            cow.set(cow(level, Vec3.atBottomCenterOf(c.offset(0, 0, 2))));
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SWORD));
        });
        context.waitTicks(210);
        server((level, player) -> hit(level, player, cow.get(), 3.0f));
        context.waitTicks(10);
        // The pocket watch plays back the last five seconds, the hit among them
        server((level, player) -> check(com.chronofield.watch.PocketWatchRewinder.start(player)
                == com.chronofield.watch.PocketWatchRewinder.Result.STARTED, "precondition: the watch did not start"));
        // The watch takes 50 ticks to play back 100; 100 more later, the hit's old place in the history is
        // inside the twin's five seconds again, filled with what came after the rewind
        context.waitTicks(150);
        server((level, player) -> check(ParadoxTwins.summon(player) == ParadoxTwins.Result.SUMMONED, "no twin was called up"));
        context.waitTicks(ParadoxTwins.TWIN_TICKS + 5);
        server((level, player) -> {
            check(cow.get().getHealth() == cow.get().getMaxHealth() - 3.0f,
                    "the twin struck again what the watch had undone: health " + cow.get().getHealth());
            check(!ParadoxTwins.hasTwin(player.getUUID()), "the twin is still there");
        });
    }

    private void paradoxTwin() {
        BlockPos c = arena();
        AtomicReference<Cow> cow = new AtomicReference<>();
        server((level, player) -> {
            cow.set(cow(level, Vec3.atBottomCenterOf(c.offset(0, 0, 2))));
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SWORD));
        });
        // The twin needs five seconds of the player's past
        context.waitTicks(ParadoxTwins.TWIN_TICKS + 5);
        server((level, player) -> {
            hit(level, player, cow.get(), 3.0f);
            check(cow.get().getHealth() == cow.get().getMaxHealth() - 3.0f, "precondition: the hit did not land");
            // An arrow straight up, which the twin will shoot again
            Arrow arrow = new Arrow(level, player, new ItemStack(Items.ARROW), new ItemStack(Items.BOW));
            arrow.shootFromRotation(player, -90.0f, 0.0f, 0.0f, 1.5f, 0.0f);
            level.addFreshEntity(arrow);
        });
        context.waitTicks(20);
        server((level, player) -> player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModRegistry.PARADOX_MIRROR_ITEM)));
        context.waitTicks(2);
        context.getInput().holdKeyFor(options -> options.keyUse, 1);
        context.waitTicks(2);
        AtomicReference<EchoPhantomEntity> twin = new AtomicReference<>();
        server((level, player) -> {
            check(ParadoxTwins.hasTwin(player.getUUID()), "the mirror called up no twin");
            List<EchoPhantomEntity> twins = level.getEntitiesOfClass(EchoPhantomEntity.class, new AABB(c).inflate(20.0),
                    EchoPhantomEntity::isParadoxTwin);
            check(twins.size() == 1, "found " + twins.size() + " twins");
            twin.set(twins.getFirst());
            check(!twin.get().shouldBeSaved(), "a twin would be saved with the chunk");
            check(player.getCooldowns().isOnCooldown(player.getMainHandItem()), "the mirror has no cooldown in survival");
            check(ParadoxTwins.summon(player) == ParadoxTwins.Result.ALREADY_ACTIVE, "a second twin was called up");
            check(cow.get().getHealth() == cow.get().getMaxHealth() - 3.0f, "the twin struck at once");
        });
        // The hit was about 22 ticks before the mirror: the twin strikes about 78 ticks in
        context.waitTicks(ParadoxTwins.TWIN_TICKS - 22 + 6);
        server((level, player) -> {
            check(cow.get().getHealth() == cow.get().getMaxHealth() - 6.0f, "the twin did not strike again: health "
                    + cow.get().getHealth());
            List<AbstractArrow> twinArrows = level.getEntitiesOfClass(AbstractArrow.class, new AABB(c).inflate(40.0, 80.0, 40.0),
                    a -> a.entityTags().contains(ParadoxTwins.TWIN_ARROW_TAG));
            check(twinArrows.size() == 1, "the twin shot " + twinArrows.size() + " arrows, expected 1");
            check(twinArrows.getFirst().pickup == AbstractArrow.Pickup.CREATIVE_ONLY, "the twin's arrow can be picked up");
            check(twinArrows.getFirst().getOwner() == player, "the twin's arrow is not the player's");
            check(done(player, ModAdvancements.PARADOX_TWIN), "the twin's strike did not earn the advancement");
        });
        context.waitTicks(30);
        server((level, player) -> {
            check(!ParadoxTwins.hasTwin(player.getUUID()), "the twin outlived its five seconds");
            check(twin.get().isRemoved(), "the twin's body is still there");
            level.getEntitiesOfClass(AbstractArrow.class, new AABB(c).inflate(40.0, 80.0, 40.0)).forEach(Entity::discard);
        });
    }
}
