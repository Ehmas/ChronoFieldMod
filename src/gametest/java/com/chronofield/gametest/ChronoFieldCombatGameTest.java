package com.chronofield.gametest;

import com.chronofield.ChronoFieldMod;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.core.TimeMode;
import com.chronofield.entity.ChronophageEntity;
import com.chronofield.feature.HeldProjectiles;
import com.chronofield.feature.ParadoxEchoes;
import com.chronofield.feature.RewindMarks;
import com.chronofield.feature.TemporalRiftSpawner;
import com.chronofield.registry.ModAdvancements;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

/**
 * Frozen explosions, Chrono Guard, Delay, Paradox, the Projectile Redirector and the Rewind Arrow,
 * each used the way a player would.
 */
@SuppressWarnings("UnstableApiUsage")
public class ChronoFieldCombatGameTest implements FabricClientGameTest {
    /** Bolts that struck within two blocks of {@link #lightningTarget}: thunder strikes elsewhere on its own. */
    private static final AtomicInteger LIGHTNING = new AtomicInteger();
    private static volatile Vec3 lightningTarget = Vec3.ZERO;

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
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof LightningBolt && entity.position().distanceTo(lightningTarget) < 2.0) {
                LIGHTNING.incrementAndGet();
            }
        });
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            this.sp = world;
            context.waitTicks(30);
            server((level, player) -> origin = player.blockPosition().offset(200, 0, -200));

            scenario("an explosion inside stasis waits for the field", this::explosionInsideWaits);
            scenario("an explosion next to stasis leaves the field's part for later", this::explosionAtEdge);
            scenario("held explosions per field are capped", this::explosionCap);

            scenario("chrono guard catches an arrow and throws it where the player looks", this::guardCatchesAndThrows);
            scenario("a plain shield catches nothing", this::plainShield);
            scenario("a caught arrow drops when its time runs out", this::guardTimeout);

            scenario("delay arrows wait for the release key", this::delayKey);
            scenario("delay arrows go on their own after the wait", this::delayTimeout);
            scenario("delay keeps at most the cap per player", this::delayCap);

            scenario("paradox hits a second time", this::paradoxEcho);
            scenario("paradox echoes a mace smash", this::paradoxSmash);
            scenario("paradox calls channeling lightning again", this::paradoxLightning);

            scenario("redirector turns an arrow to its facing", this::redirector);
            scenario("redirector is solid to players and open to arrows", this::redirectorCollision);
            scenario("redirector chains, vertical exits, blocked front, and ping-pong cap", this::redirectorStress);

            scenario("rewind arrow rewinds a cow step by step back to the hit", this::rewindArrow);
            scenario("rewind arrow rewinds a survival player step by step back to the hit", this::rewindArrowPlayer);

            scenario("a chronophage comes to survival players only", this::chronophageSurvivalOnly);
            scenario("a chronophage eats the anchor's flux", this::chronophageEatsFlux);

            scenario("advancements load, and the guide book crafts with its pages", this::advancementsAndGuide);
        }
        if (!failures.isEmpty()) {
            throw new AssertionError("ChronoFieldCombatGameTest FAILED:\n - " + String.join("\n - ", failures));
        }
        ChronoFieldMod.LOGGER.info("[CombatTest] ALL SCENARIOS PASSED");
    }

    // ---- Framework ----

    private void scenario(String name, Scenario body) {
        if (!testFilter.isEmpty() && !name.toLowerCase(java.util.Locale.ROOT).contains(testFilter)) return;
        try {
            body.run();
            ChronoFieldMod.LOGGER.info("[CombatTest] PASS {}", name);
        } catch (Throwable t) {
            failures.add(name + ": " + t.getMessage());
            ChronoFieldMod.LOGGER.error("[CombatTest] FAIL {}", name, t);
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
            player.setHealth(player.getMaxHealth());
            player.getFoodData().setFoodLevel(20);
            player.teleportTo(level, c.getX() + 0.5, c.getY(), c.getZ() + 0.5, java.util.Set.of(), 0.0f, 0.0f, false);
            player.setDeltaMovement(Vec3.ZERO);
        });
        context.waitTicks(3);
        return c;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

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

    private static Arrow arrow(ServerLevel level, Vec3 at, Vec3 velocity) {
        Arrow arrow = new Arrow(level, at.x, at.y, at.z, new ItemStack(Items.ARROW), null);
        arrow.setDeltaMovement(velocity);
        level.addFreshEntity(arrow);
        return arrow;
    }

    private static int count(ServerLevel level, List<BlockPos> blocks) {
        int n = 0;
        for (BlockPos p : blocks) {
            if (!level.getBlockState(p).isAir()) n++;
        }
        return n;
    }

    private static ChronoField stasis(ServerLevel level, String id, Vec3 center, double radius) {
        return ChronoFieldManager.get(level).createSphereField(id, center, radius, TimeMode.STASIS, 0.0, true);
    }

    private static void stop(ServerLevel level, ChronoField field) {
        field.setActive(false);
        ChronoFieldManager.get(level).markDirtyAndSync(field);
    }

    // ---- Frozen explosions ----

    private void explosionInsideWaits() {
        BlockPos c = arena();
        List<BlockPos> blocks = new ArrayList<>();
        AtomicReference<ChronoField> field = new AtomicReference<>();
        server((level, player) -> {
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 12.5);
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos p = c.offset(dx, 0, dz);
                    level.setBlock(p, Blocks.DIRT.defaultBlockState(), 3);
                    blocks.add(p);
                }
            }
            field.set(stasis(level, "ct_inside", Vec3.atCenterOf(c), 5.0));
            level.explode(null, c.getX() + 0.5, c.getY() + 1.0, c.getZ() + 0.5, 3.0f, Level.ExplosionInteraction.TNT);
            check(count(level, blocks) == blocks.size(), "the explosion broke blocks inside Stasis");
            check(ChronoFieldManager.get(level).getFrozenExplosions().heldCount() == 1, "the explosion was not held");
        });
        context.waitTicks(20);
        server((level, player) -> {
            check(count(level, blocks) == blocks.size(), "the held explosion went off while the field held time");
            stop(level, field.get());
        });
        context.waitTicks(3);
        server((level, player) -> {
            check(count(level, blocks) < blocks.size() - 5, "the explosion did not resume: " + count(level, blocks));
            check(ChronoFieldManager.get(level).getFrozenExplosions().heldCount() == 0, "the explosion is still held");
            ChronoFieldManager.get(level).removeField("ct_inside");
        });
    }

    private void explosionAtEdge() {
        BlockPos c = arena();
        List<BlockPos> inside = new ArrayList<>();
        List<BlockPos> outside = new ArrayList<>();
        AtomicReference<ChronoField> field = new AtomicReference<>();
        AtomicReference<Cow> cow = new AtomicReference<>();
        BlockPos blast = c.offset(-5, 0, 0);
        server((level, player) -> {
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 12.5);
            ChronoField f = stasis(level, "ct_edge", Vec3.atCenterOf(c), 3.0);
            field.set(f);
            for (int dx = -9; dx <= 2; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos p = c.offset(dx, 0, dz);
                    level.setBlock(p, Blocks.DIRT.defaultBlockState(), 3);
                    (f.contains(p) ? inside : outside).add(p);
                }
            }
            cow.set(cow(level, Vec3.atBottomCenterOf(c.above())));
        });
        context.waitTicks(2);
        int[] outsideLeft = new int[1];
        server((level, player) -> {
            float health = cow.get().getHealth();
            level.explode(null, blast.getX() + 0.5, blast.getY() + 1.2, blast.getZ() + 0.5, 4.0f, Level.ExplosionInteraction.TNT);
            check(count(level, inside) == inside.size(), "blocks inside Stasis broke");
            outsideLeft[0] = count(level, outside);
            check(outsideLeft[0] < outside.size(), "precondition: the explosion broke nothing outside");
            check(cow.get().getHealth() == health, "the frozen cow was hurt at once");
            check(ChronoFieldManager.get(level).getFrozenExplosions().heldCount() == 1, "the field's part was not held");
        });
        context.waitTicks(10);
        server((level, player) -> stop(level, field.get()));
        context.waitTicks(3);
        server((level, player) -> {
            check(count(level, inside) < inside.size(), "the field's part never went off");
            check(count(level, outside) == outsideLeft[0], "the resumed part broke blocks outside the field again");
            check(cow.get().getHealth() < cow.get().getMaxHealth(), "the cow was not hurt when time ran again");
            check(ChronoFieldManager.get(level).getFrozenExplosions().heldCount() == 0, "still held");
            ChronoFieldManager.get(level).removeField("ct_edge");
        });
    }

    private void explosionCap() {
        BlockPos c = arena();
        server((level, player) -> {
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 12.5);
            stasis(level, "ct_cap", Vec3.atCenterOf(c.above(3)), 3.0);
            for (int i = 0; i < 100; i++) {
                level.explode(null, c.getX() + 0.5, c.getY() + 3.5, c.getZ() + 0.5, 1.0f, Level.ExplosionInteraction.NONE);
            }
            int held = ChronoFieldManager.get(level).getFrozenExplosions().heldCount();
            check(held == 64, "held " + held + " explosions, expected the cap of 64");
            ChronoFieldManager.get(level).removeField("ct_cap");
        });
        context.waitTicks(3);
        server((level, player) -> check(ChronoFieldManager.get(level).getFrozenExplosions().heldCount() == 0,
                "a removed field kept its explosions"));
    }

    // ---- Chrono Guard ----

    /** Raises the shield in the main hand with a real right-click, then shoots an arrow at the player. */
    private Arrow raiseShieldAndShoot(BlockPos c, ItemStack shield) {
        server((level, player) -> player.setItemInHand(InteractionHand.MAIN_HAND, shield));
        context.waitTicks(2);
        context.getInput().holdKey(options -> options.keyUse);
        context.waitTicks(10);
        Arrow arrow = compute((level, player) -> {
            check(player.isBlocking(), "precondition: the player is not blocking");
            return arrow(level, new Vec3(c.getX() + 0.5, c.getY() + 1.4, c.getZ() + 6.5), new Vec3(0, 0, -1.5));
        });
        context.waitTicks(8);
        return arrow;
    }

    private void lowerShield() {
        context.getInput().releaseKey(options -> options.keyUse);
        context.waitTicks(2);
    }

    private void guardCatchesAndThrows() {
        BlockPos c = arena();
        ItemStack shield = compute((level, player) -> enchanted(level, Items.SHIELD, ModEnchantments.CHRONO_GUARD));
        Arrow arrow = raiseShieldAndShoot(c, shield);
        server((level, player) -> {
            ChronoFieldManager manager = ChronoFieldManager.get(level);
            check(arrow.isAlive(), "the caught arrow is gone");
            check(manager.isEntityInLocalStasis(arrow.getUUID()), "the arrow is not frozen");
            check(HeldProjectiles.count(player, HeldProjectiles.Kind.CAUGHT) == 1, "the player holds no arrow");
            check(player.getHealth() == player.getMaxHealth(), "the arrow hurt the player");
            check(arrow.position().distanceTo(player.getEyePosition()) < 2.0, "the arrow is not in front of the player");
            // Turn west; a teleport makes the client take the new rotation too
            player.teleportTo(level, player.getX(), player.getY(), player.getZ(), java.util.Set.of(), 90.0f, 0.0f, false);
        });
        context.waitTicks(3);
        server((level, player) -> {
            Vec3 aim = ChronoFieldManager.get(level).getPhaseShiftPhysics().getStoredVelocity(arrow.getUUID());
            check(aim.normalize().x < -0.5, "the arrow did not turn west with the player: " + aim);
        });
        // Lower the shield and raise it again: that throws
        lowerShield();
        context.getInput().holdKeyFor(options -> options.keyUse, 2);
        context.waitTicks(2);
        server((level, player) -> {
            check(!ChronoFieldManager.get(level).isEntityInLocalStasis(arrow.getUUID()), "the arrow was not thrown");
            check(arrow.getDeltaMovement().x < -0.5, "the arrow does not fly west: " + arrow.getDeltaMovement());
            check(arrow.getOwner() == player, "the thrown arrow is not the player's");
            check(HeldProjectiles.count(player, HeldProjectiles.Kind.CAUGHT) == 0, "the player still holds arrows");
        });
        lowerShield();
    }

    private void plainShield() {
        BlockPos c = arena();
        Arrow arrow = raiseShieldAndShoot(c, new ItemStack(Items.SHIELD));
        server((level, player) -> {
            check(!ChronoFieldManager.get(level).isEntityInLocalStasis(arrow.getUUID()), "a plain shield froze the arrow");
            check(HeldProjectiles.count(player, HeldProjectiles.Kind.CAUGHT) == 0, "a plain shield caught an arrow");
        });
        lowerShield();
    }

    private void guardTimeout() {
        BlockPos c = arena();
        ItemStack shield = compute((level, player) -> enchanted(level, Items.SHIELD, ModEnchantments.CHRONO_GUARD));
        Arrow arrow = raiseShieldAndShoot(c, shield);
        server((level, player) -> {
            check(ChronoFieldManager.get(level).isEntityInLocalStasis(arrow.getUUID()), "precondition: not caught");
            // Skip most of the 30 seconds
            ChronoFieldManager.get(level).applyLocalEntityStasis(arrow.getUUID(), 4);
        });
        lowerShield();
        context.waitTicks(6);
        server((level, player) -> {
            check(!ChronoFieldManager.get(level).isEntityInLocalStasis(arrow.getUUID()), "the arrow is still frozen");
            Vec3 v = arrow.getDeltaMovement();
            check(Math.abs(v.x) < 0.1 && Math.abs(v.z) < 0.1, "the arrow flew off instead of dropping: " + v);
        });
    }

    // ---- Delay ----

    private Arrow shootDelayed(ServerLevel level, ServerPlayer player, ItemStack bow) {
        player.setItemInHand(InteractionHand.MAIN_HAND, bow);
        Arrow arrow = new Arrow(level, player, new ItemStack(Items.ARROW), bow);
        arrow.shootFromRotation(player, player.getXRot(), player.getYRot(), 0.0f, 3.0f, 0.0f);
        level.addFreshEntity(arrow);
        return arrow;
    }

    private void delayKey() {
        BlockPos c = arena();
        AtomicReference<Arrow> arrow = new AtomicReference<>();
        server((level, player) -> {
            arrow.set(shootDelayed(level, player, enchanted(level, Items.BOW, ModEnchantments.DELAY)));
        });
        context.waitTicks(10);
        double[] z = new double[1];
        server((level, player) -> {
            check(ChronoFieldManager.get(level).isEntityInLocalStasis(arrow.get().getUUID()), "the arrow did not wait");
            check(HeldProjectiles.count(player, HeldProjectiles.Kind.DELAYED) == 1, "the arrow is not the player's");
            z[0] = arrow.get().getZ();
        });
        context.waitTicks(10);
        server((level, player) -> check(Math.abs(arrow.get().getZ() - z[0]) < 0.01, "the waiting arrow moved"));
        context.getInput().holdKeyFor(options -> KeyMapping.get("key.chronofield.release_delayed"), 2);
        context.waitTicks(4);
        server((level, player) -> {
            check(!ChronoFieldManager.get(level).isEntityInLocalStasis(arrow.get().getUUID()), "the key did not release it");
            check(arrow.get().getZ() > z[0] + 1.0, "the released arrow did not fly south");
            check(HeldProjectiles.count(player, HeldProjectiles.Kind.DELAYED) == 0, "the player still holds arrows");
        });
    }

    private void delayTimeout() {
        BlockPos c = arena();
        AtomicReference<Arrow> arrow = new AtomicReference<>();
        server((level, player) -> {
            arrow.set(shootDelayed(level, player, enchanted(level, Items.CROSSBOW, ModEnchantments.DELAY)));
            ChronoFieldManager.get(level).applyLocalEntityStasis(arrow.get().getUUID(), 4);
        });
        context.waitTicks(8);
        server((level, player) -> {
            check(!ChronoFieldManager.get(level).isEntityInLocalStasis(arrow.get().getUUID()), "the arrow is still waiting");
            check(arrow.get().getDeltaMovement().z > 1.0, "the arrow did not go on its own way: " + arrow.get().getDeltaMovement());
        });
    }

    private void delayCap() {
        arena();
        server((level, player) -> {
            ItemStack bow = enchanted(level, Items.BOW, ModEnchantments.DELAY);
            List<Arrow> arrows = new ArrayList<>();
            for (int i = 0; i < HeldProjectiles.MAX_PER_KIND + 3; i++) arrows.add(shootDelayed(level, player, bow));
            check(HeldProjectiles.count(player, HeldProjectiles.Kind.DELAYED) == HeldProjectiles.MAX_PER_KIND,
                    "held " + HeldProjectiles.count(player, HeldProjectiles.Kind.DELAYED));
            check(!ChronoFieldManager.get(level).isEntityInLocalStasis(arrows.getFirst().getUUID()), "the oldest arrow still waits");
            check(ChronoFieldManager.get(level).isEntityInLocalStasis(arrows.getLast().getUUID()), "the newest arrow does not wait");
            HeldProjectiles.release(player, HeldProjectiles.Kind.DELAYED);
            arrows.forEach(Entity::discard);
        });
    }

    // ---- Paradox ----

    private void paradoxEcho() {
        BlockPos c = arena();
        AtomicReference<Cow> echoed = new AtomicReference<>();
        AtomicReference<Cow> plain = new AtomicReference<>();
        server((level, player) -> {
            echoed.set(cow(level, Vec3.atBottomCenterOf(c.offset(2, 0, 2))));
            plain.set(cow(level, Vec3.atBottomCenterOf(c.offset(-2, 0, 2))));
            player.setItemInHand(InteractionHand.MAIN_HAND, enchanted(level, Items.IRON_SWORD, ModEnchantments.PARADOX));
            echoed.get().hurtServer(level, level.damageSources().playerAttack(player), 3.0f);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SWORD));
            plain.get().hurtServer(level, level.damageSources().playerAttack(player), 3.0f);
            check(echoed.get().getHealth() == 7.0f && plain.get().getHealth() == 7.0f, "precondition: the hits did not land");
        });
        context.waitTicks(ParadoxEchoes.ECHO_DELAY_TICKS + 4);
        server((level, player) -> {
            check(echoed.get().getHealth() == 4.0f, "the paradox cow has " + echoed.get().getHealth() + " health, expected 4");
            check(plain.get().getHealth() == 7.0f, "a plain sword echoed");
        });
    }

    private void paradoxSmash() {
        BlockPos c = arena();
        AtomicReference<Cow> victim = new AtomicReference<>();
        AtomicReference<Cow> bystander = new AtomicReference<>();
        server((level, player) -> {
            victim.set(cow(level, Vec3.atBottomCenterOf(c.offset(0, 0, 3))));
            bystander.set(cow(level, Vec3.atBottomCenterOf(c.offset(2, 0, 3))));
            player.setItemInHand(InteractionHand.MAIN_HAND, enchanted(level, Items.MACE, ModEnchantments.PARADOX));
            victim.get().hurtServer(level, level.damageSources().mace(player), 2.0f);
        });
        context.waitTicks(ParadoxEchoes.ECHO_DELAY_TICKS - 2);
        float before = compute((level, player) -> {
            check(bystander.get().getDeltaMovement().x == 0.0, "precondition: the bystander was pushed by the first hit");
            return victim.get().getHealth();
        });
        context.waitTicks(6);
        server((level, player) -> {
            check(victim.get().getHealth() < before, "the smash did not echo its damage");
            // A cow without AI keeps the push as velocity instead of walking it off
            check(bystander.get().getDeltaMovement().x > 0.3, "the echo did not shake the bystander away: "
                    + bystander.get().getDeltaMovement());
        });
    }

    private void paradoxLightning() {
        BlockPos c = arena();
        // Thunder fades in over about a hundred ticks
        server((level, player) -> level.getServer().setWeatherParameters(0, 6000, true, true));
        context.waitTicks(110);
        server((level, player) -> {
            check(level.isThundering(), "precondition: no thunder");
            // An iron golem lives through the trident and both bolts
            IronGolem golem = EntityTypes.IRON_GOLEM.create(level, EntitySpawnReason.COMMAND);
            golem.setPos(c.getX() + 0.5, c.getY(), c.getZ() + 4.5);
            golem.setNoAi(true);
            level.addFreshEntity(golem);
            check(level.canSeeSky(golem.blockPosition()), "precondition: the golem cannot see the sky");
            lightningTarget = Vec3.atBottomCenterOf(golem.blockPosition());
            LIGHTNING.set(0);
            ItemStack trident = enchanted(level, Items.TRIDENT, ModEnchantments.PARADOX, Enchantments.CHANNELING);
            ThrownTrident thrown = new ThrownTrident(level, player, trident);
            thrown.setPos(c.getX() + 0.5, c.getY() + 1.0, c.getZ() + 1.5);
            thrown.setDeltaMovement(0, 0, 1.5);
            level.addFreshEntity(thrown);
        });
        context.waitTicks(6);
        int first = LIGHTNING.get();
        context.waitTicks(ParadoxEchoes.ECHO_DELAY_TICKS + 4);
        server((level, player) -> {
            level.getServer().setWeatherParameters(6000, 0, false, false);
            check(first == 1, "precondition: channeling called " + first + " bolts");
            check(LIGHTNING.get() == 2, "the echo called " + (LIGHTNING.get() - first) + " bolts, expected 1");
        });
    }

    // ---- Projectile Redirector ----

    private void redirector() {
        BlockPos c = arena();
        BlockPos at = c.offset(0, 1, 0);
        AtomicReference<Arrow> arrow = new AtomicReference<>();
        server((level, player) -> {
            player.teleportTo(c.getX() + 6.5, c.getY(), c.getZ() - 8.5);
            level.setBlock(at, ModRegistry.PROJECTILE_REDIRECTOR_BLOCK.defaultBlockState()
                    .setValue(com.chronofield.block.ProjectileRedirectorBlock.FACING, Direction.EAST), 3);
            Arrow a = arrow(level, new Vec3(at.getX() + 0.5, at.getY() + 0.5, at.getZ() - 4.5), new Vec3(0, 0, 2.4));
            arrow.set(a);
        });
        context.waitTicks(3 + com.chronofield.block.ProjectileRedirectorBlock.HOLD_TICKS + 4);
        server((level, player) -> {
            Arrow a = arrow.get();
            Vec3 v = a.getDeltaMovement();
            check(!((com.chronofield.mixin.AbstractArrowAccessor) a).chronofield$isInGround(),
                    "the redirected arrow got stuck in the redirector!");
            check(v.x > 1.2 && Math.abs(v.z) < 0.05, "the arrow was not turned east: " + v);
            check(a.getX() > at.getX() + 1.0, "the arrow did not leave through the front: " + a.position());
            a.discard();
        });
    }

    private void redirectorCollision() {
        BlockPos c = arena();
        BlockPos at = c.offset(0, 1, 2);
        server((level, player) -> {
            level.setBlock(at, ModRegistry.PROJECTILE_REDIRECTOR_BLOCK.defaultBlockState(), 3);
            Arrow a = arrow(level, Vec3.atCenterOf(at.above(3)), Vec3.ZERO);
            check(!level.getBlockState(at).getCollisionShape(level, at, CollisionContext.of(player)).isEmpty(),
                    "a player can walk through the redirector");
            check(level.getBlockState(at).getCollisionShape(level, at, CollisionContext.of(a)).isEmpty(),
                    "an arrow cannot fly into the redirector");
            a.discard();
        });
    }

    private void redirectorStress() {
        BlockPos c = arena();
        BlockPos r1 = c.offset(0, 2, 0);
        BlockPos r2 = c.offset(3, 2, 0);
        BlockPos r3 = c.offset(3, 5, 0);
        BlockPos rDown = c.offset(-4, 4, 0);
        BlockPos rBlocked = c.offset(-8, 2, 0);
        BlockPos pA = c.offset(8, 2, 0);
        BlockPos pB = c.offset(11, 2, 0);
        AtomicReference<Arrow> chainArrow = new AtomicReference<>();
        AtomicReference<Arrow> downArrow = new AtomicReference<>();
        AtomicReference<Arrow> blockedArrow = new AtomicReference<>();
        AtomicReference<Arrow> pingPong = new AtomicReference<>();
        server((level, player) -> {
            player.teleportTo(c.getX() + 0.5, c.getY(), c.getZ() - 10.5);
            // 1. Chain: r1 (EAST) -> r2 (UP) -> r3 (SOUTH) with real gravity enabled
            level.setBlock(r1, ModRegistry.PROJECTILE_REDIRECTOR_BLOCK.defaultBlockState()
                    .setValue(com.chronofield.block.ProjectileRedirectorBlock.FACING, Direction.EAST), 3);
            level.setBlock(r2, ModRegistry.PROJECTILE_REDIRECTOR_BLOCK.defaultBlockState()
                    .setValue(com.chronofield.block.ProjectileRedirectorBlock.FACING, Direction.UP), 3);
            level.setBlock(r3, ModRegistry.PROJECTILE_REDIRECTOR_BLOCK.defaultBlockState()
                    .setValue(com.chronofield.block.ProjectileRedirectorBlock.FACING, Direction.SOUTH), 3);
            chainArrow.set(arrow(level, new Vec3(r1.getX() + 0.5, r1.getY() + 0.5, r1.getZ() - 1.5), new Vec3(0, 0, 1.8)));

            // 2. Vertical DOWN exit
            level.setBlock(rDown, ModRegistry.PROJECTILE_REDIRECTOR_BLOCK.defaultBlockState()
                    .setValue(com.chronofield.block.ProjectileRedirectorBlock.FACING, Direction.DOWN), 3);
            downArrow.set(arrow(level, new Vec3(rDown.getX() + 0.5, rDown.getY() + 0.5, rDown.getZ() - 1.2), new Vec3(0, 0, 1.5)));

            // 3. Blocked front wall: arrow must NOT clip through the stone wall at rBlocked.east()
            level.setBlock(rBlocked, ModRegistry.PROJECTILE_REDIRECTOR_BLOCK.defaultBlockState()
                    .setValue(com.chronofield.block.ProjectileRedirectorBlock.FACING, Direction.EAST), 3);
            level.setBlock(rBlocked.east(), Blocks.STONE.defaultBlockState(), 3);
            blockedArrow.set(arrow(level, new Vec3(rBlocked.getX() + 0.5, rBlocked.getY() + 0.5, rBlocked.getZ() - 1.2), new Vec3(0, 0, 1.5)));

            // 4. Facing redirectors ping-pong: must cap cleanly without hanging or crashing
            level.setBlock(pA, ModRegistry.PROJECTILE_REDIRECTOR_BLOCK.defaultBlockState()
                    .setValue(com.chronofield.block.ProjectileRedirectorBlock.FACING, Direction.EAST), 3);
            level.setBlock(pB, ModRegistry.PROJECTILE_REDIRECTOR_BLOCK.defaultBlockState()
                    .setValue(com.chronofield.block.ProjectileRedirectorBlock.FACING, Direction.WEST), 3);
            pingPong.set(arrow(level, new Vec3(pA.getX() + 0.5, pA.getY() + 0.5, pA.getZ() - 1.2), new Vec3(0, 0, 1.8)));
        });
        context.waitTicks(45);
        server((level, player) -> {
            Arrow ca = chainArrow.get();
            check(ca.getZ() > r3.getZ() + 0.9, "chained arrow did not exit r3 south: " + ca.position());
            Arrow da = downArrow.get();
            check(da.getY() < rDown.getY() - 0.5, "downward arrow did not exit below rDown: " + da.position());
            Arrow ba = blockedArrow.get();
            check(ba.getX() < rBlocked.getX() + 1.05, "blocked-front arrow clipped through wall: " + ba.position());
            check(pingPong.get() != null, "ping-pong test errored");
            ca.discard();
            da.discard();
            ba.discard();
            pingPong.get().discard();
            com.chronofield.block.ProjectileRedirectorBlock.clearTracking();
        });
    }

    // ---- Rewind Arrow ----

    private void rewindArrow() {
        BlockPos c = arena();
        AtomicReference<Cow> cow = new AtomicReference<>();
        Vec3 home = Vec3.atBottomCenterOf(c.offset(0, 0, 4));
        Vec3 mid = home.add(4.0, 0.0, 0.0);
        Vec3 far = home.add(8.0, 0.0, 3.0);
        server((level, player) -> {
            cow.set(cow(level, home));
            Arrow a = new Arrow(level, home.x, home.y + 0.8, home.z - 3.0, new ItemStack(ModRegistry.REWIND_ARROW_ITEM), null);
            a.setOwner(player);
            a.setDeltaMovement(0, 0, 1.5);
            level.addFreshEntity(a);
        });
        context.waitTicks(6);
        server((level, player) -> {
            Cow victim = cow.get();
            check(victim.getHealth() < victim.getMaxHealth(), "precondition: the arrow missed");
            check(RewindMarks.isMarked(victim.getUUID()), "the cow was not marked");
            victim.teleportTo(mid.x, mid.y, mid.z);
        });
        context.waitTicks(45);
        server((level, player) -> {
            Cow victim = cow.get();
            victim.teleportTo(far.x, far.y, far.z);
            victim.setHealth(2.0f);
        });
        // Wait until playback is squarely inside the mid segment (step-by-step, NOT instant teleport)
        context.waitTicks(RewindMarks.RECORD_TICKS - 20);
        server((level, player) -> {
            Cow victim = cow.get();
            check(RewindMarks.isRewinding(victim.getUUID()), "cow should be rewinding step by step");
            double distFromHome = victim.position().distanceTo(home);
            double distFromFar = victim.position().distanceTo(far);
            check(distFromHome > 0.5 && distFromFar > 0.5,
                    "cow teleported instantly instead of rewinding step by step: pos=" + victim.position());
        });
        context.waitTicks(RewindMarks.RECORD_TICKS / RewindMarks.PLAYBACK_SPEED + 15);
        server((level, player) -> {
            Cow victim = cow.get();
            check(victim.position().distanceTo(home) < 0.6, "the cow is not back home: " + victim.position());
            check(victim.getHealth() == victim.getMaxHealth(), "the cow's health is " + victim.getHealth());
            check(!victim.isNoGravity(), "cow kept NoGravity after rewind");
            // cow(level, home) spawns with NoAi=true, so rewind must faithfully preserve it
            check(victim.isNoAi(), "cow did not preserve original NoAi=true after rewind");
            check(!RewindMarks.isMarked(victim.getUUID()), "the mark stayed");
        });
    }

    private void rewindArrowPlayer() {
        BlockPos c = arena();
        Vec3 home = Vec3.atBottomCenterOf(c.offset(0, 0, 2));
        Vec3 mid = home.add(3.0, 0.0, 0.0);
        Vec3 far = home.add(6.0, 0.0, 2.0);
        server((level, player) -> {
            player.setGameMode(GameType.SURVIVAL);
            player.setHealth(player.getMaxHealth());
            player.teleportTo(home.x, home.y, home.z);
            Arrow a = new Arrow(level, home.x, home.y + 1.0, home.z - 2.5, new ItemStack(ModRegistry.REWIND_ARROW_ITEM), null);
            a.setDeltaMovement(0, 0, 1.8);
            level.addFreshEntity(a);
        });
        context.waitTicks(6);
        server((level, player) -> {
            check(RewindMarks.isMarked(player.getUUID()), "survival player was not marked by Rewind Arrow");
            player.teleportTo(mid.x, mid.y, mid.z);
        });
        context.waitTicks(45);
        server((level, player) -> {
            player.teleportTo(far.x, far.y, far.z);
            player.setHealth(6.0f);
        });
        context.waitTicks(RewindMarks.RECORD_TICKS - 20);
        server((level, player) -> {
            check(RewindMarks.isRewinding(player.getUUID()), "player should be rewinding step by step");
            double distFromHome = player.position().distanceTo(home);
            double distFromFar = player.position().distanceTo(far);
            check(distFromHome > 0.5 && distFromFar > 0.5,
                    "player teleported instantly instead of rewinding step by step: pos=" + player.position());
        });
        context.waitTicks(RewindMarks.RECORD_TICKS / RewindMarks.PLAYBACK_SPEED + 15);
        server((level, player) -> {
            check(player.position().distanceTo(home) < 0.8, "player not rewound back to hit spot: " + player.position());
            check(player.getHealth() > 12.0f, "player health not restored: " + player.getHealth());
            check(!player.isNoGravity(), "player kept NoGravity after rewind");
            check(!RewindMarks.isMarked(player.getUUID()), "player mark stayed");
            player.setGameMode(GameType.CREATIVE);
        });
    }

    // ---- Chronophage ----

    /** An anchor running on flux, with a full capacitor under it; returns the anchor's field. */
    private static ChronoField fluxAnchor(ServerLevel level, ServerPlayer player, BlockPos anchorPos) {
        level.setBlock(anchorPos.below(), ModRegistry.TEMPORAL_CAPACITOR_BLOCK.defaultBlockState(), 3);
        TemporalCapacitorBlockEntity capacitor = (TemporalCapacitorBlockEntity) level.getBlockEntity(anchorPos.below());
        capacitor.addFlux(capacitor.getMaxFlux());
        level.setBlock(anchorPos, ModRegistry.CHRONO_ANCHOR_BLOCK.defaultBlockState(), 3);
        ChronoAnchorBlockEntity anchor = (ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos);
        anchor.initializeField(level, player);
        ChronoField field = anchor.getOrCreateField(level);
        field.setCreativeMode(false);
        field.setMode(TimeMode.DILATION);
        field.setConfiguredTimeScale(2.0);
        return field;
    }

    private void chronophageSurvivalOnly() {
        BlockPos c = arena();
        BlockPos anchorPos = c.offset(0, 0, 6);
        server((level, player) -> fluxAnchor(level, player, anchorPos));
        context.waitTicks(4);
        server((level, player) -> {
            ChronoField field = anchorField(level, anchorPos);
            check(field != null && field.isOperational(), "precondition: the anchor does not run");
            player.setGameMode(GameType.CREATIVE);
            check(TemporalRiftSpawner.evaluateForecast(level, field, 0).reason() == TemporalRiftSpawner.REASON_NO_SURVIVAL_PLAYER,
                    "a creative player must not trigger a Rift");
            player.setGameMode(GameType.SURVIVAL);
            field.setCreativeMode(true);
            check(TemporalRiftSpawner.riftChance(field) == 0.0, "a creative-mode field must have 0 rift chance");
            check(TemporalRiftSpawner.evaluateForecast(level, field, 0).reason() == TemporalRiftSpawner.REASON_SAFE_FIELD,
                    "a creative-mode field must report REASON_SAFE_FIELD");
            field.setCreativeMode(false);
            ChronoField rift = TemporalRiftSpawner.openRift(level, field.getCenter(), 5.0, 400, field);
            var mobs = level.getEntitiesOfClass(ChronophageEntity.class, rift.getBoundingBox().inflate(6.0),
                    m -> rift.getId().equals(m.getBoundFieldId()));
            check(!mobs.isEmpty(), "no chronophage came from the rift");
            ChronophageEntity mob = mobs.getFirst();
            check(anchorPos.equals(mob.getAnchor()), "the chronophage does not know its anchor");
            check(mob.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES), "fields can hold the chronophage");
            check(field.getRewindsSinceChronophage() == 0, "the rewind count was not reset when the rift opened");
            field.startRewind(20, 1.0);
            check(field.getRewindsSinceChronophage() == 1, "a rewind was not counted");
            check(TemporalRiftSpawner.computeRiftChance(true, 1) > TemporalRiftSpawner.computeRiftChance(true, 0),
                    "rewinds do not raise the rift chance");
            ChronoFieldManager.get(level).removeField(rift.getId());
            mob.discard();
            level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
        });
    }

    private void chronophageEatsFlux() {
        BlockPos c = arena();
        BlockPos anchorPos = c.offset(0, 0, 6);
        server((level, player) -> fluxAnchor(level, player, anchorPos));
        context.waitTicks(4);
        double[] spent = new double[2];
        String[] riftId = new String[1];
        spent[0] = compute((level, player) -> flux(level, anchorPos));
        context.waitTicks(40);
        server((level, player) -> {
            spent[0] -= flux(level, anchorPos);
            ChronoField field = anchorField(level, anchorPos);
            ChronoField rift = TemporalRiftSpawner.openRift(level, field.getCenter(), 5.0, 400, field);
            riftId[0] = rift.getId();
            var mobs = level.getEntitiesOfClass(ChronophageEntity.class, rift.getBoundingBox().inflate(6.0),
                    m -> rift.getId().equals(m.getBoundFieldId()));
            check(!mobs.isEmpty(), "precondition: no chronophage came from the rift");
            ChronophageEntity mob = mobs.getFirst();
            // A creative player is no target, so it stays at its meal
            player.setGameMode(GameType.CREATIVE);
            mob.snapTo(anchorPos.getX() + 1.5, anchorPos.getY(), anchorPos.getZ() + 0.5, 0.0f, 0.0f);
            spent[1] = flux(level, anchorPos);
        });
        context.waitTicks(40);
        server((level, player) -> {
            double passiveGen = 40.0 * ChronoFieldConfig.get().capacitorPassiveChargePerTick;
            double eaten = (spent[1] + passiveGen) - flux(level, anchorPos);
            check(eaten >= ChronophageEntity.FLUX_PER_SECOND, "the chronophage ate " + eaten + " flux in two seconds");
            if (riftId[0] != null) {
                ChronoFieldManager.get(level).removeField(riftId[0]);
            }
            level.setBlock(anchorPos, Blocks.AIR.defaultBlockState(), 3);
        });
    }

    private static ChronoField anchorField(ServerLevel level, BlockPos anchorPos) {
        return ((ChronoAnchorBlockEntity) level.getBlockEntity(anchorPos)).getOrCreateField(level);
    }

    private static double flux(ServerLevel level, BlockPos anchorPos) {
        return ((TemporalCapacitorBlockEntity) level.getBlockEntity(anchorPos.below())).getStoredFlux();
    }

    // ---- Advancements and guide ----

    private static final List<String> ADVANCEMENTS = List.of("root", "anchor", "frozen_explosion", "chronophage",
            "guard_throw", "delay_volley", "paradox", "paradox_lightning", "redirector", "rewind_arrow",
            "time_debt", "marked_volley", "paradox_twin");

    private void advancementsAndGuide() {
        server((level, player) -> {
            var server = level.getServer();
            for (String name : ADVANCEMENTS) {
                check(server.getAdvancements().get(Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, name)) != null,
                        "advancement " + name + " did not load");
            }
            // The scenarios above earned these, when they all ran
            if (testFilter.isEmpty()) {
                for (String name : List.of(ModAdvancements.FROZEN_EXPLOSION, ModAdvancements.GUARD_THROW, ModAdvancements.PARADOX,
                        ModAdvancements.PARADOX_LIGHTNING, ModAdvancements.REWIND_ARROW)) {
                    check(done(player, name), "the player did not earn " + name);
                }
            }
            player.getAdvancements().revoke(server.getAdvancements().get(
                    Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, ModAdvancements.DELAY_VOLLEY)), "done");
            ModAdvancements.award(player, ModAdvancements.DELAY_VOLLEY);
            check(done(player, ModAdvancements.DELAY_VOLLEY), "awarding from code did nothing");

            var recipe = server.getRecipeManager().byKey(ResourceKey.create(Registries.RECIPE,
                    Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "guide_book")));
            check(recipe.isPresent(), "the guide book recipe did not load");
            ItemStack book = ((CraftingRecipe) recipe.get().value()).assemble(CraftingInput.of(2, 1,
                    List.of(new ItemStack(Items.BOOK), new ItemStack(Items.AMETHYST_SHARD))));
            WrittenBookContent content = book.get(DataComponents.WRITTEN_BOOK_CONTENT);
            check(book.is(Items.WRITTEN_BOOK) && content != null && content.pages().size() == 25,
                    "the guide book is wrong: " + book + " " + content);
            for (var page : content.pages()) {
                String key = ((TranslatableContents) page.raw().getContents()).getKey();
                check(net.minecraft.locale.Language.getInstance().has(key), "no text for " + key);
            }
            check(server.getRecipeManager().byKey(ResourceKey.create(Registries.RECIPE,
                    Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "paradox_mirror"))).isPresent(),
                    "the paradox mirror recipe did not load");
            // Both are arrows around a clock and once had the same recipe
            ItemStack arrow = new ItemStack(Items.ARROW);
            ItemStack clock = new ItemStack(Items.CLOCK);
            ItemStack dust = new ItemStack(Items.REDSTONE);
            ItemStack none = ItemStack.EMPTY;
            checkCrafts(level, "rewind_arrow", none, arrow, none, arrow, clock, arrow, none, arrow, none);
            checkCrafts(level, "fast_forward_arrow", arrow, none, arrow, dust, clock, dust, arrow, none, arrow);
        });
        context.runOnClient(client -> {
            List<String> tooLong = new java.util.ArrayList<>();
            for (String language : List.of("en_us", "tr_tr")) {
                var texts = guideTexts(language);
                check(texts.size() == 25, language + " has " + texts.size() + " guide pages");
                texts.forEach((key, text) -> {
                    // What a book page can show: 14 lines of 114 pixels
                    int lines = client.font.split(net.minecraft.network.chat.Component.literal(text), 114).size();
                    if (lines > 14) tooLong.add(language + " " + key + ": " + lines + " lines");
                });
            }
            check(tooLong.isEmpty(), "guide pages that do not fit: " + tooLong);
        });
    }

    private static void checkCrafts(ServerLevel level, String item, ItemStack... grid) {
        CraftingInput input = CraftingInput.of(3, 3, List.of(grid));
        ItemStack made = level.getServer().getRecipeManager()
                .getRecipeFor(net.minecraft.world.item.crafting.RecipeType.CRAFTING, input, level)
                .map(recipe -> recipe.value().assemble(input)).orElse(ItemStack.EMPTY);
        check(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(made.getItem())
                .equals(Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, item)), item + " recipe gives " + made);
    }

    private static java.util.Map<String, String> guideTexts(String language) {
        var texts = new java.util.TreeMap<String, String>();
        try (var in = ChronoFieldMod.class.getResourceAsStream("/assets/chronofield/lang/" + language + ".json")) {
            net.minecraft.locale.Language.loadFromJson(in, (key, text) -> {
                if (key.startsWith("book.chronofield.guide.")) texts.put(key, text);
            });
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return texts;
    }

    private static boolean done(ServerPlayer player, String name) {
        var holder = player.level().getServer().getAdvancements().get(Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, name));
        return holder != null && player.getAdvancements().getOrStartProgress(holder).isDone();
    }
}
