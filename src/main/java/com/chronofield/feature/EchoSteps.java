package com.chronofield.feature;

import com.chronofield.block.EchoPlatformBlockEntity;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.registry.ModEnchantments;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Server-authoritative logic for the Echo Step boots enchantment:
 * summons a temporary crystalline platform beneath an airborne player once per jump.
 * Recharges ONLY when touching real non-Echo ground (prevents infinite mid-air chaining).
 */
public final class EchoSteps {
    public static final int MAX_ACTIVE_PER_PLAYER = 8;
    public static final double DOUBLE_JUMP_VY = 0.42;

    private static final Set<UUID> USED_IN_AIR = new HashSet<>();
    private static final Map<UUID, Deque<BlockPos>> ACTIVE_BY_PLAYER = new HashMap<>();

    private EchoSteps() {}

    /** Computes the candidate BlockPos where an Echo Platform should appear beneath feetY. */
    public static BlockPos computeTargetPos(double x, double feetY, double z) {
        double floorY = Math.floor(feetY);
        double frac = feetY - floorY;
        int targetY = frac >= 0.75 ? (int) floorY : (int) floorY - 1;
        return BlockPos.containing(x, targetY, z);
    }

    /** True if the player can place and benefit from an Echo Step right now. */
    public static boolean canTrigger(ServerPlayer player) {
        if (player.isSpectator() || !player.isAlive()) return false;
        if (player.onGround() || player.getAbilities().flying || player.isFallFlying()
                || player.isInWater() || player.isInLava() || player.onClimbable() || player.isPassenger()) {
            return false;
        }
        if (USED_IN_AIR.contains(player.getUUID())) return false;
        if (!ModEnchantments.has(player.getItemBySlot(EquipmentSlot.FEET), ModEnchantments.ECHO_STEP)) return false;
        ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(player.level());
        if (mgr != null && mgr.resolveAt(player.getX(), player.getY() + player.getBbHeight() * 0.5, player.getZ(), player).effectiveScale() <= 0.0) {
            return false;
        }
        return true;
    }

    /** Triggered from C2S EchoStepPayload when an enchanted player presses jump again in mid-air. */
    public static boolean tryTrigger(ServerPlayer player) {
        if (!canTrigger(player)) return false;
        ServerLevel level = player.level();
        if (!player.mayBuild() || !level.mayInteract(player, player.blockPosition())) return false;

        BlockPos target = computeTargetPos(player.getX(), player.getY(), player.getZ());
        if (!level.isInWorldBounds(target) || !level.isLoaded(target) || !level.mayInteract(player, target)) return false;
        if (!level.getBlockState(target).isAir()) return false;
        if (!level.getWorldBorder().isWithinBounds(target)) return false;

        UUID id = player.getUUID();
        Deque<BlockPos> owned = ACTIVE_BY_PLAYER.computeIfAbsent(id, k -> new ArrayDeque<>());
        while (owned.size() >= MAX_ACTIVE_PER_PLAYER) {
            BlockPos oldest = owned.pollFirst();
            if (oldest != null && level.isLoaded(oldest)
                    && level.getBlockEntity(oldest) instanceof EchoPlatformBlockEntity oldBe) {
                oldBe.expire(level);
            }
        }

        BlockState platform = ModRegistry.ECHO_PLATFORM_BLOCK.defaultBlockState();
        if (!level.setBlock(target, platform, Block.UPDATE_ALL)) return false;
        if (level.getBlockEntity(target) instanceof EchoPlatformBlockEntity be) {
            be.setOwner(id);
        }
        owned.addLast(target.immutable());
        USED_IN_AIR.add(id);

        player.fallDistance = 0.0;
        Vec3 vel = player.getDeltaMovement();
        double standY = target.getY() + 1.0;
        if (player.getY() < standY && level.noCollision(player, player.getBoundingBox().move(0.0, standY - player.getY(), 0.0))) {
            player.teleportTo(player.getX(), standY, player.getZ());
        }
        if (player.isShiftKeyDown()) {
            player.setDeltaMovement(vel.x, Math.max(0.0, vel.y), vel.z);
        } else {
            player.setDeltaMovement(vel.x, Math.max(DOUBLE_JUMP_VY, vel.y), vel.z);
        }
        player.needsSync = true;
        player.syncVelocity = true;

        level.sendParticles(ParticleTypes.END_ROD, target.getX() + 0.5, target.getY() + 1.05, target.getZ() + 0.5,
                10, 0.35, 0.08, 0.35, 0.04);
        level.playSound(null, target, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.7f, 1.35f);
        return true;
    }

    /** True if at least one solid supporting block beneath the player's feet is NOT an Echo Platform. */
    private static boolean hasRealGroundSupport(ServerPlayer player) {
        ServerLevel level = player.level();
        AABB bb = player.getBoundingBox();
        int y = (int) Math.floor(bb.minY - 0.1);
        int minX = (int) Math.floor(bb.minX + 1.0E-4);
        int maxX = (int) Math.floor(bb.maxX - 1.0E-4);
        int minZ = (int) Math.floor(bb.minZ + 1.0E-4);
        int maxZ = (int) Math.floor(bb.maxZ - 1.0E-4);
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                BlockPos pos = new BlockPos(x, y, z);
                if (!level.isLoaded(pos)) continue;
                BlockState state = level.getBlockState(pos);
                if (state.is(ModRegistry.ECHO_PLATFORM_BLOCK)) continue;
                if (!state.getCollisionShape(level, pos).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    public static void tick(MinecraftServer server) {
        if (USED_IN_AIR.isEmpty()) return;
        Iterator<UUID> it = USED_IN_AIR.iterator();
        while (it.hasNext()) {
            UUID id = it.next();
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null || !player.isAlive() || player.isSpectator()) {
                it.remove();
                continue;
            }
            if (player.getAbilities().flying || player.isInWater() || player.isInLava() || player.onClimbable()
                    || player.isPassenger() || (player.onGround() && hasRealGroundSupport(player))) {
                it.remove();
            }
        }
    }

    public static void onPlatformRemoved(@Nullable UUID ownerId, BlockPos pos) {
        if (ownerId == null) return;
        Deque<BlockPos> owned = ACTIVE_BY_PLAYER.get(ownerId);
        if (owned != null) {
            owned.remove(pos);
            if (owned.isEmpty()) ACTIVE_BY_PLAYER.remove(ownerId);
        }
    }

    public static void forget(UUID playerId) {
        USED_IN_AIR.remove(playerId);
        ACTIVE_BY_PLAYER.remove(playerId);
    }

    public static void clearAll() {
        USED_IN_AIR.clear();
        ACTIVE_BY_PLAYER.clear();
    }
}
