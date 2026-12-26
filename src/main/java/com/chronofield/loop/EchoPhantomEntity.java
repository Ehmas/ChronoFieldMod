package com.chronofield.loop;

import com.chronofield.core.GateRecording;
import com.chronofield.mixin.TrapDoorBlockAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.InterpolationHandler;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.SteppedInterpolationHandler;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * Temporal Echo Phantom spawned during Loop mode playback.
 * Replays recorded player movements, crouches, swings, and redstone/door interactions
 * so the player can cooperate with their own past self (Braid / Talos Principle puzzles).
 */
public class EchoPhantomEntity extends Entity {
    private static final EntityDataAccessor<String> DATA_FIELD_ID =
            SynchedEntityData.defineId(EchoPhantomEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> DATA_SOURCE_NAME =
            SynchedEntityData.defineId(EchoPhantomEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Boolean> DATA_SWINGING =
            SynchedEntityData.defineId(EchoPhantomEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Float> DATA_LOOP_PROGRESS =
            SynchedEntityData.defineId(EchoPhantomEntity.class, EntityDataSerializers.FLOAT);
    private static final EntityDataAccessor<Integer> DATA_LAYER_INDEX =
            SynchedEntityData.defineId(EchoPhantomEntity.class, EntityDataSerializers.INT);

    private static final EntityDataAccessor<Component> DATA_STATUS =
            SynchedEntityData.defineId(EchoPhantomEntity.class, EntityDataSerializers.COMPONENT);
    private static final EntityDataAccessor<ItemStack> DATA_HELD_ITEM =
            SynchedEntityData.defineId(EchoPhantomEntity.class, EntityDataSerializers.ITEM_STACK);
    /** A Paradox twin: the player's own past few seconds, not a loop's echo. */
    private static final EntityDataAccessor<Boolean> DATA_PARADOX =
            SynchedEntityData.defineId(EchoPhantomEntity.class, EntityDataSerializers.BOOLEAN);

    /** A Chronometer Gate ghost: a picture only, labelled with its status text. */
    private static final EntityDataAccessor<Boolean> DATA_GATE_GHOST =
            SynchedEntityData.defineId(EchoPhantomEntity.class, EntityDataSerializers.BOOLEAN);

    private int lifetimeWithoutController = 0;
    private Item lastSyncedHeldItem = Items.AIR;
    /** What a Paradox twin strikes with: the enchanted weapon itself, not just its look. Server only. */
    private ItemStack weapon = ItemStack.EMPTY;

    public EchoPhantomEntity(EntityType<?> type, Level level) {
        super(type, level);
        this.noPhysics = false;
        this.setNoGravity(true);
    }

    @Override
    protected InterpolationHandler createInterpolationHandler() {
        // Positions are sent every tick; spread over a few, packets that arrive unevenly do not show as stutter
        return SteppedInterpolationHandler.create(this, 3);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(DATA_FIELD_ID, "");
        builder.define(DATA_SOURCE_NAME, "Echo");
        builder.define(DATA_SWINGING, false);
        builder.define(DATA_LOOP_PROGRESS, 0.0f);
        builder.define(DATA_LAYER_INDEX, 1);
        builder.define(DATA_STATUS, Component.empty());
        builder.define(DATA_HELD_ITEM, ItemStack.EMPTY);
        builder.define(DATA_PARADOX, false);
        builder.define(DATA_GATE_GHOST, false);
    }

    public boolean isParadoxTwin() {
        return this.entityData.get(DATA_PARADOX);
    }

    public void setParadoxTwin(boolean twin) {
        this.entityData.set(DATA_PARADOX, twin);
    }

    public boolean isGateGhost() {
        return this.entityData.get(DATA_GATE_GHOST);
    }

    public void makeGateGhost(Component label) {
        this.entityData.set(DATA_GATE_GHOST, true);
        this.noPhysics = true;
        setStatus(label);
    }

    /** Places a gate ghost; no movement, so it touches nothing on the way. */
    public void applyGhostPose(Vec3 at, GateRecording.Pose pose, Item held) {
        this.lifetimeWithoutController = 0;
        this.setPos(at);
        this.setYRot(pose.yRot());
        this.setXRot(pose.xRot());
        this.setYHeadRot(pose.yRot());
        this.setShiftKeyDown((pose.flags() & GateRecording.SNEAKING) != 0);
        this.setSprinting((pose.flags() & GateRecording.SPRINTING) != 0);
        this.setPose((pose.flags() & GateRecording.GLIDING) != 0 ? Pose.FALL_FLYING : Pose.STANDING);
        this.entityData.set(DATA_SWINGING, (pose.flags() & GateRecording.SWINGING) != 0);
        this.setHeldItem(held);
    }

    public void setWeapon(ItemStack weapon) {
        this.weapon = weapon;
        setHeldItem(weapon.getItem());
    }

    @Override
    public ItemStack getWeaponItem() {
        return this.weapon;
    }

    @Override
    public boolean shouldBeSaved() {
        // Echo phantoms are runtime projections driven from memory/field state; never persist orphans to disk
        return false;
    }

    public String getFieldId() {
        return this.entityData.get(DATA_FIELD_ID);
    }

    public void setFieldId(String fieldId) {
        this.entityData.set(DATA_FIELD_ID, fieldId == null ? "" : fieldId);
    }

    public String getSourcePlayerName() {
        return this.entityData.get(DATA_SOURCE_NAME);
    }

    public void setSourcePlayerName(String name) {
        this.entityData.set(DATA_SOURCE_NAME, name == null ? "Echo" : name);
    }

    public boolean isEchoSwinging() {
        return this.entityData.get(DATA_SWINGING);
    }

    /** Why this Ghost Worker is idle; empty while all is well. */
    public Component getStatus() {
        return this.entityData.get(DATA_STATUS);
    }

    public void setStatus(Component status) {
        this.entityData.set(DATA_STATUS, status);
    }

    public ItemStack getHeldItem() {
        return this.entityData.get(DATA_HELD_ITEM);
    }

    public void setHeldItem(Item item) {
        Item resolved = item != null ? item : Items.AIR;
        if (resolved == this.lastSyncedHeldItem) return;
        this.lastSyncedHeldItem = resolved;
        this.entityData.set(DATA_HELD_ITEM, resolved == Items.AIR ? ItemStack.EMPTY : new ItemStack(resolved));
    }

    public float getLoopProgress() {
        return this.entityData.get(DATA_LOOP_PROGRESS);
    }

    public int getLayerIndex() {
        return this.entityData.get(DATA_LAYER_INDEX);
    }

    public void setLayerIndex(int layerIndex) {
        this.entityData.set(DATA_LAYER_INDEX, Math.max(1, layerIndex));
    }

    /**
     * Driven each tick by LoopRecorder during playback.
     */
    public void applyEchoFrame(ServerLevel level, EchoFrame frame, float loopProgress) {
        this.lifetimeWithoutController = 0;

        Vec3 target = new Vec3(frame.x(), frame.y(), frame.z());
        Vec3 delta = target.subtract(this.position());
        if (delta.lengthSqr() > 16.0) {
            this.absSnapTo(frame.x(), frame.y(), frame.z(), frame.yRot(), frame.xRot());
        } else {
            this.setDeltaMovement(delta);
            this.move(MoverType.SELF, delta);
            this.setPos(frame.x(), frame.y(), frame.z());
            this.setYRot(frame.yRot());
            this.setXRot(frame.xRot());
            this.setYHeadRot(frame.yRot());
        }

        this.setShiftKeyDown(frame.sneaking());
        this.setSprinting(frame.sprinting());
        this.entityData.set(DATA_SWINGING, frame.swinging());
        this.entityData.set(DATA_LOOP_PROGRESS, loopProgress);
        this.setHeldItem(frame.heldItem());

        // Ensure pressure plates & tripwires under the EchoPhantom trigger cleanly
        this.applyEffectsFromBlocks();

        // Replay recorded block interaction (buttons, levers, doors, trapdoors)
        if (frame.interactedBlock() != null) {
            replayBlockInteraction(level, frame.interactedBlock());
        }

        // Subtle ethereal trail
        if (this.tickCount % 3 == 0) {
            level.sendParticles(
                    ParticleTypes.END_ROD,
                    this.getX(), this.getY() + 1.0, this.getZ(),
                    1, 0.15, 0.35, 0.15, 0.005
            );
        }
    }

    private void replayBlockInteraction(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) return;
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof ButtonBlock button) {
            button.press(state, level, pos, null);
        } else if (state.getBlock() instanceof LeverBlock lever) {
            lever.pull(state, level, pos, null);
        } else if (state.getBlock() instanceof DoorBlock door) {
            if (door.type().canOpenByHand()) {
                door.setOpen(this, level, state, pos, !door.isOpen(state));
            }
        } else if (state.getBlock() instanceof TrapDoorBlock trapDoor
                && ((TrapDoorBlockAccessor) trapDoor).chronofield$getType().canOpenByHand()) {
            if (state.hasProperty(TrapDoorBlock.OPEN)) {
                boolean open = !state.getValue(TrapDoorBlock.OPEN);
                level.setBlock(pos, state.setValue(TrapDoorBlock.OPEN, open), 10);
            }
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide()) {
            lifetimeWithoutController++;
            // Clean up orphaned echo phantoms if their field disappeared
            if (lifetimeWithoutController > 200) {
                this.discard();
            }
        }
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean canUsePortal(boolean allowPlayers) {
        return false;
    }

    @Override
    public boolean fireImmune() {
        return true;
    }

    @Override
    public boolean isIgnoringBlockTriggers() {
        // Loop echoes must press plates and trip wires as they walk; a gate ghost must not
        return isGateGhost();
    }

    @Override
    public boolean hurtServer(ServerLevel level, DamageSource source, float amount) {
        // Echo phantoms are intangible temporal projections
        return false;
    }

    @Override
    protected void readAdditionalSaveData(ValueInput input) {
        this.setFieldId(input.getStringOr("FieldId", ""));
        this.setSourcePlayerName(input.getStringOr("SourceName", "Echo"));
    }

    @Override
    protected void addAdditionalSaveData(ValueOutput output) {
        output.putString("FieldId", this.getFieldId());
        output.putString("SourceName", this.getSourcePlayerName());
    }

    @Nullable
    public static EchoPhantomEntity spawnForField(ServerLevel level, EntityType<EchoPhantomEntity> type, String fieldId, String playerName, int layerIndex, EchoFrame firstFrame) {
        EchoPhantomEntity echo = type.create(level, net.minecraft.world.entity.EntitySpawnReason.EVENT);
        if (echo == null) return null;
        echo.setFieldId(fieldId);
        echo.setSourcePlayerName(playerName);
        echo.setLayerIndex(layerIndex);
        echo.setHeldItem(firstFrame.heldItem());
        echo.absSnapTo(firstFrame.x(), firstFrame.y(), firstFrame.z(), firstFrame.yRot(), firstFrame.xRot());
        level.addFreshEntity(echo);
        return echo;
    }
}
