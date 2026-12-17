package com.chronofield.client;

import com.chronofield.ChronoFieldMod;
import com.chronofield.client.render.ChronophageRenderer;
import com.chronofield.client.render.EchoPhantomRenderer;
import com.chronofield.client.render.PhaseCaliperHud;
import com.chronofield.client.screen.ChronoAnchorScreen;
import com.chronofield.core.FrozenFluids;
import com.chronofield.core.TemporalTickScheduler;
import com.chronofield.network.EntityStasisSyncPayload;
import com.chronofield.network.FieldRemovePayload;
import com.chronofield.network.FieldSyncPayload;
import com.chronofield.network.OpenAnchorScreenPayload;
import com.chronofield.network.ReleaseDelayedPayload;
import com.chronofield.network.RewindEffectPayload;
import com.chronofield.registry.ModRegistry;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.client.renderer.entity.EntityRenderers;
import net.minecraft.client.renderer.entity.ThrownItemRenderer;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;

public class ChronoFieldClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        // 1. Register EchoPhantomEntity & ChronoOrbEntity renderers
        EntityRenderers.register(BuiltInClientRegistries.ENTITY_RENDERER, ModRegistry.ECHO_PHANTOM_ENTITY, EchoPhantomRenderer::new);
        EntityRenderers.register(BuiltInClientRegistries.ENTITY_RENDERER, ModRegistry.CHRONO_ORB_ENTITY, ThrownItemRenderer::new);
        EntityRenderers.register(BuiltInClientRegistries.ENTITY_RENDERER, ModRegistry.CHRONOPHAGE_ENTITY, ChronophageRenderer::new);

        // 2. Register HUD overlay & Phase Caliper telemetry HUD
        HudElementRegistry.attachElementAfter(
                VanillaHudElements.MISC_OVERLAYS,
                Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "phase_caliper_hud"),
                PhaseCaliperHud::extractHud
        );

        // 3. Advance client tick accumulators on START_CLIENT_TICK (BEFORE ClientLevel.tickEntities)
        ClientTickEvents.START_CLIENT_TICK.register(client -> {
            if (client.level != null) {
                ClientFieldCache.onClientTick(client.level.dimension());
                if (client.player != null && !client.player.isSpectator()) {
                    ClientFieldCache.ClientField inside = ClientFieldCache.findPrimaryAtForPlayer(
                            client.player.getX(),
                            client.player.getY() + client.player.getBbHeight() * 0.5,
                            client.player.getZ()
                    );
                    if (inside != null && inside.isOperational()) {
                        double scale = inside.effectiveScale;
                        if (scale <= 0.0) {
                            client.player.setDeltaMovement(Vec3.ZERO);
                        } else if (scale < 0.95) {
                            Vec3 v = client.player.getDeltaMovement();
                            double factor = Math.max(0.12, Math.sqrt(scale));
                            client.player.setDeltaMovement(v.x * factor, v.y * (v.y < 0 ? factor : 1.0), v.z * factor);
                        }
                    }
                }
            } else {
                ClientFieldCache.clear();
            }
        });

        // Arrows from a Delay bow wait for this key
        KeyMapping releaseDelayed = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.chronofield.release_delayed", InputConstants.Type.KEYBOARD, InputConstants.KEY_R,
                KeyMapping.Category.register(Identifier.fromNamespaceAndPath(ChronoFieldMod.MOD_ID, "main"))));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            boolean pressed = false;
            while (releaseDelayed.consumeClick()) pressed = true;
            if (pressed && client.player != null && ClientPlayNetworking.canSend(ReleaseDelayedPayload.TYPE)) {
                ClientPlayNetworking.send(ReleaseDelayedPayload.INSTANCE);
            }
        });

        // Hook client-side BlockEntity ticking into ClientFieldCache (O(1) fast exit when no fields exist)
        TemporalTickScheduler.setClientBlockEntityEvaluator(ClientFieldCache::evaluateClientBlockEntityTicks);
        // Frozen water and lava hold up the local player the same way the server sees it
        FrozenFluids.setClientQuery(ClientFieldCache::isFluidFrozenAt);

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ClientFieldCache.clear());

        // 4. Register S2C packet receivers
        ClientPlayNetworking.registerGlobalReceiver(FieldSyncPayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientFieldCache.handleSync(payload)));

        ClientPlayNetworking.registerGlobalReceiver(FieldRemovePayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientFieldCache.handleRemove(payload)));

        ClientPlayNetworking.registerGlobalReceiver(EntityStasisSyncPayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientFieldCache.handleEntityStasisSync(payload)));

        ClientPlayNetworking.registerGlobalReceiver(OpenAnchorScreenPayload.TYPE, (payload, context) ->
                context.client().execute(() -> Minecraft.getInstance().setScreenAndShow(new ChronoAnchorScreen(payload))));

        ClientPlayNetworking.registerGlobalReceiver(RewindEffectPayload.TYPE, (payload, context) ->
                context.client().execute(() -> spawnRewindParticles(payload)));

        ChronoFieldMod.LOGGER.info("ChronoField client initialized.");
    }

    private static void spawnRewindParticles(RewindEffectPayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;

        var rand = mc.level.getRandom();
        int count = Math.max(4, Math.min(32, payload.particleCount()));
        for (int i = 0; i < count; i++) {
            double angle = rand.nextDouble() * Math.PI * 2.0;
            double r = 0.6 + rand.nextDouble() * 1.4;
            double dy = (rand.nextDouble() - 0.5) * 1.2;
            double sx = payload.x() + Math.cos(angle) * r;
            double sy = payload.y() + dy;
            double sz = payload.z() + Math.sin(angle) * r;
            // Velocity pointed inward -> reverse-implosion visual effect!
            double vx = (payload.x() - sx) * 0.18;
            double vy = (payload.y() - sy) * 0.18;
            double vz = (payload.z() - sz) * 0.18;
            mc.level.addParticle(ParticleTypes.REVERSE_PORTAL, sx, sy, sz, vx, vy, vz);
        }

        if (rand.nextInt(4) == 0) {
            mc.level.playLocalSound(
                    payload.x(), payload.y(), payload.z(),
                    SoundEvents.AMETHYST_BLOCK_CHIME,
                    SoundSource.AMBIENT,
                    0.35f, 0.55f, false
            );
        }
    }
}
