package com.chronofield.block;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.AnchorAccess;
import com.chronofield.core.EraRegion;
import com.chronofield.core.EraStorage;
import com.chronofield.core.MaterialLedger;
import com.chronofield.feature.EraShifting;
import com.chronofield.network.ModNetworking;
import com.chronofield.network.OpenEraScreenPayload;
import com.chronofield.registry.ModRegistry;
import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jetbrains.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The stored era, the progress of a running sweep and the materials it holds. Clients only ever get the region
 * and the outline switch; the sweep itself is {@link EraShifting}.
 */
public class EraShifterBlockEntity extends BlockEntity {
    private static final Codec<Map<Item, Integer>> CREDIT_CODEC =
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.INT);
    private static final Codec<List<BlockState>> PALETTE_CODEC = BlockState.CODEC.listOf();
    private static final int IDLE = -1;

    @Nullable private UUID owner;
    /** Placed by a Creative player: no materials are asked for. */
    private boolean creative;
    private EraRegion region = EraRegion.DEFAULT;
    private boolean outline;
    @Nullable private EraStorage<BlockState> era;
    /** The next position of a running sweep. */
    private int cursor = IDLE;
    private final MaterialLedger<Item> credit = new MaterialLedger<>();
    private long lastFailedStartTick = Long.MIN_VALUE;

    public EraShifterBlockEntity(BlockPos pos, BlockState state) {
        super(ModRegistry.ERA_SHIFTER_BE, pos, state);
    }

    public EraRegion region() {
        return region;
    }

    public boolean outline() {
        return outline;
    }

    public boolean creative() {
        return creative;
    }

    @Nullable
    public EraStorage<BlockState> era() {
        return era;
    }

    public MaterialLedger<Item> credit() {
        return credit;
    }

    public boolean sweeping() {
        return cursor != IDLE;
    }

    public int cursor() {
        return cursor;
    }

    public void setCursor(int next) {
        cursor = next;
        setChanged();
    }

    public void startSweep() {
        setCursor(0);
    }

    public void stopSweep() {
        setCursor(IDLE);
    }

    public void setPlacer(ServerPlayer player) {
        owner = player.getUUID();
        creative = player.hasInfiniteMaterials();
        setChanged();
    }

    public int maxRadius() {
        ChronoFieldConfig config = ChronoFieldConfig.get();
        return creative ? config.eraShifterMaxCreativeRadius : config.eraShifterMaxSurvivalRadius;
    }

    public int maxHeight() {
        return creative ? EraRegion.MAX_HEIGHT : EraRegion.MAX_HEIGHT / 2;
    }

    public boolean mayConfigure(ServerPlayer player) {
        boolean allowed = player.level().mayInteract(player, worldPosition) && AnchorAccess.mayConfigure(
                owner, player.getUUID(), player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER),
                ChronoFieldConfig.get().anchorOwnerOnly);
        if (!allowed) player.sendOverlayMessage(Component.translatable("message.chronofield.era_locked"));
        return allowed;
    }

    public void openScreenFor(ServerPlayer player) {
        if (!mayConfigure(player)) return;
        ModNetworking.sendToPlayer(player, new OpenEraScreenPayload(
                worldPosition, region, outline, era != null, sweeping(), maxRadius(), maxHeight()));
    }

    /** New region and outline switch. A different region forgets the stored era; a sweep keeps its region. */
    public void apply(EraRegion next, boolean showOutline) {
        next = next.limited(maxRadius(), maxHeight());
        if (!sweeping() && !next.equals(region)) {
            region = next;
            era = null;
        }
        outline = showOutline;
        setChanged();
        level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
    }

    /** Remembers what stands in the region now as the other era. */
    public void save(ServerPlayer player) {
        if (sweeping()) return;
        EraStorage<BlockState> snapshot = EraShifting.snapshot(player, this);
        if (snapshot == null) return;
        era = snapshot;
        setChanged();
        player.sendOverlayMessage(Component.translatable("message.chronofield.era_saved"));
    }

    public void shift(ServerLevel serverLevel) {
        long now = serverLevel.getGameTime();
        if (lastFailedStartTick != Long.MIN_VALUE && now - lastFailedStartTick < 20L) return;
        EraShifting.start(serverLevel, this);
        if (!sweeping()) {
            lastFailedStartTick = now;
        }
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, EraShifterBlockEntity be) {
        if (be.sweeping() && level instanceof ServerLevel serverLevel) EraShifting.tick(serverLevel, be);
    }

    @Override
    public void preRemoveSideEffects(BlockPos pos, BlockState state) {
        super.preRemoveSideEffects(pos, state);
        if (level instanceof ServerLevel serverLevel) EraShifting.dropCredit(serverLevel, this);
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        EraShifting.forget(this);
    }

    @Override
    public CompoundTag getUpdateTag(HolderGetter.Provider registries) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("Radius", region.radius());
        tag.putInt("Height", region.height());
        tag.putInt("Offset", region.offset());
        tag.putBoolean("Outline", outline);
        return tag;
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    /**
     * Stripped from the item Ctrl + pick block makes: a copied credit would be materials from nothing, and a full
     * era is too heavy for an inventory.
     */
    @Override
    public void removeComponentsFromTag(ValueOutput output) {
        output.discard("Palette");
        output.discard("Era");
        output.discard("Cursor");
        output.discard("Credit");
    }

    @Override
    protected void saveAdditional(ValueOutput output) {
        super.saveAdditional(output);
        if (owner != null) output.putString("Owner", owner.toString());
        output.putBoolean("Creative", creative);
        output.putInt("Radius", region.radius());
        output.putInt("Height", region.height());
        output.putInt("Offset", region.offset());
        output.putBoolean("Outline", outline);
        output.putInt("Cursor", cursor);
        if (era != null) {
            output.store("Palette", PALETTE_CODEC, era.palette());
            output.store("Era", Codec.BYTE_BUFFER, ByteBuffer.wrap(era.encode()));
        }
        if (!credit.isEmpty()) output.store("Credit", CREDIT_CODEC, credit.entries());
    }

    @Override
    protected void loadAdditional(ValueInput input) {
        super.loadAdditional(input);
        try {
            String stored = input.getStringOr("Owner", "");
            owner = stored.isEmpty() ? null : UUID.fromString(stored);
        } catch (IllegalArgumentException e) {
            owner = null;
        }
        creative = input.getBooleanOr("Creative", false);
        region = new EraRegion(input.getIntOr("Radius", EraRegion.DEFAULT.radius()),
                input.getIntOr("Height", EraRegion.DEFAULT.height()),
                input.getIntOr("Offset", EraRegion.DEFAULT.offset()));
        outline = input.getBooleanOr("Outline", false);
        era = input.read("Era", Codec.BYTE_BUFFER).map(buffer -> {
            byte[] bytes = new byte[buffer.remaining()];
            buffer.duplicate().get(bytes);
            return EraStorage.decode(input.read("Palette", PALETTE_CODEC).orElse(List.of()), bytes, region.volume());
        }).orElse(null);
        cursor = Math.clamp(input.getIntOr("Cursor", IDLE), IDLE, region.volume());
        credit.clear();
        input.read("Credit", CREDIT_CODEC).ifPresent(map -> map.forEach(credit::add));
    }
}
