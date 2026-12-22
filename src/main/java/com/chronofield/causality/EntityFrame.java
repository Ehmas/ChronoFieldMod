package com.chronofield.causality;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;

/**
 * Compact per-tick entity snapshot using fixed-point quantization for coordinates and velocities.
 * Stores optional full NBT snapshot when an entity is first seen alive so destroyed entities
 * (exploded TNT, killed mobs, despawned items, landed falling blocks) can be causally restored during Rewind.
 * Captures compact animation, pose, game mode, hotbar slot, equipment (durability & hand/armor swaps),
 * and active status effects with reference-sharing so unchanged frames allocate zero extra arrays or ItemStack copies.
 */
public final class EntityFrame {
    // Fixed-point precision: 1/4096 block (~0.24mm)
    private static final double POS_SCALE = 4096.0;
    private static final double VEL_SCALE = 8192.0;

    public static final int ANIM_FLAG_USING_ITEM = 1;
    public static final int ANIM_FLAG_USED_OFFHAND = 1 << 1;
    public static final int ANIM_FLAG_AGGRESSIVE = 1 << 2;
    public static final int ANIM_FLAG_SWINGING = 1 << 3;
    public static final int ANIM_FLAG_SWING_OFFHAND = 1 << 4;

    public static final EquipmentSlot[] TRACKED_EQUIPMENT_SLOTS = {
            EquipmentSlot.MAINHAND,
            EquipmentSlot.OFFHAND,
            EquipmentSlot.FEET,
            EquipmentSlot.LEGS,
            EquipmentSlot.CHEST,
            EquipmentSlot.HEAD
    };

    public record EffectSnap(
            Holder<MobEffect> effect,
            int duration,
            int amplifier,
            boolean ambient,
            boolean visible,
            boolean showIcon
    ) {
        public MobEffectInstance toInstance() {
            return new MobEffectInstance(effect, duration, amplifier, ambient, visible, showIcon);
        }

        public boolean matches(MobEffectInstance inst) {
            return effect.equals(inst.getEffect())
                    && duration == inst.getDuration()
                    && amplifier == inst.getAmplifier()
                    && ambient == inst.isAmbient()
                    && visible == inst.isVisible()
                    && showIcon == inst.showIcon();
        }
    }

    private final UUID entityId;
    private final Identifier entityTypeId;
    private final long fx, fy, fz;
    private final short fYaw, fPitch, fHeadYaw, fBodyYaw;
    private final int fvx, fvy, fvz;
    private final float health;
    private final int specialState; // TNT fuse ticks, ItemEntity stack count, or WitherBoss invulnerable ticks
    private final short fireTicks;
    private final boolean alive;
    private final byte poseId;
    private final byte hurtTime;
    private final byte animFlags;
    private final byte swingProgress; // 0..100
    private final byte ironGolemAttackTick; // 0..20
    private final short useItemRemaining;
    private final float walkAnimPos;
    private final float walkAnimSpeed;
    private final byte gameModeId; // -1 unless non-spectator ServerPlayer
    private final byte selectedSlot; // -1 unless ServerPlayer
    @Nullable
    private final ItemStack[] equipment;
    @Nullable
    private final EffectSnap[] effects;
    @Nullable
    private final CompoundTag respawnNbt;
    private final int estimatedBytes;

    private EntityFrame(
            UUID entityId,
            Identifier entityTypeId,
            long fx, long fy, long fz,
            short fYaw, short fPitch, short fHeadYaw, short fBodyYaw,
            int fvx, int fvy, int fvz,
            float health,
            int specialState,
            short fireTicks,
            boolean alive,
            byte poseId,
            byte hurtTime,
            byte animFlags,
            byte swingProgress,
            byte ironGolemAttackTick,
            short useItemRemaining,
            float walkAnimPos,
            float walkAnimSpeed,
            byte gameModeId,
            byte selectedSlot,
            @Nullable ItemStack[] equipment,
            boolean equipmentShared,
            @Nullable EffectSnap[] effects,
            boolean effectsShared,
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
        this.fBodyYaw = fBodyYaw;
        this.fvx = fvx;
        this.fvy = fvy;
        this.fvz = fvz;
        this.health = health;
        this.specialState = specialState;
        this.fireTicks = fireTicks;
        this.alive = alive;
        this.poseId = poseId;
        this.hurtTime = hurtTime;
        this.animFlags = animFlags;
        this.swingProgress = swingProgress;
        this.ironGolemAttackTick = ironGolemAttackTick;
        this.useItemRemaining = useItemRemaining;
        this.walkAnimPos = walkAnimPos;
        this.walkAnimSpeed = walkAnimSpeed;
        this.gameModeId = gameModeId;
        this.selectedSlot = selectedSlot;
        this.equipment = equipment;
        this.effects = effects;
        this.respawnNbt = respawnNbt;

        int bytes = 136;
        if (equipment != null) bytes += equipmentShared ? 8 : 64 * equipment.length;
        if (effects != null) bytes += effectsShared ? 8 : 32 * effects.length;
        if (respawnNbt != null) bytes += Math.max(64, respawnNbt.sizeInBytes());
        this.estimatedBytes = bytes;
    }

    public static EntityFrame capture(Entity entity, boolean includeFullNbt) {
        return capture(entity, null, includeFullNbt);
    }

    public static EntityFrame capture(Entity entity, @Nullable EntityFrame prevFrame, boolean includeFullNbt) {
        Vec3 pos = entity.position();
        Vec3 vel = entity.getDeltaMovement();
        float health = -1.0f;
        int special = entity instanceof PrimedTnt tnt ? tnt.getFuse()
                : entity instanceof ItemEntity item ? item.getItem().getCount()
                : entity instanceof WitherBoss wither ? wither.getInvulnerableTicks() : 0;
        short fireTicks = (short) Math.clamp(entity.getRemainingFireTicks(), 0, Short.MAX_VALUE);
        boolean alive = entity.isAlive() && !entity.isRemoved();

        float bodyYaw = entity.getYRot();
        byte poseId = (byte) Math.clamp(entity.getPose().ordinal(), 0, Byte.MAX_VALUE);
        byte hurtTime = 0;
        byte animFlags = 0;
        byte swingProgress = 0;
        byte ironGolemAttackTick = 0;
        short useItemRemaining = 0;
        float walkAnimPos = 0.0f;
        float walkAnimSpeed = 0.0f;
        byte gameModeId = -1;
        byte selectedSlot = -1;
        ItemStack[] equipment = null;
        boolean equipmentShared = false;
        EffectSnap[] effects = null;
        boolean effectsShared = false;

        if (entity instanceof LivingEntity living) {
            health = living.getHealth();
            alive = alive && !living.isDeadOrDying();
            bodyYaw = living.yBodyRot;
            hurtTime = (byte) Math.clamp(living.hurtTime, 0, 127);
            walkAnimPos = living.walkAnimation.position();
            walkAnimSpeed = living.walkAnimation.speed();

            int flags = 0;
            if (living.isUsingItem()) {
                flags |= ANIM_FLAG_USING_ITEM;
                if (living.getUsedItemHand() == InteractionHand.OFF_HAND) {
                    flags |= ANIM_FLAG_USED_OFFHAND;
                }
                useItemRemaining = (short) Math.clamp(living.getUseItemRemainingTicks(), 0, Short.MAX_VALUE);
            }
            if (living instanceof Mob mob && mob.isAggressive()) {
                flags |= ANIM_FLAG_AGGRESSIVE;
            }
            if (living.isSwinging()) {
                flags |= ANIM_FLAG_SWINGING;
                var desc = living.getCurrentSwing();
                if (desc != null && desc.hand() == InteractionHand.OFF_HAND) {
                    flags |= ANIM_FLAG_SWING_OFFHAND;
                }
                swingProgress = (byte) Math.clamp(Math.round(living.getSwingAnimation(1.0f) * 100.0f), 0, 100);
            }
            animFlags = (byte) flags;

            if (living instanceof IronGolem golem) {
                ironGolemAttackTick = (byte) Math.clamp(golem.getAttackAnimationTick(), 0, 20);
            }

            if (living instanceof ServerPlayer sp) {
                GameType gm = sp.gameMode();
                if (gm != GameType.SPECTATOR) {
                    gameModeId = (byte) gm.getId();
                }
                selectedSlot = (byte) Math.clamp(sp.getInventory().getSelectedSlot(), 0, 8);
            }

            // Capture equipment with zero-allocation reference sharing when unchanged
            ItemStack[] prevEquip = prevFrame != null ? prevFrame.equipment : null;
            boolean anyEquip = false;
            boolean matchesPrevEquip = true;
            for (int i = 0; i < TRACKED_EQUIPMENT_SLOTS.length; i++) {
                ItemStack cur = living.getItemBySlot(TRACKED_EQUIPMENT_SLOTS[i]);
                if (!cur.isEmpty()) anyEquip = true;
                if (matchesPrevEquip) {
                    ItemStack prev = prevEquip != null ? prevEquip[i] : ItemStack.EMPTY;
                    if (!stacksMatchExact(cur, prev)) {
                        matchesPrevEquip = false;
                    }
                }
            }
            if (!anyEquip) {
                equipment = null;
            } else if (prevEquip != null && matchesPrevEquip) {
                equipment = prevEquip;
                equipmentShared = true;
            } else {
                equipment = new ItemStack[TRACKED_EQUIPMENT_SLOTS.length];
                for (int i = 0; i < TRACKED_EQUIPMENT_SLOTS.length; i++) {
                    ItemStack cur = living.getItemBySlot(TRACKED_EQUIPMENT_SLOTS[i]);
                    equipment[i] = cur.isEmpty() ? ItemStack.EMPTY : cur.copy();
                }
            }

            // Capture active status effects with zero-allocation reference sharing when unchanged
            Map<Holder<MobEffect>, MobEffectInstance> activeMap = living.getActiveEffectsMap();
            if (!activeMap.isEmpty()) {
                EffectSnap[] prevEffects = prevFrame != null ? prevFrame.effects : null;
                boolean matchesPrevEffects = prevEffects != null && prevEffects.length == activeMap.size();
                if (matchesPrevEffects) {
                    for (int i = 0; i < prevEffects.length; i++) {
                        MobEffectInstance cur = activeMap.get(prevEffects[i].effect());
                        if (cur == null || !prevEffects[i].matches(cur)) {
                            matchesPrevEffects = false;
                            break;
                        }
                    }
                }
                if (matchesPrevEffects) {
                    effects = prevEffects;
                    effectsShared = true;
                } else {
                    effects = new EffectSnap[activeMap.size()];
                    int idx = 0;
                    for (MobEffectInstance inst : activeMap.values()) {
                        effects[idx++] = new EffectSnap(
                                inst.getEffect(),
                                inst.getDuration(),
                                inst.getAmplifier(),
                                inst.isAmbient(),
                                inst.isVisible(),
                                inst.showIcon()
                        );
                    }
                }
            }
        }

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

        // Wrap yaw/headYaw/bodyYaw to [-180, 180] and clamp pitch to [-90, 90] so short quantization never overflows!
        float wrappedYaw = Mth.wrapDegrees(entity.getYRot());
        float clampedPitch = Math.clamp(entity.getXRot(), -90.0f, 90.0f);
        float wrappedHeadYaw = Mth.wrapDegrees(entity.getYHeadRot());
        float wrappedBodyYaw = Mth.wrapDegrees(bodyYaw);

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
                (short) Math.round(wrappedBodyYaw * 64.0f),
                (int) Math.round(vel.x * VEL_SCALE),
                (int) Math.round(vel.y * VEL_SCALE),
                (int) Math.round(vel.z * VEL_SCALE),
                health,
                special,
                fireTicks,
                alive,
                poseId,
                hurtTime,
                animFlags,
                swingProgress,
                ironGolemAttackTick,
                useItemRemaining,
                walkAnimPos,
                walkAnimSpeed,
                gameModeId,
                selectedSlot,
                equipment,
                equipmentShared,
                effects,
                effectsShared,
                nbt
        );
    }

    private static boolean stacksMatchExact(ItemStack a, ItemStack b) {
        if (a.isEmpty() && b.isEmpty()) return true;
        if (a.isEmpty() || b.isEmpty()) return false;
        return a.getCount() == b.getCount() && ItemStack.isSameItemSameComponents(a, b);
    }

    private static boolean equipArraysEqual(@Nullable ItemStack[] a, @Nullable ItemStack[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (!stacksMatchExact(a[i], b[i])) return false;
        }
        return true;
    }

    private static boolean effectArraysEqual(@Nullable EffectSnap[] a, @Nullable EffectSnap[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (!a[i].equals(b[i])) return false;
        }
        return true;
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

    public float yBodyRot() {
        return fBodyYaw / 64.0f;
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

    public byte poseId() {
        return poseId;
    }

    public byte hurtTime() {
        return hurtTime;
    }

    public byte animFlags() {
        return animFlags;
    }

    public boolean isUsingItem() {
        return (animFlags & ANIM_FLAG_USING_ITEM) != 0;
    }

    public boolean isUsedOffhand() {
        return (animFlags & ANIM_FLAG_USED_OFFHAND) != 0;
    }

    public boolean isAggressive() {
        return (animFlags & ANIM_FLAG_AGGRESSIVE) != 0;
    }

    public boolean isSwinging() {
        return (animFlags & ANIM_FLAG_SWINGING) != 0;
    }

    public byte swingProgress() {
        return swingProgress;
    }

    public byte ironGolemAttackTick() {
        return ironGolemAttackTick;
    }

    public short useItemRemaining() {
        return useItemRemaining;
    }

    public float walkAnimPos() {
        return walkAnimPos;
    }

    public float walkAnimSpeed() {
        return walkAnimSpeed;
    }

    public byte gameModeId() {
        return gameModeId;
    }

    public byte selectedSlot() {
        return selectedSlot;
    }

    @Nullable
    public ItemStack[] rawEquipment() {
        return equipment;
    }

    @Nullable
    public EffectSnap[] rawEffects() {
        return effects;
    }

    public boolean hasSamePoseAs(EntityFrame other) {
        return this.fx == other.fx
                && this.fy == other.fy
                && this.fz == other.fz
                && this.fYaw == other.fYaw
                && this.fPitch == other.fPitch
                && this.fHeadYaw == other.fHeadYaw
                && this.fBodyYaw == other.fBodyYaw
                && Float.compare(this.health, other.health) == 0
                && this.specialState == other.specialState
                && this.fireTicks == other.fireTicks
                && this.alive == other.alive
                && this.poseId == other.poseId
                && this.hurtTime == other.hurtTime
                && this.animFlags == other.animFlags
                && this.swingProgress == other.swingProgress
                && this.ironGolemAttackTick == other.ironGolemAttackTick
                && this.gameModeId == other.gameModeId
                && this.selectedSlot == other.selectedSlot
                && equipArraysEqual(this.equipment, other.equipment)
                && effectArraysEqual(this.effects, other.effects);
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
