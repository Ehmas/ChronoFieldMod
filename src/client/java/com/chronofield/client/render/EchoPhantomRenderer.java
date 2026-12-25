package com.chronofield.client.render;

import com.chronofield.loop.EchoPhantomEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.ChatFormatting;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * Renders an EchoPhantomEntity as a translucent emerald-cyan temporal hologram figure
 * with head, torso, animated limbs, and name label.
 */
public class EchoPhantomRenderer extends EntityRenderer<EchoPhantomEntity, EchoPhantomRenderer.EchoRenderState> {
    private static final Vec3 NAME_TAG_OFFSET = new Vec3(0.0, 2.05, 0.0);
    private static final int[][] LAYER_RGB = {
            {64, 235, 195},  // Emerald-Cyan Echo #1
            {80, 195, 255},  // Sky-Blue Echo #2
            {195, 125, 255}, // Violet Echo #3
            {255, 205, 85}   // Gold Echo #4
    };
    /** A Paradox twin: the player's own recent past. */
    private static final int[] PARADOX_RGB = {240, 105, 205};

    private static final int[] GATE_RGB = {240, 240, 250};

    public static class EchoRenderState extends EntityRenderState {
        public float yRot;
        public float xRot;
        public boolean sneaking;
        public boolean swinging;
        public float loopProgress;
        public float walkSpeed;
        public int layerIndex = 1;
        public boolean paradox;
        public boolean gateGhost;
        public boolean gliding;
        public String sourceName = "Echo";
        public final ItemStackRenderState heldItemState = new ItemStackRenderState();
    }

    private final ItemModelResolver itemModelResolver;

    public EchoPhantomRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.itemModelResolver = context.getItemModelResolver();
    }

    @Override
    public EchoRenderState createRenderState() {
        return new EchoRenderState();
    }

    @Override
    public void extractRenderState(EchoPhantomEntity entity, EchoRenderState state, float partialTick) {
        super.extractRenderState(entity, state, partialTick);
        state.yRot = entity.getYRot();
        state.xRot = entity.getXRot();
        state.sneaking = entity.isShiftKeyDown();
        state.swinging = entity.isEchoSwinging();
        state.loopProgress = entity.getLoopProgress();
        double horiz = Math.hypot(entity.getX() - entity.xo, entity.getZ() - entity.zo);
        state.walkSpeed = (float) Math.min(1.0, horiz * 4.5);
        state.layerIndex = entity.getLayerIndex();
        state.sourceName = entity.getSourcePlayerName();
        state.paradox = entity.isParadoxTwin();
        state.gateGhost = entity.isGateGhost();
        state.gliding = entity.hasPose(Pose.FALL_FLYING);
        Component label = state.paradox
                ? Component.translatable("entity.chronofield.paradox_label", state.sourceName)
                : Component.translatable("entity.chronofield.echo_label", state.layerIndex, state.sourceName);
        Component status = entity.getStatus();
        state.nameTag = state.gateGhost ? status : status.getString().isEmpty()
                ? label
                : label.copy().append(Component.literal(" [").append(status).append("]").withStyle(ChatFormatting.YELLOW));
        state.nameTagAttachment = NAME_TAG_OFFSET;

        ItemStack held = entity.getHeldItem();
        if (!held.isEmpty()) {
            this.itemModelResolver.updateForNonLiving(state.heldItemState, held, ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, entity);
        } else {
            state.heldItemState.clear();
        }
    }

    @Override
    public void submit(EchoRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState cameraState) {
        super.submit(state, poseStack, collector, cameraState);

        poseStack.pushPose();
        poseStack.rotateDegrees(Axis.YP, -state.yRot);
        if (state.sneaking) {
            poseStack.translate(0.0, -0.15, 0.0);
        }
        if (state.gliding) {
            // Lie along the flight direction, turning about the middle of the body
            poseStack.translate(0.0, 0.9, 0.0);
            poseStack.rotateDegrees(Axis.XP, 90.0f + state.xRot);
            poseStack.translate(0.0, -0.9, 0.0);
        }

        float pulse = 0.78f + 0.22f * (float) Math.sin(state.ageInTicks * 0.25f);
        int bodyAlpha = (int) (135 * pulse);
        int[] rgb = state.gateGhost ? GATE_RGB : state.paradox ? PARADOX_RGB : LAYER_RGB[Math.clamp(state.layerIndex - 1, 0, LAYER_RGB.length - 1)];
        int r = rgb[0], g = rgb[1], b = rgb[2];
        int hr = Math.min(255, r + 45), hg = Math.min(255, g + 35), hb = Math.min(255, b + 35);
        float stride = (float) Math.sin(state.ageInTicks * 0.65f) * 0.16f * state.walkSpeed;
        float armLift = state.swinging ? 0.25f : 0.0f;

        collector.submitCustomGeometry(poseStack, RenderTypes.debugQuads(), (pose, consumer) -> {
            // Animated walking legs
            drawBox(pose, consumer, -0.22f, 0.0f, -0.11f + stride, -0.02f, 0.72f, 0.11f + stride, r, g, b, bodyAlpha);
            drawBox(pose, consumer, 0.02f, 0.0f, -0.11f - stride, 0.22f, 0.72f, 0.11f - stride, r, g, b, bodyAlpha);
            // Torso
            drawBox(pose, consumer, -0.24f, 0.72f, -0.12f, 0.24f, 1.38f, 0.12f, r, g, b, bodyAlpha + 20);
            // Animated arms (swing opposite to legs, raise hand on interaction)
            drawBox(pose, consumer, -0.44f, 0.74f, -0.10f - stride * 0.8f, -0.24f, 1.36f, 0.10f - stride * 0.8f, r, g, b, bodyAlpha);
            drawBox(pose, consumer, 0.24f, 0.74f + armLift, -0.10f + stride * 0.8f, 0.44f, 1.36f + armLift, 0.10f + stride * 0.8f, r, g, b, bodyAlpha);
            // Head
            drawBox(pose, consumer, -0.22f, 1.40f, -0.22f, 0.22f, 1.84f, 0.22f, hr, hg, hb, bodyAlpha + 40);
        });

        // Render recorded held item in the phantom's active hand
        if (!state.heldItemState.isEmpty()) {
            poseStack.pushPose();
            poseStack.translate(0.34f, 0.82f + armLift, 0.14f + stride * 0.8f);
            poseStack.rotateDegrees(Axis.YP, 180.0f);
            poseStack.rotateDegrees(Axis.XP, state.swinging ? -25.0f : 0.0f);
            poseStack.scale(0.85f, 0.85f, 0.85f);
            state.heldItemState.submit(poseStack, collector, state.lightCoords, OverlayTexture.NO_OVERLAY, 0);
            poseStack.popPose();
        }

        poseStack.popPose();
    }

    private static void drawBox(
            PoseStack.Pose pose, VertexConsumer c,
            float x0, float y0, float z0, float x1, float y1, float z1,
            int r, int g, int b, int a
    ) {
        quad(pose, c, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0, r, g, b, a);
        quad(pose, c, x0, y0, z1, x0, y1, z1, x1, y1, z1, x1, y0, z1, r, g, b, a);
        quad(pose, c, x0, y0, z0, x0, y1, z0, x0, y1, z1, x0, y0, z1, r, g, b, a);
        quad(pose, c, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0, r, g, b, a);
        quad(pose, c, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1, r, g, b, a);
        quad(pose, c, x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0, r, g, b, a);
    }

    private static void quad(
            PoseStack.Pose pose, VertexConsumer c,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            int r, int g, int b, int a
    ) {
        c.addVertex(pose, x0, y0, z0).setColor(r, g, b, a);
        c.addVertex(pose, x1, y1, z1).setColor(r, g, b, a);
        c.addVertex(pose, x2, y2, z2).setColor(r, g, b, a);
        c.addVertex(pose, x3, y3, z3).setColor(r, g, b, a);
    }
}
