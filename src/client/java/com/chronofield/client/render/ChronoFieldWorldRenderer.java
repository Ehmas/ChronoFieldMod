package com.chronofield.client.render;

import com.chronofield.client.ClientFieldCache;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.TimeMode;
import com.chronofield.item.PhaseCaliperItem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.Collection;

/**
 * World-space 3D renderer for ChronoField boundaries and Phase Caliper selection boxes:
 * - Translucent refractive-style mode-colored shell (geodesic UV sphere or cube faces)
 * - Animated prismatic wave rings / grid lines rotating & rippling according to field timeScale
 * - Mode-distinct color palettes (Cyan slowdown, Amber acceleration, Frosted Stasis, Violet Rewind, Emerald Loop)
 */
public final class ChronoFieldWorldRenderer {
    private ChronoFieldWorldRenderer() {}

    public static void submitFieldVisuals(LevelRenderState renderState, SubmitNodeCollector collector) {
        Collection<ClientFieldCache.ClientField> fields = ClientFieldCache.getFields();
        Vec3 camPos = renderState.cameraRenderState.pos;
        float timeSeconds = (renderState.gameTime + renderState.worldPartialTicks) / 20.0f;

        if (!fields.isEmpty()) {
            var frustum = renderState.cameraRenderState.cullFrustum;
            PoseStack poseStack = new PoseStack();
            poseStack.translate(-camPos.x, -camPos.y, -camPos.z);

            // 1. Translucent refractive boundary shells (with frustum culling & visibility setting)
            collector.submitCustomGeometry(poseStack, RenderTypes.debugQuads(), (pose, consumer) -> {
                for (ClientFieldCache.ClientField field : fields) {
                    if (!field.active || field.visibility != FieldVisibility.FULL) continue;
                    if (frustum != null && !frustum.isVisible(field.box)) continue;
                    int[] rgba = getFieldShellColor(field, timeSeconds);
                    if (field.shape == FieldShape.SPHERE) {
                        renderSphereShell(pose, consumer, field.center, field.radius, rgba, timeSeconds, field);
                    } else {
                        renderBoxShell(pose, consumer, field.box, rgba);
                    }
                }
            });

            // 2. Animated prismatic boundary rings & edge wireframes (with frustum culling & visibility setting)
            collector.submitCustomGeometry(poseStack, RenderTypes.linesTranslucent(), (pose, consumer) -> {
                for (ClientFieldCache.ClientField field : fields) {
                    if (!field.active || field.visibility == FieldVisibility.HIDDEN) continue;
                    if (frustum != null && !frustum.isVisible(field.box)) continue;
                    int[] rgba = getFieldEdgeColor(field, timeSeconds);
                    if (field.shape == FieldShape.SPHERE) {
                        renderSphereRings(pose, consumer, field.center, field.radius, rgba, timeSeconds, field);
                    } else {
                        renderBoxWireframe(pose, consumer, field.box, rgba, timeSeconds, field);
                    }
                }
            });
        }

        // 3. Render Phase Caliper Pos1/Pos2 selection preview & synchronized Anchor Chain beams
        renderCaliperOverlays(camPos, fields, collector);
    }

    private static void renderCaliperOverlays(
            Vec3 camPos, Collection<ClientFieldCache.ClientField> fields, SubmitNodeCollector collector
    ) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null) return;

        ItemStack stack = player.getMainHandItem();
        if (!(stack.getItem() instanceof PhaseCaliperItem)) {
            stack = player.getOffhandItem();
            if (!(stack.getItem() instanceof PhaseCaliperItem)) return;
        }

        PoseStack poseStack = new PoseStack();
        poseStack.translate(-camPos.x, -camPos.y, -camPos.z);

        // 3A. Draw glowing link lines between synchronized Chain Anchors (only while holding Phase Caliper)
        boolean hasLinks = false;
        for (ClientFieldCache.ClientField f : fields) {
            if (!f.linkedFieldId.isEmpty() && ClientFieldCache.getField(f.linkedFieldId) != null) {
                hasLinks = true;
                break;
            }
        }
        if (hasLinks) {
            collector.submitCustomGeometry(poseStack, RenderTypes.linesTranslucent(), (pose, consumer) -> {
                for (ClientFieldCache.ClientField follower : fields) {
                    if (follower.linkedFieldId.isEmpty()) continue;
                    ClientFieldCache.ClientField master = ClientFieldCache.getField(follower.linkedFieldId);
                    if (master != null) {
                        emitLine(pose, consumer, master.center, follower.center, 195, 130, 255, 220, 2.5f);
                    }
                }
            });
        }

        // 3B. Pos1/Pos2 box corner selection preview
        BlockPos p1 = PhaseCaliperItem.getPos1(stack);
        BlockPos p2 = PhaseCaliperItem.getPos2(stack);
        if (p1 == null && p2 == null) return;

        AABB box;
        if (p1 != null && p2 != null) {
            box = new AABB(
                    Math.min(p1.getX(), p2.getX()), Math.min(p1.getY(), p2.getY()), Math.min(p1.getZ(), p2.getZ()),
                    Math.max(p1.getX(), p2.getX()) + 1.0, Math.max(p1.getY(), p2.getY()) + 1.0, Math.max(p1.getZ(), p2.getZ()) + 1.0
            );
        } else {
            BlockPos only = p1 != null ? p1 : p2;
            box = new AABB(only);
        }

        int[] selColor = {255, 220, 64, 220};
        collector.submitCustomGeometry(poseStack, RenderTypes.linesTranslucent(), (pose, consumer) ->
                drawBoxEdges(pose, consumer, box, selColor[0], selColor[1], selColor[2], selColor[3], 2.5f)
        );
    }

    private static int[] getFieldShellColor(ClientFieldCache.ClientField field, float time) {
        if (field.pausedUnloaded || field.starvedOfFlux) {
            return new int[]{120, 120, 130, 26};
        }
        float pulse = 0.85f + 0.15f * (float) Math.sin(time * 2.5f);
        return switch (field.mode) {
            case STASIS -> new int[]{215, 232, 248, (int) (46 * pulse)};
            case REWIND -> new int[]{192, 100, 255, (int) (54 * pulse)};
            case LOOP -> new int[]{46, 218, 162, (int) (44 * pulse)};
            case DILATION -> {
                if (field.effectiveScale < 0.99) {
                    // Slowdown: cool cyan-blue
                    yield new int[]{45, 185, 250, (int) (42 * pulse)};
                } else if (field.effectiveScale > 1.01) {
                    // Acceleration: warm amber-gold
                    yield new int[]{250, 175, 40, (int) (46 * pulse)};
                } else {
                    yield new int[]{160, 210, 235, 22};
                }
            }
        };
    }

    private static int[] getFieldEdgeColor(ClientFieldCache.ClientField field, float time) {
        if (field.overloaded) {
            int flash = ((int) (time * 8.0f) % 2 == 0) ? 255 : 140;
            return new int[]{255, 65, 65, flash};
        }
        if (field.pausedUnloaded || field.starvedOfFlux) {
            return new int[]{150, 150, 165, 120};
        }
        return switch (field.mode) {
            case STASIS -> new int[]{235, 246, 255, 195};
            case REWIND -> new int[]{225, 135, 255, 220};
            case LOOP -> new int[]{75, 245, 185, 210};
            case DILATION -> {
                if (field.effectiveScale < 0.99) {
                    yield new int[]{80, 220, 255, 200};
                } else if (field.effectiveScale > 1.01) {
                    yield new int[]{255, 200, 70, 215};
                } else {
                    yield new int[]{180, 220, 240, 110};
                }
            }
        };
    }

    private static void renderSphereShell(
            PoseStack.Pose pose, VertexConsumer consumer,
            Vec3 center, double radius, int[] rgba, float time, ClientFieldCache.ClientField field
    ) {
        int stacks = 12;
        int slices = 20;
        float speed = field.mode == TimeMode.REWIND ? -2.2f : (field.mode == TimeMode.STASIS ? 0.0f : (float) field.effectiveScale);
        float phase = time * (0.4f + 0.6f * speed);

        for (int i = 0; i < stacks; i++) {
            double phi0 = Math.PI * ((double) i / stacks - 0.5);
            double phi1 = Math.PI * ((double) (i + 1) / stacks - 0.5);
            double y0 = Math.sin(phi0), r0 = Math.cos(phi0);
            double y1 = Math.sin(phi1), r1 = Math.cos(phi1);

            for (int j = 0; j < slices; j++) {
                double th0 = 2.0 * Math.PI * j / slices;
                double th1 = 2.0 * Math.PI * (j + 1) / slices;

                // Subtle refractive shimmer wave in alpha
                float wave = 0.72f + 0.28f * (float) Math.sin(phi0 * 4.0 + th0 * 2.0 + phase * 3.0);
                int a = Math.max(8, Math.min(220, (int) (rgba[3] * wave)));

                float x00 = (float) (center.x + radius * r0 * Math.cos(th0));
                float y00 = (float) (center.y + radius * y0);
                float z00 = (float) (center.z + radius * r0 * Math.sin(th0));

                float x10 = (float) (center.x + radius * r0 * Math.cos(th1));
                float z10 = (float) (center.z + radius * r0 * Math.sin(th1));

                float x11 = (float) (center.x + radius * r1 * Math.cos(th1));
                float y11 = (float) (center.y + radius * y1);
                float z11 = (float) (center.z + radius * r1 * Math.sin(th1));

                float x01 = (float) (center.x + radius * r1 * Math.cos(th0));
                float z01 = (float) (center.z + radius * r1 * Math.sin(th0));

                // Front & back winding so shell is visible from both outside and inside
                emitQuad(pose, consumer, x00, y00, z00, x10, y00, z10, x11, y11, z11, x01, y11, z01, rgba[0], rgba[1], rgba[2], a);
                emitQuad(pose, consumer, x01, y11, z01, x11, y11, z11, x10, y00, z10, x00, y00, z00, rgba[0], rgba[1], rgba[2], a / 2);
            }
        }
    }

    private static void renderSphereRings(
            PoseStack.Pose pose, VertexConsumer consumer,
            Vec3 center, double radius, int[] rgba, float time, ClientFieldCache.ClientField field
    ) {
        float rot = field.mode == TimeMode.STASIS ? 0.0f : time * (float) (field.mode == TimeMode.REWIND ? -1.4 : 0.45 * Math.max(0.2, field.effectiveScale));
        int segments = 40;
        double r = radius + 0.02;

        // Equatorial ring + 2 tilted temporal gyroscope rings + meridian rings
        for (int ring = 0; ring < 3; ring++) {
            double tiltX = ring == 0 ? 0.0 : (ring == 1 ? Math.PI / 3.0 : -Math.PI / 3.0);
            double spin = rot + ring * 1.1;
            for (int i = 0; i < segments; i++) {
                double a0 = 2.0 * Math.PI * i / segments + spin;
                double a1 = 2.0 * Math.PI * (i + 1) / segments + spin;

                Vec3 p0 = rotatePoint(r * Math.cos(a0), 0.0, r * Math.sin(a0), tiltX, spin * 0.4).add(center);
                Vec3 p1 = rotatePoint(r * Math.cos(a1), 0.0, r * Math.sin(a1), tiltX, spin * 0.4).add(center);
                emitLine(pose, consumer, p0, p1, rgba[0], rgba[1], rgba[2], rgba[3], 2.0f);
            }
        }
    }

    private static Vec3 rotatePoint(double x, double y, double z, double rx, double ry) {
        // Rotate X
        double cy = Math.cos(rx), sy = Math.sin(rx);
        double y1 = y * cy - z * sy;
        double z1 = y * sy + z * cy;
        // Rotate Y
        double c2 = Math.cos(ry), s2 = Math.sin(ry);
        double x2 = x * c2 + z1 * s2;
        double z2 = -x * s2 + z1 * c2;
        return new Vec3(x2, y1, z2);
    }

    private static void renderBoxShell(PoseStack.Pose pose, VertexConsumer consumer, AABB b, int[] rgba) {
        float x0 = (float) b.minX, y0 = (float) b.minY, z0 = (float) b.minZ;
        float x1 = (float) b.maxX, y1 = (float) b.maxY, z1 = (float) b.maxZ;
        int r = rgba[0], g = rgba[1], bl = rgba[2], a = rgba[3];

        // 6 faces (both sides for inside/outside visibility)
        emitDoubleQuad(pose, consumer, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0, r, g, bl, a); // North
        emitDoubleQuad(pose, consumer, x0, y0, z1, x0, y1, z1, x1, y1, z1, x1, y0, z1, r, g, bl, a); // South
        emitDoubleQuad(pose, consumer, x0, y0, z0, x0, y1, z0, x0, y1, z1, x0, y0, z1, r, g, bl, a); // West
        emitDoubleQuad(pose, consumer, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0, r, g, bl, a); // East
        emitDoubleQuad(pose, consumer, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1, r, g, bl, a); // Top
        emitDoubleQuad(pose, consumer, x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0, r, g, bl, a); // Bottom
    }

    private static void renderBoxWireframe(
            PoseStack.Pose pose, VertexConsumer consumer, AABB b, int[] rgba, float time, ClientFieldCache.ClientField field
    ) {
        drawBoxEdges(pose, consumer, b, rgba[0], rgba[1], rgba[2], rgba[3], 2.2f);
        // Animated horizontal scanline ring sliding up/down the box (reversed during Rewind!)
        float dir = field.mode == TimeMode.REWIND ? -1.0f : (field.mode == TimeMode.STASIS ? 0.0f : 1.0f);
        float t = field.mode == TimeMode.STASIS ? 0.5f : ((time * 0.45f * dir) % 1.0f + 1.0f) % 1.0f;
        double scanY = b.minY + (b.maxY - b.minY) * t;
        Vec3 c0 = new Vec3(b.minX, scanY, b.minZ);
        Vec3 c1 = new Vec3(b.maxX, scanY, b.minZ);
        Vec3 c2 = new Vec3(b.maxX, scanY, b.maxZ);
        Vec3 c3 = new Vec3(b.minX, scanY, b.maxZ);
        emitLine(pose, consumer, c0, c1, rgba[0], rgba[1], rgba[2], rgba[3], 1.8f);
        emitLine(pose, consumer, c1, c2, rgba[0], rgba[1], rgba[2], rgba[3], 1.8f);
        emitLine(pose, consumer, c2, c3, rgba[0], rgba[1], rgba[2], rgba[3], 1.8f);
        emitLine(pose, consumer, c3, c0, rgba[0], rgba[1], rgba[2], rgba[3], 1.8f);
    }

    private static void drawBoxEdges(
            PoseStack.Pose pose, VertexConsumer consumer, AABB b, int r, int g, int bl, int a, float width
    ) {
        Vec3 p000 = new Vec3(b.minX, b.minY, b.minZ);
        Vec3 p100 = new Vec3(b.maxX, b.minY, b.minZ);
        Vec3 p101 = new Vec3(b.maxX, b.minY, b.maxZ);
        Vec3 p001 = new Vec3(b.minX, b.minY, b.maxZ);
        Vec3 p010 = new Vec3(b.minX, b.maxY, b.minZ);
        Vec3 p110 = new Vec3(b.maxX, b.maxY, b.minZ);
        Vec3 p111 = new Vec3(b.maxX, b.maxY, b.maxZ);
        Vec3 p011 = new Vec3(b.minX, b.maxY, b.maxZ);

        // Bottom
        emitLine(pose, consumer, p000, p100, r, g, bl, a, width);
        emitLine(pose, consumer, p100, p101, r, g, bl, a, width);
        emitLine(pose, consumer, p101, p001, r, g, bl, a, width);
        emitLine(pose, consumer, p001, p000, r, g, bl, a, width);
        // Top
        emitLine(pose, consumer, p010, p110, r, g, bl, a, width);
        emitLine(pose, consumer, p110, p111, r, g, bl, a, width);
        emitLine(pose, consumer, p111, p011, r, g, bl, a, width);
        emitLine(pose, consumer, p011, p010, r, g, bl, a, width);
        // Verticals
        emitLine(pose, consumer, p000, p010, r, g, bl, a, width);
        emitLine(pose, consumer, p100, p110, r, g, bl, a, width);
        emitLine(pose, consumer, p101, p111, r, g, bl, a, width);
        emitLine(pose, consumer, p001, p011, r, g, bl, a, width);
    }

    private static void emitDoubleQuad(
            PoseStack.Pose pose, VertexConsumer consumer,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            int r, int g, int b, int a
    ) {
        emitQuad(pose, consumer, x0, y0, z0, x1, y1, z1, x2, y2, z2, x3, y3, z3, r, g, b, a);
        emitQuad(pose, consumer, x3, y3, z3, x2, y2, z2, x1, y1, z1, x0, y0, z0, r, g, b, a / 2);
    }

    private static void emitQuad(
            PoseStack.Pose pose, VertexConsumer consumer,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            int r, int g, int b, int a
    ) {
        consumer.addVertex(pose, x0, y0, z0).setColor(r, g, b, a);
        consumer.addVertex(pose, x1, y1, z1).setColor(r, g, b, a);
        consumer.addVertex(pose, x2, y2, z2).setColor(r, g, b, a);
        consumer.addVertex(pose, x3, y3, z3).setColor(r, g, b, a);
    }

    private static void emitLine(
            PoseStack.Pose pose, VertexConsumer consumer,
            Vec3 a, Vec3 b, int r, int g, int bl, int alpha, float lineWidth
    ) {
        float dx = (float) (b.x - a.x);
        float dy = (float) (b.y - a.y);
        float dz = (float) (b.z - a.z);
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-5f) return;
        float nx = dx / len, ny = dy / len, nz = dz / len;
        consumer.addVertex(pose, (float) a.x, (float) a.y, (float) a.z)
                .setColor(r, g, bl, alpha)
                .setNormal(pose, nx, ny, nz)
                .setLineWidth(lineWidth);
        consumer.addVertex(pose, (float) b.x, (float) b.y, (float) b.z)
                .setColor(r, g, bl, alpha)
                .setNormal(pose, nx, ny, nz)
                .setLineWidth(lineWidth);
    }
}
