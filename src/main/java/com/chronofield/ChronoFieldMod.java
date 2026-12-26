package com.chronofield;

import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.ChronoRuneBlock;
import com.chronofield.block.ChronoRuneBlockEntity;
import com.chronofield.block.FluxRelayBlockEntity;
import com.chronofield.block.KineticBufferBlock;
import com.chronofield.block.KineticBufferBlockEntity;
import com.chronofield.block.ProjectileRedirectorBlock;
import com.chronofield.block.TemporalCapacitorBlock;
import com.chronofield.block.TemporalCapacitorBlockEntity;
import com.chronofield.command.ChronoFieldCommand;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.TemporalTickScheduler;
import com.chronofield.item.DeathInsuranceItem;
import com.chronofield.loop.WorkerExecutor;
import com.chronofield.mixin.AbstractArrowAccessor;
import com.chronofield.network.ModNetworking;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import com.chronofield.feature.ChronoGates;
import com.chronofield.feature.EraShifting;
import com.chronofield.feature.EchoSteps;
import com.chronofield.feature.EchoVials;
import com.chronofield.feature.FastForwardEffects;
import com.chronofield.feature.ForesightTracker;
import com.chronofield.feature.HeldProjectiles;
import com.chronofield.feature.HourglassBubbles;
import com.chronofield.feature.ParadoxEchoes;
import com.chronofield.feature.ProjectileHistory;
import com.chronofield.feature.ReturnPearls;
import com.chronofield.feature.SyncLinks;
import com.chronofield.feature.RewindMarks;
import com.chronofield.feature.TemporalRiftSpawner;
import com.chronofield.feature.TimeBuffers;
import com.chronofield.feature.TimeDebts;
import com.chronofield.feature.TimeSiphons;
import com.chronofield.watch.BlockActionCapture;
import com.chronofield.watch.ParadoxTwins;
import com.chronofield.watch.PocketWatchRewinder;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.spider.Spider;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class ChronoFieldMod implements ModInitializer {
    public static final String MOD_ID = "chronofield";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        ChronoFieldConfig.load();
        ModRegistry.registerAll();
        ModNetworking.registerPayloadsAndServerHandlers();

        // Register /chronofield command
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                ChronoFieldCommand.register(dispatcher));

        // Per-world start & end server tick hooks for accumulators, causality snapshots, Rewind & Loop playback
        ServerTickEvents.START_LEVEL_TICK.register(level -> ChronoFieldManager.get(level).onStartServerTick());
        ServerTickEvents.END_LEVEL_TICK.register(level -> ChronoFieldManager.get(level).onEndServerTick());
        ServerTickEvents.END_LEVEL_TICK.register(TemporalRiftSpawner::tick);
        ServerTickEvents.END_LEVEL_TICK.register(ProjectileHistory::tickLevel);

        // Chunk load/unload safety: auto-pause fields spanning unloaded chunks & activate structure Stasis anchors
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> {
            ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
            if (mgr != null) mgr.onChunkStatusChanged(chunk.getPos());
            for (var be : chunk.getBlockEntities().values()) {
                if (be instanceof ChronoAnchorBlockEntity anchor && anchor.isStructureStasis()) {
                    anchor.ensureStructureStasisField(level);
                }
            }
        });
        ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
            if (mgr != null) mgr.onChunkUnloading(chunk.getPos());
        });

        // Pocket Watch history, one sample per player per tick
        ServerTickEvents.END_SERVER_TICK.register(PocketWatchRewinder::tick);
        // Hourglass bubbles follow their users before entities move
        ServerTickEvents.START_SERVER_TICK.register(HourglassBubbles::tick);
        ServerTickEvents.END_SERVER_TICK.register(HeldProjectiles::tick);
        ServerTickEvents.END_SERVER_TICK.register(ParadoxEchoes::tick);
        ServerTickEvents.END_SERVER_TICK.register(RewindMarks::tick);
        ServerTickEvents.END_SERVER_TICK.register(TimeDebts::tick);
        ServerTickEvents.END_SERVER_TICK.register(TimeBuffers::tick);
        ServerTickEvents.END_SERVER_TICK.register(FastForwardEffects::tick);
        ServerTickEvents.END_SERVER_TICK.register(SyncLinks::tick);
        ServerTickEvents.END_SERVER_TICK.register(EchoVials::tick);
        ServerTickEvents.END_SERVER_TICK.register(ChronoGates::tick);
        ServerTickEvents.END_SERVER_TICK.register(ForesightTracker::tick);
        ServerTickEvents.END_SERVER_TICK.register(EchoSteps::tick);
        ServerTickEvents.END_SERVER_TICK.register(server -> ReturnPearls.tick());
        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamage, damageTaken, blocked) -> {
            ParadoxEchoes.onDamaged(entity, source, baseDamage, blocked);
            ParadoxTwins.onDamaged(entity, source, baseDamage, blocked);
            TimeSiphons.onDamaged(entity, source, baseDamage, blocked);
        });
        ServerTickEvents.END_SERVER_TICK.register(ParadoxTwins::tick);
        // Raising a Chrono Guard shield throws what it caught
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (player instanceof ServerPlayer sp
                    && ModEnchantments.has(player.getItemInHand(hand), ModEnchantments.CHRONO_GUARD)) {
                HeldProjectiles.release(sp, HeldProjectiles.Kind.CAUGHT);
            }
            return InteractionResult.PASS;
        });

        // Sneak + Right-Click with fuel fills a capacitor in one go. Also handles Sneak + Right-Click
        // on Kinetic Buffer (clear stored momentum) and Chrono Rune (toggle owner exemption) even when holding items.
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!player.isSecondaryUseActive() || player.isSpectator()) return InteractionResult.PASS;
            var blockState = world.getBlockState(hit.getBlockPos());
            if (blockState.is(ModRegistry.KINETIC_BUFFER_BLOCK)) {
                if (!(world instanceof ServerLevel serverLevel)) return InteractionResult.PASS;
                if (!serverLevel.mayInteract(player, hit.getBlockPos())) return InteractionResult.PASS;
                ItemStack held = player.getItemInHand(hand);
                if (serverLevel.getBlockEntity(hit.getBlockPos()) instanceof KineticBufferBlockEntity be) {
                    if (!be.isCharged() || held.getItem() instanceof net.minecraft.world.item.BlockItem) {
                        return InteractionResult.PASS;
                    }
                    return KineticBufferBlock.clearWithMessage(serverLevel, blockState, player, be);
                }
                return InteractionResult.PASS;
            }
            if (blockState.is(ModRegistry.CHRONO_RUNE_BLOCK)) {
                if (!(world instanceof ServerLevel serverLevel)) return InteractionResult.PASS;
                if (serverLevel.getBlockEntity(hit.getBlockPos()) instanceof ChronoRuneBlockEntity be
                        && ChronoRuneBlock.mayConfigure(serverLevel, hit.getBlockPos(), player, be)) {
                    return ChronoRuneBlock.toggleOwnerExempt(player, be);
                }
                return InteractionResult.PASS;
            }
            if (!blockState.is(ModRegistry.TEMPORAL_CAPACITOR_BLOCK)) {
                return InteractionResult.PASS;
            }
            ItemStack stack = player.getItemInHand(hand);
            if (TemporalCapacitorBlock.getFuelFlux(stack.getItem()) <= 0.0) {
                return InteractionResult.PASS;
            }
            if (!(world instanceof ServerLevel serverLevel)) {
                return InteractionResult.SUCCESS;
            }
            if (!serverLevel.mayInteract(player, hit.getBlockPos())) return InteractionResult.PASS;
            return TemporalCapacitorBlock.feed(serverLevel, hit.getBlockPos(), player, stack, true);
        });
        // Not the DISCONNECT event: a dropped connection fires that on a network thread, with the player still ticking
        ServerPlayerEvents.LEAVE.register(player -> {
            MinecraftServer server = player.level().getServer();
            var playerId = player.getUUID();
            TemporalTickScheduler.clearPlayerAccelerationAttributes(player);
            ChronoFieldManager.releaseStasisPlayerEverywhere(playerId);
            ChronoFieldManager.releaseEntityDilationEverywhere(playerId);
            TimeSiphons.forget(playerId);
            TimeDebts.forget(playerId);
            TimeBuffers.forget(playerId);
            FastForwardEffects.forget(playerId);
            ParadoxEchoes.forget(playerId);
            SyncLinks.forget(playerId);
            EchoVials.forget(server, playerId);
            ForesightTracker.forget(playerId);
            HourglassBubbles.stop(server, playerId);
            PocketWatchRewinder.forget(playerId);
            RewindMarks.forget(player);
            HeldProjectiles.forget(server, playerId);
            ParadoxTwins.forget(playerId);
            EchoSteps.forget(playerId);
            ReturnPearls.stop(playerId);
            ChronoGates.forget(playerId);
            ChronoGates.forgetPending(playerId);
            ModNetworking.forgetPlayer(playerId);
        });

        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            BlockActionCapture.onEntityAdded(entity, level);
            if (entity instanceof Spider spider && spider.entityTags().contains("chronofield_jockey")) {
                spider.removeTag("chronofield_jockey");
                if (spider.getPassengers().isEmpty()) {
                    var rider = EntityTypes.SKELETON.create(level, EntitySpawnReason.STRUCTURE);
                    if (rider != null) {
                        rider.snapTo(spider.getX(), spider.getY(), spider.getZ(), spider.getYRot(), 4.0f);
                        rider.setPersistenceRequired();
                        rider.setItemSlot(EquipmentSlot.HEAD,
                                new ItemStack(level.getRandom().nextBoolean() ? Items.IRON_HELMET : Items.CHAINMAIL_HELMET));
                        rider.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.BOW));
                        level.addFreshEntity(rider);
                        rider.startRiding(spider, true, false);
                    }
                }
            }
            if (entity instanceof Projectile proj) {
                TimeSiphons.onProjectileSpawned(level, proj);
                ProjectileHistory.onProjectileLoaded(level, proj);
            }
            if (entity instanceof AbstractArrow arrow && ChronoFieldManager.anyOperationalStasis()
                    && !((AbstractArrowAccessor) arrow).chronofield$isInGround()) {
                ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
                if (mgr != null) {
                    var resolved = mgr.resolveAt(arrow.getX(), arrow.getY(), arrow.getZ(), arrow);
                    if (resolved.primaryField() != null && resolved.primaryField().isStructurePowered()
                            && resolved.effectiveScale() == 0.0) {
                        double yr = Math.toRadians(arrow.getYRot());
                        double xr = Math.toRadians(arrow.getXRot());
                        double ch = Math.cos(xr);
                        Vec3 facing = new Vec3(Math.sin(yr) * ch, Math.sin(xr), Math.cos(yr) * ch);
                        Vec3 vel = arrow.getDeltaMovement();
                        double speedSq = vel.lengthSqr();
                        if (speedSq <= 1e-4) {
                            arrow.setNoGravity(false);
                            arrow.setDeltaMovement(facing.scale(1.65));
                        } else if (vel.normalize().dot(facing) < 0.99) {
                            arrow.setDeltaMovement(facing.scale(Math.sqrt(speedSq)));
                        }
                    }
                }
            }
            // Freshly shot, not loaded with a chunk: a new arrow starts right at the shooter's eyes
            // (a Paradox twin's arrow has the player as owner, but the player did not shoot it)
            if (entity instanceof AbstractArrow arrow && arrow.getOwner() instanceof ServerPlayer player
                    && player.level() == level
                    && arrow.tickCount == 0 && arrow.position().distanceToSqr(player.getEyePosition()) <= 9.0
                    && !arrow.entityTags().contains(ParadoxTwins.TWIN_ARROW_TAG)
                    && !arrow.entityTags().contains(EchoVials.VIAL_ARROW_TAG)) {
                ParadoxTwins.onArrowShot(player, arrow);
                TemporalTickScheduler.onPlayerShootArrow(level, player, arrow);
                HeldProjectiles.onArrowShot(level, player, arrow);
            }
        });
        // Restore NoGravity/NoAi before a rewinding mob is serialized on chunk unload
        ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            if (entity instanceof LivingEntity living && !(living instanceof ServerPlayer)) {
                RewindMarks.forget(living);
                FastForwardEffects.forget(living.getUUID());
            } else if (entity instanceof Projectile proj) {
                ProjectileHistory.onEntityUnload(level, proj);
            }
        });
        // Nothing can hurt a player while they are being played backwards
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) ->
                !(entity instanceof ServerPlayer && PocketWatchRewinder.isProtected(entity.getUUID()))
                        || source.is(DamageTypes.GENERIC_KILL));
        // Death Insurance held in a hand turns a fatal blow into a 10 second rewind
        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) ->
                !(entity instanceof ServerPlayer player && DeathInsuranceItem.trySave(player, source)));
        // Covered UP Kinetic Buffer pad: falling onto a carpet/plate above an empty pad captures momentum & cancels fall damage
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (source.is(DamageTypes.FALL) && entity.level() instanceof ServerLevel serverLevel) {
                var atFeet = entity.blockPosition();
                var beneath = atFeet.below();
                if (serverLevel.isLoaded(beneath)) {
                    var padState = serverLevel.getBlockState(beneath);
                    if (padState.is(ModRegistry.KINETIC_BUFFER_BLOCK)
                            && padState.getValue(KineticBufferBlock.FACING) == net.minecraft.core.Direction.UP
                            && !serverLevel.getBlockState(atFeet).isCollisionShapeFullBlock(serverLevel, atFeet)
                            && serverLevel.getBlockEntity(beneath) instanceof KineticBufferBlockEntity be
                            && !be.isCharged() && !be.isInPostLaunchCooldown()) {
                        double speed = KineticBufferBlockEntity.speedFromFall(Math.max(entity.fallDistance, amount + 3.0));
                        if (speed > 0.0) {
                            be.chargeFrom(serverLevel, padState, speed, entity.getUUID(),
                                    KineticBufferBlockEntity.ENTITY_ARM_GRACE_TICKS);
                            entity.resetFallDistance();
                            return false;
                        }
                    }
                }
            }
            return true;
        });
        // Time Debt keeps the hits on a creature held in Stasis until its time runs again. It goes before
        // the Ghost Workers, so that a kept hit is not recorded as one that landed.
        ServerLivingEntityEvents.ALLOW_DAMAGE.register(TimeDebts::allowDamage);
        // Time Buffer splits sudden incoming damage across 4 seconds for chestplate wearers.
        ServerLivingEntityEvents.ALLOW_DAMAGE.register(TimeBuffers::allowDamage);
        // Ghost Workers record melee hits on creatures
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((victim, source, amount) -> {
            if (amount > 0 && !ParadoxEchoes.isEchoing() && !TimeBuffers.isSplittingOrDraining()
                    && !EchoVials.isExecutingCloneAction() && WorkerExecutor.isFairGame(victim)
                    && source.getDirectEntity() instanceof ServerPlayer player
                    && victim.level() instanceof ServerLevel serverLevel) {
                TemporalTickScheduler.onPlayerAttack(serverLevel, player, victim, amount);
            }
            return true;
        });

        // Ghost Workers record the blocks players break (placements come from BlockItemPlaceMixin)
        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, blockEntity) -> {
            if (world instanceof ServerLevel serverLevel) {
                TemporalTickScheduler.onPlayerBreakBlock(serverLevel, player instanceof ServerPlayer sp ? sp : null,
                        pos, state, player.getMainHandItem());
            }
        });

        // Record player block interactions (buttons, levers, doors) during Loop recording
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!world.isClientSide() && world instanceof ServerLevel serverLevel && player instanceof ServerPlayer sp) {
                TemporalTickScheduler.onPlayerInteractBlock(serverLevel, sp, hitResult.getBlockPos());
            }
            return InteractionResult.PASS;
        });

        // Chronometer Gate runs remember where their runner struck
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (player instanceof ServerPlayer sp && !sp.isSpectator()) ChronoGates.onStrike(sp, entity);
            return InteractionResult.PASS;
        });

        // Projectile-only Kinetic Storage for directly attackable frozen projectiles (e.g. Ghast Fireballs)
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (!world.isClientSide() && world instanceof ServerLevel serverLevel
                    && player instanceof ServerPlayer sp && !sp.isSpectator() && !sp.isDeadOrDying()
                    && entity instanceof Projectile proj
                    && !proj.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)) {
                ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(serverLevel);
                if (mgr != null && !mgr.isStasisFrozen(sp.getUUID())
                        && (mgr.getPhaseShiftPhysics().isLockedInStasis(proj.getUUID())
                        || mgr.isEntityInLocalStasis(proj.getUUID()))) {
                    mgr.getPhaseShiftPhysics().chargeFrozenProjectile(serverLevel, proj, sp.getLookAngle(), sp);
                    return InteractionResult.SUCCESS;
                }
            }
            return InteractionResult.PASS;
        });

        // Sync active ChronoFields when a player joins, changes dimensions, or respawns
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayer player = handler.getPlayer();
            ChronoFieldManager.get(player.level()).syncAllToPlayer(player);
        });
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> {
            var server = destination.getServer();
            TemporalTickScheduler.clearPlayerAccelerationAttributes(player);
            ChronoFieldManager.releaseStasisPlayerEverywhere(player.getUUID());
            ChronoFieldManager.releaseEntityDilationEverywhere(player.getUUID());
            TimeSiphons.forget(player.getUUID());
            TimeDebts.forget(player.getUUID());
            TimeBuffers.forget(player.getUUID());
            FastForwardEffects.forget(player.getUUID());
            ParadoxEchoes.forget(player.getUUID());
            SyncLinks.forget(player.getUUID());
            EchoVials.forget(server, player.getUUID());
            ForesightTracker.forgetAndClear(player);
            ParadoxTwins.forget(player.getUUID());
            PocketWatchRewinder.forget(player.getUUID());
            HourglassBubbles.stop(server, player.getUUID());
            RewindMarks.forget(player);
            HeldProjectiles.forget(server, player.getUUID());
            EchoSteps.forget(player.getUUID());
            ReturnPearls.stop(player.getUUID());
            ChronoGates.forget(player.getUUID());
            ChronoGates.forgetPending(player.getUUID());
            ChronoFieldManager.get(destination).syncAllToPlayer(player);
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            var server = newPlayer.level().getServer();
            TemporalTickScheduler.clearPlayerAccelerationAttributes(newPlayer);
            ChronoFieldManager.releaseStasisPlayerEverywhere(oldPlayer.getUUID());
            ChronoFieldManager.releaseEntityDilationEverywhere(oldPlayer.getUUID());
            if (!alive) {
                TimeSiphons.forget(oldPlayer.getUUID());
                TimeDebts.forget(oldPlayer.getUUID());
                TimeBuffers.forget(oldPlayer.getUUID());
                FastForwardEffects.forget(oldPlayer.getUUID());
                ParadoxEchoes.forget(oldPlayer.getUUID());
                SyncLinks.forget(oldPlayer.getUUID());
                EchoVials.forget(server, oldPlayer.getUUID());
                ForesightTracker.forgetAndClear(newPlayer);
                HourglassBubbles.stop(server, oldPlayer.getUUID());
                RewindMarks.forget(oldPlayer);
                HeldProjectiles.forget(server, oldPlayer.getUUID());
                ParadoxTwins.forget(oldPlayer.getUUID());
                PocketWatchRewinder.forget(oldPlayer.getUUID());
                EchoSteps.forget(oldPlayer.getUUID());
                ReturnPearls.stop(oldPlayer.getUUID());
                ChronoGates.forget(oldPlayer.getUUID());
                ChronoGates.forgetPending(oldPlayer.getUUID());
            }
            ChronoFieldManager.get(newPlayer.level()).syncAllToPlayer(newPlayer);
        });

        // Clean up managers on world unload / server stop
        ServerLevelEvents.UNLOAD.register((server, level) -> {
            ChronoFieldManager.clearLevel(level);
            FluxRelayBlockEntity.clearLevel(level);
            TemporalCapacitorBlockEntity.clearLevel(level);
            ProjectileHistory.clearLevel(level);
            ChronoGates.clearLevel(level);
            SyncLinks.clearLevel(level);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> ChronoFieldManager.stopAllLoops());
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            ChronoFieldManager.clearAll();
            EraShifting.clearAll();
            FluxRelayBlockEntity.clearAll();
            TemporalCapacitorBlockEntity.clearAll();
            TimeSiphons.clearAll();
            PocketWatchRewinder.clearAll();
            BlockActionCapture.clear();
            ProjectileRedirectorBlock.clearTracking();
            HourglassBubbles.clearAll();
            HeldProjectiles.clearAll();
            ParadoxEchoes.clearAll();
            RewindMarks.clearAll();
            TimeDebts.clearAll();
            TimeBuffers.clearAll();
            FastForwardEffects.clearAll();
            EchoVials.clearAll();
            ForesightTracker.clearAll();
            ParadoxTwins.clearAll();
            EchoSteps.clearAll();
            ReturnPearls.clearAll();
            ChronoGates.clearAll();
            SyncLinks.clearAll();
            ProjectileHistory.clearAll();
            ModNetworking.clearRateLimits();
        });

        LOGGER.info("ChronoField initialized for Minecraft 26.4 (Fabric).");
    }
}
