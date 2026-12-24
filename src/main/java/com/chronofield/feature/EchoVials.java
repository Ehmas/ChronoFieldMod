package com.chronofield.feature;

import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.loop.EchoFrame;
import com.chronofield.loop.EchoPhantomEntity;
import com.chronofield.loop.WorkerAction;
import com.chronofield.loop.WorkerExecutor;
import com.chronofield.loop.WorkerRecordingCodec;
import com.chronofield.registry.ModRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.arrow.SpectralArrow;
import net.minecraft.world.item.BoneMealItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Portable Multi-Echo Bottle ("Echo Vial") engine:
 * - Up to 4 recorded 5-second tracks stored inside one vial item.
 * - Global cap of 4 simultaneous active clones per player.
 * - While a multi-clone vial (>1 tracks) is playing (or while any vial is recording), other vials are blocked.
 * - 1-clone vials (including re-using the same 1-clone vial) can overlap up to 4 active clones total.
 * - Worker-style actions draw materials/ammo/tools from the owner player's inventory and deposit drops
 *   directly into the owner's inventory (overflowing as dropped items at the OWNER's position).
 * - Survival cooldown: 10 seconds (200 ticks) per vial playback; Creative has zero cooldown.
 */
public final class EchoVials {
    public static final String DATA_KEY = "ChronoEchoVial";
    public static final String VIAL_ARROW_TAG = "chronofield_vial_arrow";

    public static final int MAX_SLOTS_PER_VIAL = 4;
    public static final int MAX_ACTIVE_CLONES_PER_PLAYER = 4;
    public static final int MAX_RECORD_TICKS = 100; // 5 seconds
    public static final int MAX_ACTIONS_PER_TRACK = 128;
    public static final int SURVIVAL_COOLDOWN_TICKS = 200; // 10 seconds
    private static final double MAX_ACTION_RANGE_SQ = 48.0 * 48.0;
    private static final double ATTACK_REACH = 4.5;
    private static final float MAX_ATTACK_DAMAGE = 20.0f;

    public record RecordedTrack(
            BlockPos originPos,
            int durationTicks,
            List<EchoFrame> frames,
            Map<Integer, List<WorkerAction>> actions
    ) {}

    private static final class RecordingSession {
        final ResourceKey<Level> dimension;
        final UUID vialId;
        final BlockPos originPos;
        final List<EchoFrame> frames = new ArrayList<>(MAX_RECORD_TICKS);
        final Map<Integer, List<WorkerAction>> actions = new HashMap<>();
        int actionCount = 0;
        int cursorTick = 0;
        @Nullable BlockPos pendingInteraction;

        RecordingSession(ResourceKey<Level> dimension, UUID vialId, BlockPos originPos) {
            this.dimension = dimension;
            this.vialId = vialId;
            this.originPos = originPos.immutable();
        }
    }

    private static final class ActiveClone {
        final ResourceKey<Level> dimension;
        final UUID vialId;
        final int sourceSlotCount;
        final int layerIndex;
        final BlockPos offset;
        final RecordedTrack track;
        UUID echoEntityId;
        int cursorTick = 0;

        ActiveClone(ResourceKey<Level> dimension, UUID vialId, int sourceSlotCount, int layerIndex,
                    BlockPos offset, RecordedTrack track, UUID echoEntityId) {
            this.dimension = dimension;
            this.vialId = vialId;
            this.sourceSlotCount = sourceSlotCount;
            this.layerIndex = layerIndex;
            this.offset = offset;
            this.track = track;
            this.echoEntityId = echoEntityId;
        }
    }

    private static final Map<UUID, RecordingSession> RECORDINGS = new LinkedHashMap<>();
    private static final Map<UUID, List<ActiveClone>> ACTIVE_CLONES = new LinkedHashMap<>();
    private static final Map<UUID, Map<UUID, Long>> COOLDOWNS = new HashMap<>();
    private record ClearConfirm(UUID vialId, long expiresAtTick) {}
    private static final Map<UUID, ClearConfirm> CLEAR_CONFIRM_UNTIL = new HashMap<>();
    private static boolean executingCloneAction = false;

    private EchoVials() {}

    /**
     * Pure concurrency checker for unit tests & runtime validation.
     * Rules:
     * - Hard cap of 4 active clones per player.
     * - If any running clone belongs to a multi-clone vial (>1 tracks), block new vials.
     * - If the requested vial has >1 tracks and any clone is running, block it.
     * - 1-clone vials (same or different) may coexist up to 4 total clones.
     */
    public static boolean canStartPlayback(List<Integer> runningSourceSlotCounts, int requestedSlotCount) {
        if (requestedSlotCount <= 0 || requestedSlotCount > MAX_SLOTS_PER_VIAL) return false;
        int activeCount = runningSourceSlotCounts.size();
        if (activeCount + requestedSlotCount > MAX_ACTIVE_CLONES_PER_PLAYER) return false;
        if (activeCount == 0) return true;
        if (requestedSlotCount > 1) return false;
        for (int count : runningSourceSlotCounts) {
            if (count > 1) return false;
        }
        return true;
    }

    public static boolean isExecutingCloneAction() {
        return executingCloneAction;
    }

    public static boolean isRecording(UUID playerId) {
        return RECORDINGS.containsKey(playerId);
    }

    public static int activeCloneCount(UUID playerId) {
        List<ActiveClone> list = ACTIVE_CLONES.get(playerId);
        return list == null ? 0 : list.size();
    }

    // ---- Vial Item NBT Helpers ----

    @Nullable
    public static UUID getVialId(ItemStack stack) {
        CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom == null) return null;
        CompoundTag root = custom.copyTag();
        if (!root.contains(DATA_KEY)) return null;
        CompoundTag vialTag = root.getCompoundOrEmpty(DATA_KEY);
        String raw = vialTag.getStringOr("VialId", "");
        if (raw.isEmpty()) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static UUID getOrCreateVialId(ItemStack stack) {
        UUID existing = getVialId(stack);
        if (existing != null) return existing;
        UUID created = UUID.randomUUID();
        CustomData.update(DataComponents.CUSTOM_DATA, stack, root -> {
            CompoundTag vialTag = root.getCompoundOrEmpty(DATA_KEY).copy();
            vialTag.putString("VialId", created.toString());
            root.put(DATA_KEY, vialTag);
        });
        return created;
    }

    public static int getTrackCount(ItemStack stack) {
        CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom == null) return 0;
        CompoundTag root = custom.copyTag();
        if (!root.contains(DATA_KEY)) return 0;
        return Math.min(MAX_SLOTS_PER_VIAL, root.getCompoundOrEmpty(DATA_KEY).getListOrEmpty("Tracks").size());
    }

    public static List<RecordedTrack> readTracks(ItemStack stack) {
        CustomData custom = stack.get(DataComponents.CUSTOM_DATA);
        if (custom == null) return List.of();
        CompoundTag root = custom.copyTag();
        if (!root.contains(DATA_KEY)) return List.of();
        ListTag list = root.getCompoundOrEmpty(DATA_KEY).getListOrEmpty("Tracks");
        int count = Math.min(MAX_SLOTS_PER_VIAL, list.size());
        List<RecordedTrack> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            CompoundTag t = list.getCompoundOrEmpty(i);
            BlockPos origin = BlockPos.of(t.getLongOr("Origin", 0L));
            List<EchoFrame> frames = WorkerRecordingCodec.decodeFrames(t.getLongArray("Frames").orElse(new long[0]));
            frames.removeIf(java.util.Objects::isNull);
            if (frames.size() > MAX_RECORD_TICKS) {
                frames = new ArrayList<>(frames.subList(0, MAX_RECORD_TICKS));
            }
            WorkerRecordingCodec.applyHeldItems(frames, t.getListOrEmpty("HeldItems"));
            int duration = Math.clamp(t.getIntOr("Duration", frames.size()), 1, MAX_RECORD_TICKS);
            if (frames.isEmpty()) continue;

            Map<Integer, List<WorkerAction>> actions = new HashMap<>();
            ListTag actionList = t.getListOrEmpty("Actions");
            int loaded = 0;
            for (int a = 0; a < actionList.size() && loaded < MAX_ACTIONS_PER_TRACK; a++) {
                CompoundTag aTag = actionList.getCompoundOrEmpty(a);
                int tick = aTag.getIntOr("Tick", -1);
                if (tick < 0 || tick >= duration) continue;
                actions.computeIfAbsent(tick, k -> new ArrayList<>(1))
                        .add(WorkerRecordingCodec.decodeAction(aTag));
                loaded++;
            }
            result.add(new RecordedTrack(origin, duration, frames, actions));
        }
        return result;
    }

    private static boolean appendTrackToStack(ItemStack stack, RecordingSession session) {
        if (session.frames.isEmpty()) return false;
        CompoundTag encoded = new CompoundTag();
        encoded.putLong("Origin", session.originPos.asLong());
        encoded.putInt("Duration", Math.min(MAX_RECORD_TICKS, session.frames.size()));
        encoded.putLongArray("Frames", WorkerRecordingCodec.encodeFrames(session.frames));
        ListTag heldItems = WorkerRecordingCodec.encodeHeldItems(session.frames);
        if (!heldItems.isEmpty()) encoded.put("HeldItems", heldItems);
        ListTag actions = new ListTag();
        session.actions.forEach((tick, list) -> {
            for (WorkerAction action : list) {
                actions.add(WorkerRecordingCodec.encodeAction(tick, action));
            }
        });
        encoded.put("Actions", actions);

        final boolean[] added = {false};
        CustomData.update(DataComponents.CUSTOM_DATA, stack, root -> {
            CompoundTag vialTag = root.getCompoundOrEmpty(DATA_KEY).copy();
            vialTag.putString("VialId", session.vialId.toString());
            ListTag tracks = vialTag.getListOrEmpty("Tracks").copy();
            if (tracks.size() < MAX_SLOTS_PER_VIAL) {
                tracks.add(encoded);
                vialTag.put("Tracks", tracks);
                root.put(DATA_KEY, vialTag);
                added[0] = true;
            }
        });
        return added[0];
    }

    public static void clearTracks(ItemStack stack) {
        CustomData.update(DataComponents.CUSTOM_DATA, stack, root -> {
            if (!root.contains(DATA_KEY)) return;
            CompoundTag vialTag = root.getCompoundOrEmpty(DATA_KEY).copy();
            vialTag.remove("Tracks");
            root.put(DATA_KEY, vialTag);
        });
    }

    // ---- Player Controls ----

    public static void handleSneakUse(ServerPlayer player, ItemStack stack) {
        if (player.isSpectator() || !player.isAlive()) return;
        UUID playerId = player.getUUID();
        if (RECORDINGS.containsKey(playerId)) {
            finishRecording(player);
            return;
        }
        int trackCount = getTrackCount(stack);
        if (trackCount >= MAX_SLOTS_PER_VIAL) {
            UUID vialId = getOrCreateVialId(stack);
            long now = player.level().getGameTime();
            ClearConfirm confirm = CLEAR_CONFIRM_UNTIL.get(playerId);
            if (confirm != null && confirm.vialId().equals(vialId) && now <= confirm.expiresAtTick()) {
                CLEAR_CONFIRM_UNTIL.remove(playerId);
                clearTracks(stack);
                player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
                        SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.8f, 0.6f);
                player.sendOverlayMessage(Component.translatable("message.chronofield.vial_cleared"));
            } else {
                CLEAR_CONFIRM_UNTIL.put(playerId, new ClearConfirm(vialId, now + 40L));
                player.sendOverlayMessage(Component.translatable("message.chronofield.vial_full_confirm"));
            }
            return;
        }
        startRecording(player, stack);
    }

    public static boolean startRecording(ServerPlayer player, ItemStack stack) {
        UUID playerId = player.getUUID();
        if (RECORDINGS.containsKey(playerId)) return false;
        if (getTrackCount(stack) >= MAX_SLOTS_PER_VIAL) return false;
        UUID vialId = getOrCreateVialId(stack);
        RECORDINGS.put(playerId, new RecordingSession(player.level().dimension(), vialId, player.blockPosition()));
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.PLAYERS, 0.8f, 1.35f);
        player.sendOverlayMessage(Component.translatable("message.chronofield.vial_rec_start",
                getTrackCount(stack) + 1, MAX_SLOTS_PER_VIAL, MAX_RECORD_TICKS / 20));
        return true;
    }

    public static boolean finishRecording(ServerPlayer player) {
        RecordingSession session = RECORDINGS.remove(player.getUUID());
        if (session == null) return false;
        ItemStack vial = findVialInInventory(player, session.vialId);
        if (vial.isEmpty()) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.vial_lost"));
            return false;
        }
        if (!appendTrackToStack(vial, session)) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.vial_full"));
            return false;
        }
        int total = getTrackCount(vial);
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.9f, 1.5f);
        player.sendOverlayMessage(Component.translatable("message.chronofield.vial_rec_saved", total, MAX_SLOTS_PER_VIAL));
        return true;
    }

    public static boolean tryPlayVial(ServerPlayer player, ItemStack stack) {
        if (player.isSpectator() || !player.isAlive()) return false;
        UUID playerId = player.getUUID();
        if (RECORDINGS.containsKey(playerId)) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.vial_busy"));
            return false;
        }
        List<RecordedTrack> tracks = readTracks(stack);
        if (tracks.isEmpty()) {
            player.sendOverlayMessage(Component.translatable("message.chronofield.vial_empty"));
            return false;
        }
        UUID vialId = getOrCreateVialId(stack);
        ServerLevel level = player.level();
        ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
        if (mgr != null && !player.isCreative()) {
            var resolved = mgr.resolveAt(player.getX(), player.getY() + player.getBbHeight() * 0.5, player.getZ(), player);
            if (resolved.primaryField() != null && !resolved.primaryField().isPlayerExempt(player)
                    && resolved.effectiveScale() <= 0.0) {
                player.sendOverlayMessage(Component.translatable("message.chronofield.vial_busy"));
                return false;
            }
        }
        long now = level.getGameTime();

        // Survival 10s cooldown per vial (Creative has 0 cooldown)
        if (!player.isCreative()) {
            Map<UUID, Long> perVial = COOLDOWNS.get(playerId);
            if (perVial != null) {
                Long readyAt = perVial.get(vialId);
                if (readyAt != null && now < readyAt) {
                    String secs = String.format(Locale.ROOT, "%.1f", (readyAt - now) / 20.0);
                    player.sendOverlayMessage(Component.translatable("message.chronofield.vial_cooldown", secs));
                    return false;
                }
            }
        }

        List<ActiveClone> running = ACTIVE_CLONES.computeIfAbsent(playerId, k -> new ArrayList<>(MAX_ACTIVE_CLONES_PER_PLAYER));
        List<Integer> runningSlotCounts = new ArrayList<>(running.size());
        for (ActiveClone c : running) {
            runningSlotCounts.add(c.sourceSlotCount);
        }
        int requestedCount = tracks.size();
        if (!canStartPlayback(runningSlotCounts, requestedCount)) {
            if (running.size() + requestedCount > MAX_ACTIVE_CLONES_PER_PLAYER) {
                player.sendOverlayMessage(Component.translatable("message.chronofield.vial_max_clones", MAX_ACTIVE_CLONES_PER_PLAYER));
            } else {
                player.sendOverlayMessage(Component.translatable("message.chronofield.vial_busy"));
            }
            return false;
        }

        BlockPos playerPos = player.blockPosition();
        int spawned = 0;
        for (int i = 0; i < requestedCount; i++) {
            RecordedTrack track = tracks.get(i);
            BlockPos offset = playerPos.subtract(track.originPos());
            EchoFrame first = offsetFrame(track.frames().getFirst(), offset);
            int layer = Math.clamp(running.size() + 1, 1, 4);
            EchoPhantomEntity echo = EchoPhantomEntity.spawnForField(
                    level, ModRegistry.ECHO_PHANTOM_ENTITY, "vial_" + vialId,
                    player.getName().getString(), layer, first);
            if (echo == null) continue;
            echo.setParadoxTwin(false);
            running.add(new ActiveClone(level.dimension(), vialId, requestedCount, layer, offset, track, echo.getUUID()));
            spawned++;
        }
        if (spawned == 0) return false;

        if (!player.isCreative()) {
            COOLDOWNS.computeIfAbsent(playerId, k -> new HashMap<>(4))
                    .put(vialId, now + SURVIVAL_COOLDOWN_TICKS);
        }
        level.playSound(null, player.getX(), player.getY(), player.getZ(),
                SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 0.9f, 1.25f);
        level.sendParticles(ParticleTypes.END_ROD, player.getX(), player.getY() + 1.0, player.getZ(),
                12, 0.3, 0.5, 0.3, 0.04);
        player.sendOverlayMessage(Component.translatable("message.chronofield.vial_playing", spawned));
        return true;
    }

    private static ItemStack findVialInInventory(ServerPlayer player, UUID vialId) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack candidate = inv.getItem(i);
            if (!candidate.isEmpty() && candidate.is(ModRegistry.ECHO_VIAL_ITEM) && vialId.equals(getVialId(candidate))) {
                return candidate;
            }
        }
        ItemStack offhand = player.getOffhandItem();
        if (!offhand.isEmpty() && offhand.is(ModRegistry.ECHO_VIAL_ITEM) && vialId.equals(getVialId(offhand))) {
            return offhand;
        }
        return ItemStack.EMPTY;
    }

    private static EchoFrame offsetFrame(EchoFrame f, BlockPos offset) {
        if (offset.equals(BlockPos.ZERO)) return f;
        BlockPos interacted = f.interactedBlock() != null ? f.interactedBlock().offset(offset) : null;
        return new EchoFrame(
                f.x() + offset.getX(), f.y() + offset.getY(), f.z() + offset.getZ(),
                f.yRot(), f.xRot(), f.sneaking(), f.sprinting(), f.swinging(), interacted, f.heldItem()
        );
    }

    // ---- Recording Action Hooks (Zero-Cost When Not Recording) ----

    public static void recordAction(@Nullable ServerPlayer player, WorkerAction action) {
        if (player == null || executingCloneAction || RECORDINGS.isEmpty()) return;
        RecordingSession session = RECORDINGS.get(player.getUUID());
        if (session == null || session.dimension != player.level().dimension()) return;
        if (session.actionCount >= MAX_ACTIONS_PER_TRACK) return;
        session.actions.computeIfAbsent(session.cursorTick, k -> new ArrayList<>(1)).add(action);
        session.actionCount++;
    }

    public static void recordInteraction(@Nullable ServerPlayer player, BlockPos pos) {
        if (player == null || executingCloneAction || RECORDINGS.isEmpty()) return;
        RecordingSession session = RECORDINGS.get(player.getUUID());
        if (session == null || session.dimension != player.level().dimension()) return;
        session.pendingInteraction = pos.immutable();
    }

    // ---- Server Tick ----

    public static void tick(MinecraftServer server) {
        if (RECORDINGS.isEmpty() && ACTIVE_CLONES.isEmpty()) return;

        // 1. Advance active recordings
        if (!RECORDINGS.isEmpty()) {
            List<UUID> completed = null;
            for (Map.Entry<UUID, RecordingSession> entry : RECORDINGS.entrySet()) {
                UUID playerId = entry.getKey();
                RecordingSession session = entry.getValue();
                ServerPlayer player = server.getPlayerList().getPlayer(playerId);
                if (player == null || !player.isAlive() || player.isSpectator()
                        || player.level().dimension() != session.dimension) {
                    if (completed == null) completed = new ArrayList<>(2);
                    completed.add(playerId);
                    continue;
                }
                session.frames.add(new EchoFrame(
                        player.getX(), player.getY(), player.getZ(),
                        player.getYRot(), player.getXRot(),
                        player.isShiftKeyDown(),
                        player.isSprinting(),
                        player.isSwinging(),
                        session.pendingInteraction,
                        player.getMainHandItem().getItem()
                ));
                session.pendingInteraction = null;
                session.cursorTick++;
                if (session.cursorTick >= MAX_RECORD_TICKS) {
                    if (completed == null) completed = new ArrayList<>(2);
                    completed.add(playerId);
                }
            }
            if (completed != null) {
                for (UUID playerId : completed) {
                    ServerPlayer player = server.getPlayerList().getPlayer(playerId);
                    if (player != null && player.isAlive() && !player.isSpectator()) {
                        finishRecording(player);
                    } else {
                        RECORDINGS.remove(playerId);
                    }
                }
            }
        }

        // 2. Advance active clones
        if (!ACTIVE_CLONES.isEmpty()) {
            Iterator<Map.Entry<UUID, List<ActiveClone>>> mapIt = ACTIVE_CLONES.entrySet().iterator();
            while (mapIt.hasNext()) {
                Map.Entry<UUID, List<ActiveClone>> entry = mapIt.next();
                UUID ownerId = entry.getKey();
                List<ActiveClone> clones = entry.getValue();
                ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
                if (owner == null || !owner.isAlive() || owner.isSpectator()) {
                    despawnClones(server, clones);
                    mapIt.remove();
                    continue;
                }
                ServerLevel level = owner.level();
                Iterator<ActiveClone> cloneIt = clones.iterator();
                while (cloneIt.hasNext()) {
                    ActiveClone clone = cloneIt.next();
                    if (level.dimension() != clone.dimension || clone.cursorTick >= clone.track.durationTicks()
                            || clone.cursorTick >= clone.track.frames().size()
                            || !owner.isAlive() || owner.isSpectator()
                            || com.chronofield.watch.PocketWatchRewinder.isRewinding(ownerId)) {
                        despawnOne(level, clone.echoEntityId);
                        cloneIt.remove();
                        continue;
                    }
                    EchoFrame rawFrame = clone.track.frames().get(clone.cursorTick);
                    if (rawFrame == null) {
                        clone.cursorTick++;
                        continue;
                    }
                    EchoFrame frame = offsetFrame(rawFrame, clone.offset);
                    if (frame.interactedBlock() != null) {
                        BlockPos ip = frame.interactedBlock();
                        if (!owner.mayBuild() || !level.mayInteract(owner, ip)
                                || !level.getWorldBorder().isWithinBounds(ip)
                                || ip.distToCenterSqr(owner.getX(), owner.getY(), owner.getZ()) > MAX_ACTION_RANGE_SQ
                                || ChronoFieldManager.get(level).isInEphemeralLoopAt(ip.getX() + 0.5, ip.getY() + 0.5, ip.getZ() + 0.5)) {
                            frame = new EchoFrame(frame.x(), frame.y(), frame.z(), frame.yRot(), frame.xRot(),
                                    frame.sneaking(), frame.sprinting(), frame.swinging(), null, frame.heldItem());
                        }
                    }
                    EchoPhantomEntity echo = resolveEcho(level, clone.echoEntityId);
                    if (echo == null) {
                        echo = EchoPhantomEntity.spawnForField(level, ModRegistry.ECHO_PHANTOM_ENTITY,
                                "vial_" + clone.vialId, owner.getName().getString(), clone.layerIndex, frame);
                        if (echo == null) {
                            cloneIt.remove();
                            continue;
                        }
                        clone.echoEntityId = echo.getUUID();
                    }
                    float progress = (float) clone.cursorTick / Math.max(1, clone.track.durationTicks());
                    echo.applyEchoFrame(level, frame, progress);

                    List<WorkerAction> actions = clone.track.actions().get(clone.cursorTick);
                    if (actions != null) {
                        executingCloneAction = true;
                        try {
                            for (WorkerAction action : actions) {
                                if (!owner.isAlive() || owner.isSpectator()
                                        || com.chronofield.watch.PocketWatchRewinder.isRewinding(ownerId)) {
                                    break;
                                }
                                performForOwner(level, owner, clone.offset, action);
                            }
                        } finally {
                            executingCloneAction = false;
                        }
                    }

                    clone.cursorTick++;
                }
                if (clones.isEmpty()) {
                    mapIt.remove();
                }
            }
        }
    }

    // ---- Inventory-Backed Worker Execution (Owner Inventory + Drops at Owner Position!) ----

    private static void performForOwner(ServerLevel level, ServerPlayer owner, BlockPos offset, WorkerAction action) {
        BlockPos pos = action.pos().offset(offset);
        if (!level.isLoaded(pos) || !level.getWorldBorder().isWithinBounds(pos)) return;
        if (pos.distToCenterSqr(owner.getX(), owner.getY(), owner.getZ()) > MAX_ACTION_RANGE_SQ) return;
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        if (manager.isInEphemeralLoopAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)) return;

        switch (action.kind()) {
            case BREAK -> breakForOwner(level, owner, pos, action);
            case PLACE -> placeForOwner(level, owner, pos, action);
            case ATTACK -> attackForOwner(level, owner, offset, pos, action);
            case SHOOT -> shootForOwner(level, owner, offset, action);
            case INTERACT -> interactForOwner(level, owner, pos, action);
        }
    }

    private static void giveOrDropAtOwner(ServerLevel level, ServerPlayer owner, ItemStack stack) {
        if (stack.isEmpty()) return;
        ItemStack copy = stack.copy();
        owner.getInventory().add(copy);
        if (!copy.isEmpty()) {
            ItemEntity drop = new ItemEntity(level, owner.getX(), owner.getY() + 0.25, owner.getZ(), copy);
            drop.setDefaultPickUpDelay();
            drop.addTag(ChronoFieldTags.PLAYER_DROP);
            level.addFreshEntity(drop);
        }
        owner.containerMenu.sendAllDataToRemote();
    }

    private static void breakForOwner(ServerLevel level, ServerPlayer owner, BlockPos pos, WorkerAction action) {
        if (!owner.mayBuild() || !level.mayInteract(owner, pos)) return;
        BlockState current = level.getBlockState(pos);
        Block block = current.getBlock();
        float destroySpeed = current.getDestroySpeed(level, pos);
        if (block != action.before().getBlock() || !WorkerExecutor.isWorkable(current) || destroySpeed < 0) return;

        if (block instanceof CropBlock crop && crop.isMaxAge(action.before()) && !crop.isMaxAge(current)) return;
        if (block instanceof NetherWartBlock && current.getValue(NetherWartBlock.AGE) < action.before().getValue(NetherWartBlock.AGE)) return;
        if (block instanceof CocoaBlock && current.getValue(CocoaBlock.AGE) < action.before().getValue(CocoaBlock.AGE)) return;

        ItemStack tool = findTool(owner.getInventory(), current, action.item());
        if (!owner.isCreative() && current.requiresCorrectToolForDrops() && !tool.isCorrectToolForDrops(current)) {
            return;
        }

        List<ItemStack> drops = owner.isCreative()
                ? List.of()
                : Block.getDrops(current, level, pos, null, owner, tool);
        if (!level.destroyBlock(pos, false)) return;
        for (ItemStack drop : drops) {
            giveOrDropAtOwner(level, owner, drop);
        }
        if (!owner.isCreative() && tool.isDamageableItem() && destroySpeed > 0) {
            tool.hurtAndBreak(1, level, owner, broken -> {});
            owner.containerMenu.sendAllDataToRemote();
        }
        ChronoFieldManager.get(level).forgetHistoryAt(pos);
    }

    private static void placeForOwner(ServerLevel level, ServerPlayer owner, BlockPos pos, WorkerAction action) {
        if (!owner.mayBuild() || !level.mayInteract(owner, pos)) return;
        BlockState current = level.getBlockState(pos);
        BlockState state = action.after();
        if (action.item() == Items.AIR || !WorkerExecutor.isWorkable(state) || state.getBlock().asItem() != action.item()) {
            return;
        }
        boolean stacking = action.before().is(state.getBlock());
        if (stacking ? current != action.before() : !current.canBeReplaced()) return;

        if (state.hasProperty(BlockStateProperties.WATERLOGGED)) {
            state = state.setValue(BlockStateProperties.WATERLOGGED, current.getFluidState().is(Fluids.WATER));
        }
        state = Block.updateFromNeighbourShapes(state, level, pos);
        if (state.isAir() || !state.canSurvive(level, pos) || !level.isUnobstructed(state, pos, CollisionContext.empty())) {
            return;
        }

        if (owner.isCreative()) {
            if (!level.setBlock(pos, state, Block.UPDATE_ALL)) return;
            WorkerExecutor.playPlaceSound(level, pos, state);
            ChronoFieldManager.get(level).forgetHistoryAt(pos);
            return;
        }

        Inventory inv = owner.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack slot = inv.getItem(i);
            if (slot.isEmpty() || !slot.is(action.item())) continue;
            if (!level.setBlock(pos, state, Block.UPDATE_ALL)) return;
            inv.removeItem(i, 1);
            owner.containerMenu.sendAllDataToRemote();
            WorkerExecutor.playPlaceSound(level, pos, state);
            ChronoFieldManager.get(level).forgetHistoryAt(pos);
            return;
        }
    }

    private static void attackForOwner(ServerLevel level, ServerPlayer owner, BlockPos offset, BlockPos aimPos, WorkerAction action) {
        Vec3 rawOrigin = action.origin();
        EntityType<?> victim = action.victim();
        if (rawOrigin == null || victim == null || !Float.isFinite(action.damage()) || action.damage() <= 0.0f) return;
        Vec3 origin = rawOrigin.add(offset.getX(), offset.getY(), offset.getZ());
        boolean monster = victim.getCategory() == MobCategory.MONSTER;
        Vec3 aim = Vec3.atCenterOf(aimPos);

        LivingEntity target = null;
        for (LivingEntity candidate : level.getEntitiesOfClass(LivingEntity.class,
                new AABB(origin, origin).inflate(ATTACK_REACH),
                e -> isValidVialTarget(owner, e) && (e.getType() == victim || (monster && e instanceof Enemy)))) {
            if (!WorkerExecutor.inSight(level, origin, candidate)) continue;
            if (target == null || candidate.distanceToSqr(aim) < target.distanceToSqr(aim)) {
                target = candidate;
            }
        }
        if (target == null) return;

        ItemStack weapon = ItemStack.EMPTY;
        if (!owner.isCreative() && action.item() != Items.AIR) {
            weapon = findItem(owner.getInventory(), action.item());
            if (weapon.isEmpty()) return;
        }

        float dmg = Math.min(MAX_ATTACK_DAMAGE, action.damage());
        if (!target.hurtServer(level, level.damageSources().playerAttack(owner), dmg)) return;
        if (!owner.isCreative() && weapon.isDamageableItem()) {
            weapon.hurtAndBreak(1, level, owner, broken -> {});
            owner.containerMenu.sendAllDataToRemote();
        }
        if (!target.isAlive()) {
            ChronoFieldManager.get(level).forgetHistoryAt(target.blockPosition());
        }
    }

    private static boolean isValidVialTarget(ServerPlayer owner, LivingEntity candidate) {
        if (!candidate.isAlive() || candidate == owner) return false;
        if (candidate instanceof ServerPlayer other) {
            return !other.isSpectator() && !other.isCreative() && owner.canHarmPlayer(other);
        }
        return WorkerExecutor.isFairGame(candidate);
    }

    private static void shootForOwner(ServerLevel level, ServerPlayer owner, BlockPos offset, WorkerAction action) {
        Vec3 rawOrigin = action.origin();
        Vec3 velocity = action.velocity();
        if (rawOrigin == null || velocity == null || velocity.lengthSqr() <= 1.0E-4) return;
        Vec3 origin = rawOrigin.add(offset.getX(), offset.getY(), offset.getZ());

        Item bowItem = action.item() != Items.AIR ? action.item() : Items.BOW;
        Item preferredAmmo = action.ammo() != Items.AIR ? action.ammo() : Items.ARROW;
        ItemStack bowSnapshot;
        ItemStack pickupStack;

        if (owner.isCreative()) {
            bowSnapshot = new ItemStack(bowItem);
            pickupStack = new ItemStack(preferredAmmo);
        } else {
            Inventory inv = owner.getInventory();
            ItemStack bow = findItem(inv, bowItem);
            if (bow.isEmpty()) return;
            int arrowSlot = findArrowSlot(inv, preferredAmmo);
            if (arrowSlot < 0) return;
            ItemStack consumed = inv.removeItem(arrowSlot, 1);
            if (consumed.isEmpty()) return;
            bowSnapshot = bow.copy();
            pickupStack = consumed.copyWithCount(1);
            if (bow.isDamageableItem()) {
                bow.hurtAndBreak(1, level, owner, broken -> {});
            }
            owner.containerMenu.sendAllDataToRemote();
        }

        AbstractArrow projectile = pickupStack.is(Items.SPECTRAL_ARROW)
                ? new SpectralArrow(level, origin.x, origin.y, origin.z, pickupStack, bowSnapshot)
                : new Arrow(level, origin.x, origin.y, origin.z, pickupStack, bowSnapshot);
        projectile.setOwner(owner);
        projectile.pickup = owner.isCreative() ? AbstractArrow.Pickup.CREATIVE_ONLY : AbstractArrow.Pickup.ALLOWED;
        projectile.addTag(VIAL_ARROW_TAG);

        Vec3 clampedVel = velocity.length() > 3.2 ? velocity.normalize().scale(3.2) : velocity;
        projectile.setDeltaMovement(clampedVel);
        double horiz = Math.hypot(clampedVel.x, clampedVel.z);
        projectile.setYRot((float) (Math.atan2(clampedVel.x, clampedVel.z) * (180.0 / Math.PI)));
        projectile.setXRot((float) (Math.atan2(clampedVel.y, horiz) * (180.0 / Math.PI)));
        projectile.yRotO = projectile.getYRot();
        projectile.xRotO = projectile.getXRot();
        double baseDamage = Float.isFinite(action.damage()) ? Math.clamp(action.damage(), 1.0, 4.0) : 2.0;
        projectile.setBaseDamage(baseDamage);
        projectile.setCritArrow(baseDamage >= 2.5);

        level.addFreshEntity(projectile);
        level.playSound(null, origin.x, origin.y, origin.z, SoundEvents.ARROW_SHOOT, SoundSource.PLAYERS, 0.8f, 1.0f);
    }

    private static void interactForOwner(ServerLevel level, ServerPlayer owner, BlockPos pos, WorkerAction action) {
        if (!owner.mayBuild() || !level.mayInteract(owner, pos)) return;
        BlockState current = level.getBlockState(pos);
        Inventory inv = owner.getInventory();

        if (action.item() == Items.BONE_MEAL) {
            if (current.isAir() || current.is(ChronoFieldTags.IMMUNE_BLOCKS)) return;
            int slot = owner.isCreative() ? -1 : findSlot(inv, Items.BONE_MEAL);
            if (!owner.isCreative() && slot < 0) return;
            ItemStack single = owner.isCreative() ? new ItemStack(Items.BONE_MEAL) : inv.getItem(slot).copyWithCount(1);
            if (BoneMealItem.growCrop(single, level, pos)) {
                if (!owner.isCreative()) {
                    inv.removeItem(slot, 1);
                    owner.containerMenu.sendAllDataToRemote();
                }
                level.levelEvent(1505, pos, 15);
                ChronoFieldManager.get(level).forgetHistoryAt(pos);
            }
            return;
        }

        if (current.getBlock() instanceof SweetBerryBushBlock) {
            int age = current.getValue(SweetBerryBushBlock.AGE);
            if (age < 2) return;
            int count = 1 + level.getRandom().nextInt(2) + (age == 3 ? 1 : 0);
            level.setBlock(pos, current.setValue(SweetBerryBushBlock.AGE, 1), Block.UPDATE_CLIENTS);
            giveOrDropAtOwner(level, owner, new ItemStack(Items.SWEET_BERRIES, count));
            level.playSound(null, pos, SoundEvents.SWEET_BERRY_BUSH_PICK_BERRIES, SoundSource.BLOCKS,
                    1.0f, 0.8f + level.getRandom().nextFloat() * 0.4f);
            ChronoFieldManager.get(level).forgetHistoryAt(pos);
            return;
        }

        BlockState after = action.after();
        if (!WorkerExecutor.isValidToolTransform(level, pos, action.item(), action.before(), current, after)) return;
        ItemStack tool = owner.isCreative() ? ItemStack.EMPTY : findMatchingTool(inv, action.item());
        if (!owner.isCreative() && tool.isEmpty()) return;
        if (!level.setBlock(pos, after, Block.UPDATE_ALL)) return;
        if (!owner.isCreative() && tool.isDamageableItem()) {
            tool.hurtAndBreak(1, level, owner, broken -> {});
            owner.containerMenu.sendAllDataToRemote();
        }
        SoundEvent sound = SoundEvents.HOE_TILL.value();
        if (action.item().builtInRegistryHolder().is(ItemTags.SHOVELS)) {
            sound = SoundEvents.SHOVEL_FLATTEN.value();
        } else if (action.item().builtInRegistryHolder().is(ItemTags.AXES)) {
            sound = SoundEvents.AXE_STRIP.value();
        }
        level.playSound(null, pos, sound, SoundSource.BLOCKS, 1.0f, 1.0f);
        ChronoFieldManager.get(level).forgetHistoryAt(pos);
    }

    private static ItemStack findTool(Inventory inv, BlockState state, Item recorded) {
        ItemStack same = findItem(inv, recorded);
        if (!same.isEmpty() && (!state.requiresCorrectToolForDrops() || same.isCorrectToolForDrops(state))) {
            return same;
        }
        if (state.requiresCorrectToolForDrops()) {
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack stack = inv.getItem(i);
                if (stack.isDamageableItem() && stack.isCorrectToolForDrops(state)) return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack findMatchingTool(Inventory inv, Item recorded) {
        ItemStack exact = findItem(inv, recorded);
        if (!exact.isEmpty()) return exact;
        TagKey<Item> tag = null;
        if (recorded.builtInRegistryHolder().is(ItemTags.HOES)) tag = ItemTags.HOES;
        else if (recorded.builtInRegistryHolder().is(ItemTags.SHOVELS)) tag = ItemTags.SHOVELS;
        else if (recorded.builtInRegistryHolder().is(ItemTags.AXES)) tag = ItemTags.AXES;
        if (tag != null) {
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack stack = inv.getItem(i);
                if (!stack.isEmpty() && stack.is(tag)) return stack;
            }
        }
        return ItemStack.EMPTY;
    }

    private static ItemStack findItem(Inventory inv, Item item) {
        int slot = findSlot(inv, item);
        return slot >= 0 ? inv.getItem(slot) : ItemStack.EMPTY;
    }

    private static int findSlot(Inventory inv, Item item) {
        if (item == Items.AIR) return -1;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.is(item)) return i;
        }
        return -1;
    }

    private static int findArrowSlot(Inventory inv, Item preferred) {
        int slot = findSlot(inv, preferred);
        if (slot >= 0) return slot;
        if (preferred != Items.ARROW) {
            slot = findSlot(inv, Items.ARROW);
            if (slot >= 0) return slot;
        }
        return findSlot(inv, Items.SPECTRAL_ARROW);
    }

    @Nullable
    private static EchoPhantomEntity resolveEcho(ServerLevel level, UUID echoId) {
        Entity e = level.getEntity(echoId);
        return (e instanceof EchoPhantomEntity phantom && !phantom.isRemoved()) ? phantom : null;
    }

    private static void despawnOne(@Nullable ServerLevel level, UUID echoId) {
        if (level == null) return;
        Entity e = level.getEntity(echoId);
        if (e != null && !e.isRemoved()) {
            e.discard();
        }
    }

    private static void despawnClones(@Nullable MinecraftServer server, List<ActiveClone> clones) {
        if (server == null) return;
        for (ActiveClone c : clones) {
            despawnOne(server.getLevel(c.dimension), c.echoEntityId);
        }
    }

    public static void forget(@Nullable MinecraftServer server, UUID playerId) {
        RECORDINGS.remove(playerId);
        CLEAR_CONFIRM_UNTIL.remove(playerId);
        COOLDOWNS.remove(playerId);
        List<ActiveClone> clones = ACTIVE_CLONES.remove(playerId);
        if (clones != null) {
            despawnClones(server, clones);
        }
    }

    public static void clearAll() {
        RECORDINGS.clear();
        ACTIVE_CLONES.clear();
        COOLDOWNS.clear();
        CLEAR_CONFIRM_UNTIL.clear();
    }
}
