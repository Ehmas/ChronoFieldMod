package com.chronofield.causality;

import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Compact per-tick entity snapshot using fixed-point quantization for coordinates and velocities.
 * Stores optional full NBT snapshot when an entity is first seen alive so destroyed entities
 * (exploded TNT, killed mobs, despawned items, landed falling blocks) can be causally restored during Rewind.
 */
public final class EntityFrame {
    // Fixed-point precision: 1/4096 block (~0.24mm)
    private static final double POS_SCALE = 4096.0;
    private static final double VEL_SCALE = 8192.0;

    private final UUID entityId;
    private final Identifier entityTypeId;
    private final long fx, fy, fz;
    private final short fYaw, fPitch, fHeadYaw;
    private final int fvx, fvy, fvz;
    private final float health;
    private final int specialState; // e.g., TNT fuse ticks
    private final short fireTicks;
    private final boolean alive;
    @Nullable
    private final CompoundTag respawnNbt;
    private final int estimatedBytes;

    private EntityFrame(
            UUID entityId,
            Identifier entityTypeId,
            long fx, long fy, long fz,
            short fYaw, short fPitch, short fHeadYaw,
            int fvx, int fvy, int fvz,
            float health,
            int specialState,
            short fireTicks,
            boolean alive,
            @Nullable CompoundTag respawnNbt
    ) {
        this.entityId = entityId;
        this.entityTypeId = entityTypeId;
        this.fx = fx;
        this.fy = fy;
        this.fz = fz;
        this.fYaw = fYaw;
        this.fPitch = fPitch;
        this.fHeadYaw = fHeadYaw;
        this.fvx = fvx;
        this.fvy = fvy;
        this.fvz = fvz;
        this.health = health;
        this.specialState = specialState;
        this.fireTicks = fireTicks;
        this.alive = alive;
        this.respawnNbt = respawnNbt;
        this.estimatedBytes = 104 + (respawnNbt != null ? Math.max(64, respawnNbt.sizeInBytes()) : 0);
    }

    public static EntityFrame capture(Entity entity, boolean includeFullNbt) {
        Vec3 pos = entity.position();
        Vec3 vel = entity.getDeltaMovement();
        float health = entity instanceof LivingEntity living ? living.getHealth() : -1.0f;
        // TNT: remaining fuse. Dropped items: stack size.
        int special = entity instanceof PrimedTnt tnt ? tnt.getFuse()
                : entity instanceof ItemEntity item ? item.getItem().getCount() : 0;
        short fireTicks = (short) Math.clamp(entity.getRemainingFireTicks(), 0, Short.MAX_VALUE);
        boolean alive = entity.isAlive() && !entity.isRemoved()
                && (!(entity instanceof LivingEntity living) || !living.isDeadOrDying());

        CompoundTag nbt = null;
        if (includeFullNbt && entity.level() instanceof ServerLevel serverLevel) {
            try {
                TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, serverLevel.registryAccess());
                entity.saveWithoutId(output);
                nbt = output.buildResult();
            } catch (Exception ignored) {
                nbt = null;
            }
        }

        // Wrap yaw/headYaw to [-180, 180] and clamp pitch to [-90, 90] so short quantization never overflows!
        float wrappedYaw = Mth.wrapDegrees(entity.getYRot());
        float clampedPitch = Math.clamp(entity.getXRot(), -90.0f, 90.0f);
        float wrappedHeadYaw = Mth.wrapDegrees(entity.getYHeadRot());

        Identifier typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        return new EntityFrame(
                entity.getUUID(),
                typeId,
                Math.round(pos.x * POS_SCALE),
                Math.round(pos.y * POS_SCALE),
                Math.round(pos.z * POS_SCALE),
                (short) Math.round(wrappedYaw * 64.0f),
                (short) Math.round(clampedPitch * 64.0f),
                (short) Math.round(wrappedHeadYaw * 64.0f),
                (int) Math.round(vel.x * VEL_SCALE),
                (int) Math.round(vel.y * VEL_SCALE),
                (int) Math.round(vel.z * VEL_SCALE),
                health,
                special,
                fireTicks,
                alive,
                nbt
        );
    }

    public UUID entityId() {
        return entityId;
    }

    public Identifier entityTypeId() {
        return entityTypeId;
    }

    public double x() {
        return fx / POS_SCALE;
    }

    public double y() {
        return fy / POS_SCALE;
    }

    public double z() {
        return fz / POS_SCALE;
    }

    public float yRot() {
        return fYaw / 64.0f;
    }

    public float xRot() {
        return fPitch / 64.0f;
    }

    public float yHeadRot() {
        return fHeadYaw / 64.0f;
    }

    public double vx() {
        return fvx / VEL_SCALE;
    }

    public double vy() {
        return fvy / VEL_SCALE;
    }

    public double vz() {
        return fvz / VEL_SCALE;
    }

    public float health() {
        return health;
    }

    public int specialState() {
        return specialState;
    }

    public int fireTicks() {
        return fireTicks;
    }

    public boolean alive() {
        return alive;
    }

    public boolean hasSamePoseAs(EntityFrame other) {
        return this.fx == other.fx
                && this.fy == other.fy
                && this.fz == other.fz
                && this.fYaw == other.fYaw
                && this.fPitch == other.fPitch
                && this.fHeadYaw == other.fHeadYaw
                && Float.compare(this.health, other.health) == 0
                && this.specialState == other.specialState
                && this.fireTicks == other.fireTicks
                && this.alive == other.alive;
    }

    public boolean hasRespawnNbt() {
        return respawnNbt != null;
    }

    @Nullable
    CompoundTag rawRespawnNbt() {
        return respawnNbt;
    }

    @Nullable
    public CompoundTag respawnNbt() {
        return respawnNbt != null ? respawnNbt.copy() : null;
    }

    public int estimatedBytes() {
        return estimatedBytes;
    }
}
