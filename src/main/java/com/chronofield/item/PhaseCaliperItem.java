package com.chronofield.item;

import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.ChronoGateBlockEntity;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.PhaseShiftPhysics;
import com.chronofield.core.TimeMode;
import com.chronofield.entity.ReturnPearlEntity;
import com.chronofield.feature.ChronoGates;
import com.chronofield.feature.TemporalRiftSpawner;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Phase Caliper:
 * 1. Corner selection (Right-click block = Pos1, Sneak+Right-click block = Pos2) -> Right-click Anchor to apply box bounds.
 * 2. Chrono-Link (Sneak+Right-click Anchor A -> Sneak+Right-click Anchor B to drive B's speed from A's redstone power 0..15).
 * 3. Single-entity local Stasis (Right-click living entity or projectile) AND Stasis projectile redirection!
 * 4. Holding in hand activates the client-side Phase Caliper Debug/Telemetry HUD.
 */
public class PhaseCaliperItem extends Item {
    public static final String KEY_POS1 = "Pos1";
    public static final String KEY_POS2 = "Pos2";
    public static final String KEY_LINK_SOURCE_FIELD = "LinkSourceField";
    public static final String KEY_LINK_SOURCE_DIMENSION = "LinkSourceDimension";
    public static final String KEY_LINK_SOURCE_GATE = "LinkSourceGate";
    private static final String KEY_LINK_SOURCE_GATE_DIMENSION = "LinkSourceGateDimension";

    public PhaseCaliperItem(Properties properties) {
        super(properties);
    }

    @Nullable
    public static BlockPos getPos1(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return null;
        CompoundTag tag = data.copyTag();
        return tag.contains(KEY_POS1) ? BlockPos.of(tag.getLongOr(KEY_POS1, 0L)) : null;
    }

    @Nullable
    public static BlockPos getPos2(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return null;
        CompoundTag tag = data.copyTag();
        return tag.contains(KEY_POS2) ? BlockPos.of(tag.getLongOr(KEY_POS2, 0L)) : null;
    }

    @Nullable
    public static String getLinkSourceField(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return null;
        String val = data.copyTag().getStringOr(KEY_LINK_SOURCE_FIELD, "");
        return val.isEmpty() ? null : val;
    }

    private static void updateCustomData(ItemStack stack, Consumer<CompoundTag> editor) {
        CustomData existing = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
        CompoundTag tag = existing.copyTag();
        editor.accept(tag);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        Player player = context.getPlayer();
        if (player == null) return InteractionResult.PASS;
        if (level.isClientSide()) return InteractionResult.SUCCESS;

        ServerLevel serverLevel = (ServerLevel) level;
        ServerPlayer serverPlayer = (ServerPlayer) player;
        BlockPos clicked = context.getClickedPos();
        ItemStack stack = context.getItemInHand();
        BlockEntity be = serverLevel.getBlockEntity(clicked);

        // Interaction with a Chrono Anchor block
        if (be instanceof ChronoAnchorBlockEntity anchor) {
            if (player.isShiftKeyDown()) {
                // Chrono-Link workflow
                if (!anchor.mayConfigure(serverPlayer)) return InteractionResult.CONSUME;
                ChronoFieldManager manager = ChronoFieldManager.get(serverLevel);
                ChronoField clickedField = anchor.getOrCreateField(serverLevel);
                String linkSource = getLinkSourceField(stack);
                if (linkSource == null) {
                    String dim = serverLevel.dimension().identifier().toString();
                    updateCustomData(stack, tag -> {
                        tag.putString(KEY_LINK_SOURCE_FIELD, anchor.getFieldId());
                        tag.putString(KEY_LINK_SOURCE_DIMENSION, dim);
                    });
                    player.sendOverlayMessage(Component.translatable("message.chronofield.link_source_set", anchor.getFieldId()));
                } else if (linkSource.equals(anchor.getFieldId())) {
                    // Clicking the same anchor clears its outgoing link
                    if (clickedField != null) {
                        String oldSourceId = clickedField.getLinkedRedstoneFieldId();
                        clickedField.setLinkedRedstoneFieldId(null);
                        clickedField.setRedstoneOverridePower(-1);
                        manager.markDirtyAndSync(clickedField);
                        if (oldSourceId != null) {
                            ChronoField oldSource = manager.getField(oldSourceId);
                            if (oldSource != null) manager.broadcastFieldSync(oldSource);
                        }
                    }
                    updateCustomData(stack, tag -> {
                        tag.remove(KEY_LINK_SOURCE_FIELD);
                        tag.remove(KEY_LINK_SOURCE_DIMENSION);
                    });
                    player.sendOverlayMessage(Component.translatable("message.chronofield.link_cleared", anchor.getFieldId()));
                } else {
                    String storedDim = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY)
                            .copyTag().getStringOr(KEY_LINK_SOURCE_DIMENSION, "");
                    String currentDim = serverLevel.dimension().identifier().toString();
                    ChronoField newSource = (storedDim.isEmpty() || storedDim.equals(currentDim))
                            ? manager.getField(linkSource) : null;
                    if (newSource == null) {
                        updateCustomData(stack, tag -> {
                            tag.remove(KEY_LINK_SOURCE_FIELD);
                            tag.remove(KEY_LINK_SOURCE_DIMENSION);
                        });
                        player.sendOverlayMessage(Component.translatable("message.chronofield.selection_cleared"));
                    } else if (newSource.getAnchorPos() != null && !serverLevel.isLoaded(newSource.getAnchorPos())) {
                        player.sendOverlayMessage(Component.translatable("message.chronofield.anchor_locked"));
                        return InteractionResult.CONSUME;
                    } else if (newSource.getAnchorPos() != null
                            && serverLevel.getBlockEntity(newSource.getAnchorPos()) instanceof ChronoAnchorBlockEntity sourceAnchor
                            && !sourceAnchor.mayConfigure(serverPlayer)) {
                        return InteractionResult.CONSUME;
                    } else if (clickedField != null) {
                        String oldSourceId = clickedField.getLinkedRedstoneFieldId();
                        clickedField.setLinkedRedstoneFieldId(linkSource);
                        manager.markDirtyAndSync(clickedField);
                        manager.broadcastFieldSync(newSource);
                        if (oldSourceId != null && !oldSourceId.equals(linkSource)) {
                            ChronoField oldSource = manager.getField(oldSourceId);
                            if (oldSource != null) manager.broadcastFieldSync(oldSource);
                        }
                        updateCustomData(stack, tag -> {
                            tag.remove(KEY_LINK_SOURCE_FIELD);
                            tag.remove(KEY_LINK_SOURCE_DIMENSION);
                        });
                        serverLevel.playSound(null, clicked, SoundEvents.BEACON_ACTIVATE, SoundSource.BLOCKS, 0.6f, 1.6f);
                        player.sendOverlayMessage(Component.translatable("message.chronofield.link_created", clickedField.getId(), linkSource));
                    }
                }
                return InteractionResult.CONSUME;
            }

            // Apply selected box corners Pos1 & Pos2 to Anchor
            BlockPos p1 = getPos1(stack);
            BlockPos p2 = getPos2(stack);
            if (p1 != null && p2 != null) {
                if (anchor.applyCustomBoxBounds(serverLevel, p1, p2, serverPlayer)) {
                    updateCustomData(stack, tag -> {
                        tag.remove(KEY_POS1);
                        tag.remove(KEY_POS2);
                    });
                    serverLevel.playSound(null, clicked, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 0.8f, 1.4f);
                    player.sendOverlayMessage(Component.translatable("message.chronofield.bounds_applied", anchor.getFieldId()));
                }
                return InteractionResult.CONSUME;
            }

            // Otherwise open anchor config screen
            anchor.openScreenFor(serverPlayer);
            return InteractionResult.CONSUME;
        }

        if (be instanceof ChronoGateBlockEntity gate && player.isShiftKeyDown()) {
            linkGate(serverLevel, serverPlayer, stack, gate);
            return InteractionResult.CONSUME;
        }

        // Normal block clicked -> Pos1 / Pos2 selection
        if (player.isShiftKeyDown()) {
            updateCustomData(stack, tag -> tag.putLong(KEY_POS2, clicked.asLong()));
            player.sendOverlayMessage(Component.translatable("message.chronofield.pos2_set", clicked.getX(), clicked.getY(), clicked.getZ()));
        } else {
            updateCustomData(stack, tag -> tag.putLong(KEY_POS1, clicked.asLong()));
            player.sendOverlayMessage(Component.translatable("message.chronofield.pos1_set", clicked.getX(), clicked.getY(), clicked.getZ()));
        }
        serverLevel.playSound(null, clicked, SoundEvents.UI_BUTTON_CLICK.value(), SoundSource.PLAYERS, 0.4f, 1.8f);
        return InteractionResult.CONSUME;
    }

    /** The first gate picked becomes the start, the second its finish. */
    private static void linkGate(ServerLevel level, ServerPlayer player, ItemStack stack, ChronoGateBlockEntity gate) {
        if (!gate.mayConfigure(player)) return;
        CompoundTag tag = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        String dimension = level.dimension().identifier().toString();
        BlockPos source = tag.getLong(KEY_LINK_SOURCE_GATE).map(BlockPos::of).orElse(null);
        BlockPos clicked = gate.getBlockPos();
        if (source == null || !dimension.equals(tag.getStringOr(KEY_LINK_SOURCE_GATE_DIMENSION, ""))) {
            updateCustomData(stack, data -> {
                data.putLong(KEY_LINK_SOURCE_GATE, clicked.asLong());
                data.putString(KEY_LINK_SOURCE_GATE_DIMENSION, dimension);
            });
            player.sendOverlayMessage(Component.translatable("message.chronofield.gate_link_source"));
            return;
        }
        String result = "message.chronofield.selection_cleared";
        if (!source.equals(clicked)) {
            if (source.distSqr(clicked) > ChronoGates.PAIR_RANGE * ChronoGates.PAIR_RANGE) {
                player.sendOverlayMessage(Component.translatable("message.chronofield.gate_too_far"));
                return;
            }
            if (level.isLoaded(source) && level.getBlockEntity(source) instanceof ChronoGateBlockEntity start) {
                if (!start.mayConfigure(player)) return;
                ChronoGateBlockEntity.pair(start, gate);
                result = "message.chronofield.gate_paired";
            }
        }
        clearGateLink(stack);
        player.sendOverlayMessage(Component.translatable(result));
    }

    private static void clearGateLink(ItemStack stack) {
        updateCustomData(stack, tag -> {
            tag.remove(KEY_LINK_SOURCE_GATE);
            tag.remove(KEY_LINK_SOURCE_GATE_DIMENSION);
        });
    }

    @Override
    public InteractionResult interactLivingEntity(ItemStack stack, Player player, LivingEntity target, InteractionHand hand) {
        // Cancelling a player's server tick would break their connection
        if (player.isSpectator() || target instanceof Player || !target.isAlive() || player.getCooldowns().isOnCooldown(stack)) {
            return InteractionResult.PASS;
        }
        if (player.level().isClientSide()) return InteractionResult.SUCCESS;
        if (target.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES) || ModEnchantments.hasTemporalProtection(target)) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.entity_immune"));
            return InteractionResult.FAIL;
        }

        ServerLevel serverLevel = (ServerLevel) player.level();
        if (!serverLevel.mayInteract(player, target.blockPosition())) return InteractionResult.PASS;
        int stasisTicks = ChronoFieldConfig.get().caliperEntityStasisTicks;
        ChronoFieldManager.get(serverLevel).applyLocalEntityStasis(target.getUUID(), stasisTicks);
        serverLevel.sendParticles(ParticleTypes.SNOWFLAKE, target.getX(), target.getY() + target.getBbHeight() * 0.5, target.getZ(), 16, 0.4, 0.6, 0.4, 0.02);
        serverLevel.playSound(null, target.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.8f, 0.5f);
        player.sendOverlayMessage(Component.translatable("message.chronofield.entity_stasis", target.getName(), stasisTicks / 20.0f));
        if (!player.isCreative()) {
            player.getCooldowns().addCooldown(stack, 40);
        }
        return InteractionResult.CONSUME;
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide()) return InteractionResult.SUCCESS;

        ServerLevel serverLevel = (ServerLevel) level;
        if (!player.isShiftKeyDown() && TemporalRiftSpawner.tryCollapseRift(serverLevel, (ServerPlayer) player)) {
            return InteractionResult.CONSUME;
        }
        ChronoFieldManager manager = ChronoFieldManager.get(serverLevel);

        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();

        // 1. Sneak + Right-Click in air: Area Redirect ALL nearby frozen projectiles toward aim point (Matrix/Dio effect!)
        //    If no frozen projectiles are nearby, clears Pos1/Pos2 & Link selection.
        if (player.isShiftKeyDown()) {
            AABB areaBox = player.getBoundingBox().inflate(12.0);
            List<Projectile> frozenProjectiles = serverLevel.getEntitiesOfClass(Projectile.class, areaBox,
                    p -> !p.isRemoved()
                            && !p.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                            && canRedirectProjectile(player, p)
                            && (manager.getPhaseShiftPhysics().isLockedInStasis(p.getUUID())
                            || manager.isEntityInLocalStasis(p.getUUID())
                            || isPointFrozenInField(manager, p)));

            if (!frozenProjectiles.isEmpty()) {
                Vec3 aimTarget = computeAimTargetPoint(serverLevel, player, eye, look, 48.0);
                for (Projectile proj : frozenProjectiles) {
                    Vec3 dir = aimTarget.subtract(proj.position());
                    if (dir.lengthSqr() < 0.04) {
                        dir = look;
                    }
                    manager.getPhaseShiftPhysics().redirectFrozenEntity(proj, dir, 2.2);
                    serverLevel.sendParticles(ParticleTypes.ELECTRIC_SPARK, proj.getX(), proj.getY(), proj.getZ(), 8, 0.2, 0.2, 0.2, 0.05);
                }
                serverLevel.playSound(null, player.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 1.0f, 1.65f);
                player.sendOverlayMessage(Component.translatable("message.chronofield.area_redirect", frozenProjectiles.size()));
                return InteractionResult.CONSUME;
            }

            updateCustomData(stack, tag -> {
                tag.remove(KEY_POS1);
                tag.remove(KEY_POS2);
                tag.remove(KEY_LINK_SOURCE_FIELD);
                tag.remove(KEY_LINK_SOURCE_DIMENSION);
            });
            clearGateLink(stack);
            player.sendOverlayMessage(Component.translatable("message.chronofield.selection_cleared"));
            return InteractionResult.CONSUME;
        }

        // 2. Plain Right-Click: Raycast for nearby projectile/entity in front of player (Single Redirect or Local Stasis)
        Vec3 farEnd = eye.add(look.scale(6.0));
        HitResult blockHit = serverLevel.clip(new ClipContext(eye, farEnd, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        Vec3 end = blockHit.getType() != HitResult.Type.MISS ? blockHit.getLocation() : farEnd;
        AABB searchBox = player.getBoundingBox().expandTowards(end.subtract(eye)).inflate(1.5);
        List<Entity> candidates = serverLevel.getEntities(player, searchBox,
                e -> e.isAlive() && !e.isSpectator() && !(e instanceof Player) && !(e instanceof EchoPhantomEntity)
                        && !e.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES));

        Entity bestTarget = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : candidates) {
            Optional<Vec3> hit = e.getBoundingBox().inflate(0.5).clip(eye, end);
            if (hit.isPresent()) {
                double d = eye.distanceToSqr(hit.get());
                if (d < bestDist) {
                    bestDist = d;
                    bestTarget = e;
                }
            }
        }

        if (bestTarget != null) {
            ChronoFieldManager.ResolvedFieldState resolved = manager.resolveAt(
                    bestTarget.getX(), bestTarget.getY() + bestTarget.getBbHeight() * 0.5, bestTarget.getZ(), bestTarget);
            boolean frozen = (resolved.primaryField() != null && resolved.effectiveScale() <= 0.0
                    && resolved.effectiveMode() != TimeMode.REWIND)
                    || manager.isEntityInLocalStasis(bestTarget.getUUID());

            if (frozen && (bestTarget instanceof Projectile || PhaseShiftPhysics.isMomentumSubject(bestTarget))) {
                if (bestTarget instanceof Projectile proj && !canRedirectProjectile(player, proj)) {
                    return InteractionResult.PASS;
                }
                // Redirect the frozen projectile / TNT / falling block toward where the player is aiming!
                manager.getPhaseShiftPhysics().redirectFrozenEntity(bestTarget, look, 2.2);
                serverLevel.sendParticles(ParticleTypes.ELECTRIC_SPARK, bestTarget.getX(), bestTarget.getY(), bestTarget.getZ(), 10, 0.2, 0.2, 0.2, 0.05);
                serverLevel.playSound(null, bestTarget.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.8f, 1.5f);
                player.sendOverlayMessage(Component.translatable("message.chronofield.projectile_redirected"));
                return InteractionResult.CONSUME;
            } else {
                if (!serverLevel.mayInteract(player, bestTarget.blockPosition())) {
                    return InteractionResult.PASS;
                }
                if (ModEnchantments.hasTemporalProtection(bestTarget)) {
                    player.sendOverlayMessage(Component.translatable("message.chronofield.entity_immune"));
                    return InteractionResult.FAIL;
                }
                // Apply single-entity local stasis
                int ticks = ChronoFieldConfig.get().caliperEntityStasisTicks;
                manager.applyLocalEntityStasis(bestTarget.getUUID(), ticks);
                serverLevel.sendParticles(ParticleTypes.SNOWFLAKE, bestTarget.getX(), bestTarget.getY(), bestTarget.getZ(), 12, 0.3, 0.3, 0.3, 0.02);
                serverLevel.playSound(null, bestTarget.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.8f, 0.55f);
                player.sendOverlayMessage(Component.translatable("message.chronofield.entity_stasis", bestTarget.getName(), ticks / 20.0f));
                if (!player.isCreative()) {
                    player.getCooldowns().addCooldown(stack, 40);
                }
                return InteractionResult.CONSUME;
            }
        }

        return InteractionResult.PASS;
    }

    private static boolean canRedirectProjectile(Player player, Projectile proj) {
        if (proj instanceof ThrownEnderpearl || proj instanceof ReturnPearlEntity || proj instanceof FishingHook) {
            return proj.getOwner() == player;
        }
        if (proj instanceof ThrownTrident && proj.getOwner() != null && proj.getOwner() != player) {
            return false;
        }
        if (proj.getOwner() instanceof Player owner && owner != player && !player.canHarmPlayer(owner)) {
            return false;
        }
        return true;
    }

    private static boolean isPointFrozenInField(ChronoFieldManager manager, Entity e) {
        var resolved = manager.resolveAt(e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ(), e);
        return resolved.primaryField() != null && resolved.effectiveScale() <= 0.0 && resolved.effectiveMode() != TimeMode.REWIND;
    }

    /** The block or creature the player aims at within {@code range}, or a point 32 blocks ahead. */
    public static Vec3 computeAimTargetPoint(ServerLevel level, Player player, Vec3 eye, Vec3 look, double range) {
        Vec3 farEnd = eye.add(look.scale(range));
        HitResult blockHit = level.clip(new ClipContext(eye, farEnd, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        Vec3 targetPoint = blockHit.getType() != HitResult.Type.MISS ? blockHit.getLocation() : eye.add(look.scale(32.0));
        double maxDistSq = eye.distanceToSqr(targetPoint);

        AABB rayBox = player.getBoundingBox().expandTowards(look.scale(range)).inflate(1.5);
        List<Entity> targets = level.getEntities(player, rayBox,
                e -> !e.isSpectator() && e.isAlive() && !(e instanceof Projectile));
        for (Entity e : targets) {
            Optional<Vec3> hit = e.getBoundingBox().inflate(0.4).clip(eye, targetPoint);
            if (hit.isPresent()) {
                double d = eye.distanceToSqr(hit.get());
                if (d < maxDistSq) {
                    maxDistSq = d;
                    targetPoint = e.getBoundingBox().getCenter();
                }
            }
        }
        return targetPoint;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, TooltipDisplay tooltipDisplay, Consumer<Component> tooltipAdder, TooltipFlag flag) {
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.phase_caliper.desc1").withStyle(ChatFormatting.AQUA));
        tooltipAdder.accept(Component.translatable("tooltip.chronofield.phase_caliper.desc2").withStyle(ChatFormatting.GRAY));
        BlockPos p1 = getPos1(stack);
        BlockPos p2 = getPos2(stack);
        if (p1 != null) {
            tooltipAdder.accept(Component.literal("Pos1: " + p1.toShortString()).withStyle(ChatFormatting.YELLOW));
        }
        if (p2 != null) {
            tooltipAdder.accept(Component.literal("Pos2: " + p2.toShortString()).withStyle(ChatFormatting.YELLOW));
        }
        String link = getLinkSourceField(stack);
        if (link != null) {
            tooltipAdder.accept(Component.literal("Link Source: " + link).withStyle(ChatFormatting.LIGHT_PURPLE));
        }
    }
}
