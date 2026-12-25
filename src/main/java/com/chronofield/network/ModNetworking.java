package com.chronofield.network;

import com.chronofield.block.ChronoAnchorBlockEntity;
import com.chronofield.block.ChronoGateBlockEntity;
import com.chronofield.block.EraShifterBlockEntity;
import com.chronofield.feature.EchoSteps;
import com.chronofield.feature.HeldProjectiles;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

public final class ModNetworking {
    // The screen sends at most four updates at once; anything far beyond that is a flood
    private static final RateLimiter ANCHOR_UPDATES = new RateLimiter(20, 20);
    private static final RateLimiter GATE_UPDATES = new RateLimiter(10, 20);
    private static final RateLimiter ERA_UPDATES = new RateLimiter(10, 20);
    private static final RateLimiter RELEASE_PRESSES = new RateLimiter(5, 20);
    private static final RateLimiter ECHO_STEP_PRESSES = new RateLimiter(6, 20);

    private ModNetworking() {}

    public static void forgetPlayer(UUID playerId) {
        ANCHOR_UPDATES.forget(playerId);
        GATE_UPDATES.forget(playerId);
        ERA_UPDATES.forget(playerId);
        RELEASE_PRESSES.forget(playerId);
        ECHO_STEP_PRESSES.forget(playerId);
    }

    public static void clearRateLimits() {
        ANCHOR_UPDATES.clear();
        GATE_UPDATES.clear();
        ERA_UPDATES.clear();
        RELEASE_PRESSES.clear();
        ECHO_STEP_PRESSES.clear();
    }

    public static void registerPayloadsAndServerHandlers() {
        // S2C
        PayloadTypeRegistry.clientboundPlay().register(FieldSyncPayload.TYPE, FieldSyncPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(FieldRemovePayload.TYPE, FieldRemovePayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(RewindEffectPayload.TYPE, RewindEffectPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(RewindEntityAnimPayload.TYPE, RewindEntityAnimPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(OpenAnchorScreenPayload.TYPE, OpenAnchorScreenPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(EntityStasisSyncPayload.TYPE, EntityStasisSyncPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(EntityTimeOverridePayload.TYPE, EntityTimeOverridePayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(ForesightSyncPayload.TYPE, ForesightSyncPayload.STREAM_CODEC);

        PayloadTypeRegistry.clientboundPlay().register(OpenGateScreenPayload.TYPE, OpenGateScreenPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(OpenEraScreenPayload.TYPE, OpenEraScreenPayload.STREAM_CODEC);

        // C2S
        PayloadTypeRegistry.serverboundPlay().register(UpdateGatePayload.TYPE, UpdateGatePayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(UpdateEraPayload.TYPE, UpdateEraPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(UpdateAnchorPayload.TYPE, UpdateAnchorPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ReleaseDelayedPayload.TYPE, ReleaseDelayedPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(EchoStepPayload.TYPE, EchoStepPayload.STREAM_CODEC);

        ServerPlayNetworking.registerGlobalReceiver(UpdateGatePayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            context.server().execute(() -> {
                if (!GATE_UPDATES.allow(player.getUUID(), context.server().getTickCount())) return;
                ServerLevel level = player.level();
                if (player.isSpectator() || !player.mayBuild()) return;
                if (!level.isLoaded(payload.pos())) return;
                if (player.position().distanceToSqr(Vec3.atCenterOf(payload.pos())) > 100.0) return;
                if (!(level.getBlockEntity(payload.pos()) instanceof ChronoGateBlockEntity gate)
                        || !gate.mayConfigure(player)) return;
                ChronoGateBlockEntity start = gate.startGate();
                if (start != gate && !start.mayConfigure(player)) return;
                start.apply(payload.settings(), payload.clearRecordings());
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(UpdateEraPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            context.server().execute(() -> {
                if (!ERA_UPDATES.allow(player.getUUID(), context.server().getTickCount())) return;
                ServerLevel level = player.level();
                if (player.isSpectator() || !player.mayBuild()) return;
                if (!level.isLoaded(payload.pos())) return;
                if (player.position().distanceToSqr(Vec3.atCenterOf(payload.pos())) > 100.0) return;
                if (!(level.getBlockEntity(payload.pos()) instanceof EraShifterBlockEntity shifter)
                        || !shifter.mayConfigure(player)) return;
                if (payload.action() == UpdateEraPayload.Action.SHIFT) {
                    shifter.shift(level);
                    return;
                }
                shifter.apply(payload.region(), payload.outline());
                if (payload.action() == UpdateEraPayload.Action.SAVE) shifter.save(player);
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(EchoStepPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            context.server().execute(() -> {
                if (!ECHO_STEP_PRESSES.allow(player.getUUID(), context.server().getTickCount())) return;
                EchoSteps.tryTrigger(player);
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(ReleaseDelayedPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            context.server().execute(() -> {
                if (!RELEASE_PRESSES.allow(player.getUUID(), context.server().getTickCount())) return;
                if (player.isSpectator() || !HeldProjectiles.holdsDelayWeapon(player)) return;
                if (!player.isShiftKeyDown()) {
                    HeldProjectiles.release(player, HeldProjectiles.Kind.DELAYED);
                    return;
                }
                switch (HeldProjectiles.mark(player)) {
                    case NO_ARROW -> player.sendOverlayMessage(Component.translatable("message.chronofield.delay_no_arrow"));
                    case NO_TARGET -> player.sendOverlayMessage(Component.translatable("message.chronofield.delay_no_target"));
                    case MARKED -> {}
                }
            });
        });

        ServerPlayNetworking.registerGlobalReceiver(UpdateAnchorPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            context.server().execute(() -> {
                if (!ANCHOR_UPDATES.allow(player.getUUID(), context.server().getTickCount())) return;
                ServerLevel level = player.level();
                if (player.isSpectator() || !player.mayBuild()) return;
                if (!level.isLoaded(payload.pos())) return;
                if (player.position().distanceToSqr(Vec3.atCenterOf(payload.pos())) > 100.0) return;

                BlockEntity be = level.getBlockEntity(payload.pos());
                if (be instanceof ChronoAnchorBlockEntity anchor) {
                    anchor.handleConfigUpdate(player, payload);
                }
            });
        });
    }

    public static void sendToPlayer(ServerPlayer player, CustomPacketPayload payload) {
        if (ServerPlayNetworking.canSend(player, payload.type())) {
            ServerPlayNetworking.send(player, payload);
        }
    }
}
