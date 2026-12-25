package com.chronofield.client.render;

import java.util.Set;
import java.util.IdentityHashMap;
import java.util.Collections;
import com.chronofield.core.EraRegion;
import com.chronofield.block.EraShifterBlockEntity;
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

/**
 * World-space 3D renderer for ChronoField boundaries and Phase Caliper selection boxes:
 * - Translucent refractive-style mode-colored shell (geodesic UV sphere or cube faces)
 * - Animated prismatic wave rings / grid lines rotating & rippling according to field timeScale
 * - Mode-distinct color palettes (Cyan slowdown, Amber acceleration, Frosted Stasis, Violet Rewind, Emerald Loop)
 */
public final class ChronoFieldWorldRenderer {
    private static final int SPHERE_STACKS = 12;
    private static final int SPHERE_SLICES = 20;
    private static final int RING_SEGMENTS = 40;

    private static final double[] SPHERE_PHI = new double[SPHERE_STACKS + 1];
    private static final double[] SPHERE_SIN_PHI = new double[SPHERE_STACKS + 1];
    private static final double[] SPHERE_COS_PHI = new double[SPHERE_STACKS + 1];
    private static final double[] SPHERE_THETA = new double[SPHERE_SLICES + 1];
    private static final double[] SPHERE_COS_THETA = new double[SPHERE_SLICES + 1];
    private static final double[] SPHERE_SIN_THETA = new double[SPHERE_SLICES + 1];
    private static final double RING_STEP = 2.0 * Math.PI / RING_SEGMENTS;
    private static final double RING_COS_STEP = Math.cos(RING_STEP);
    private static final double RING_SIN_STEP = Math.sin(RING_STEP);
    private static final double[] RING_TILT_COS = {1.0, Math.cos(Math.PI / 3.0), Math.cos(-Math.PI / 3.0)};
    private static final double[] RING_TILT_SIN = {0.0, Math.sin(Math.PI / 3.0), Math.sin(-Math.PI / 3.0)};

    static {
        for (int i = 0; i <= SPHERE_STACKS; i++) {
            double phi = Math.PI * ((double) i / SPHERE_STACKS - 0.5);
            SPHERE_PHI[i] = phi;
            SPHERE_SIN_PHI[i] = Math.sin(phi);
            SPHERE_COS_PHI[i] = Math.cos(phi);
        }
        for (int j = 0; j <= SPHERE_SLICES; j++) {
            double th = 2.0 * Math.PI * j / SPHERE_SLICES;
            SPHERE_THETA[j] = th;
            SPHERE_COS_THETA[j] = Math.cos(th);
            SPHERE_SIN_THETA[j] = Math.sin(th);
        }
    }

    /** Era Shifters the client has loaded; gone ones are dropped while drawing their outlines. */
    public static final Set<EraShifterBlockEntity> ERA_SHIFTERS = Collections.newSetFromMap(new IdentityHashMap<>());

    private ChronoFieldWorldRenderer() {}

    private static void renderEraOutlines(Vec3 camPos, SubmitNodeCollector collector) {
        if (ERA_SHIFTERS.isEmpty()) return;
        ERA_SHIFTERS.removeIf(shifter -> shifter.isRemoved() || shifter.getLevel() != Minecraft.getInstance().level);
        PoseStack poseStack = new PoseStack();
        poseStack.translate(-camPos.x, -camPos.y, -camPos.z);
        for (EraShifterBlockEntity shifter : ERA_SHIFTERS) {
            if (!shifter.outline()) continue;
            EraRegion region = shifter.region();
            BlockPos center = shifter.getBlockPos();
            AABB box = new AABB(center.getX() - region.radius(), center.getY() + region.offset(),
                    center.getZ() - region.radius(), center.getX() + region.radius() + 1.0,
                    center.getY() + region.offset() + region.height(), center.getZ() + region.radius() + 1.0);
            collector.submitCustomGeometry(poseStack, RenderTypes.linesTranslucent(), (pose, consumer) ->
                    drawBoxEdges(pose, consumer, box, 196, 160, 255, 220, 2.5f));
        }
    }

    public static void submitFieldVisuals(LevelRenderState renderState, SubmitNodeCollector collector) {
        ClientFieldCache.ClientField[] fields = ClientFieldCache.getFieldArray();
        Vec3 camPos = renderState.cameraRenderState.pos;
        float timeSeconds = (renderState.gameTime + renderState.worldPartialTicks) / 20.0f;

        if (fields.length > 0) {
            var frustum = renderState.cameraRenderState.cullFrustum;
            boolean anyShell = false;
            boolean anyEdge = false;
            for (int i = 0; i < fields.length; i++) {
                ClientFieldCache.ClientField field = fields[i];
                if (!field.active || field.visibility == FieldVisibility.HIDDEN) continue;
                AABB cullBox = (field.mode == TimeMode.ANOMALY || field.expandDurationTicks > 0)
                        ? field.box.inflate(Math.max(0.5, field.expandTargetRadius - field.radius))
                        : field.box;
                if (frustum != null && !frustum.isVisible(cullBox)) continue;
                anyEdge = true;
                if (field.visibility == FieldVisibility.FULL) anyShell = true;
                if (anyShell) break;
            }

            if (anyShell || anyEdge) {
                PoseStack poseStack = new PoseStack();
                poseStack.translate(-camPos.x, -camPos.y, -camPos.z);

                // 1. Translucent refractive boundary shells (with frustum culling & visibility setting)
                if (anyShell) {
                    collector.submitCustomGeometry(poseStack, RenderTypes.debugQuads(), (pose, consumer) -> {
                        for (int i = 0; i < fields.length; i++) {
                            ClientFieldCache.ClientField field = fields[i];
                            if (!field.active || field.visibility != FieldVisibility.FULL) continue;
                            AABB cullBox = (field.mode == TimeMode.ANOMALY || field.expandDurationTicks > 0)
                                    ? field.box.inflate(Math.max(0.5, field.expandTargetRadius - field.radius))
                                    : field.box;
                            if (frustum != null && !frustum.isVisible(cullBox)) continue;
                            int rgba = getFieldShellColor(field, timeSeconds);
                            if (field.shape == FieldShape.SPHERE) {
                                double renderRadius = field.computeRenderRadius(renderState.worldPartialTicks);
                                renderSphereShell(pose, consumer, field.center, renderRadius, rgba, timeSeconds, field);
                            } else {
                                renderBoxShell(pose, consumer, field.box, rgba);
                            }
                        }
                    });
                }

                // 2. Animated prismatic boundary rings & edge wireframes (with frustum culling & visibility setting)
                if (anyEdge) {
                    collector.submitCustomGeometry(poseStack, RenderTypes.linesTranslucent(), (pose, consumer) -> {
                        for (int i = 0; i < fields.length; i++) {
                            ClientFieldCache.ClientField field = fields[i];
                            if (!field.active || field.visibility == FieldVisibility.HIDDEN) continue;
                            AABB cullBox = (field.mode == TimeMode.ANOMALY || field.expandDurationTicks > 0)
                                    ? field.box.inflate(Math.max(0.5, field.expandTargetRadius - field.radius))
                                    : field.box;
                            if (frustum != null && !frustum.isVisible(cullBox)) continue;
                            int rgba = getFieldEdgeColor(field, timeSeconds);
                            if (field.shape == FieldShape.SPHERE) {
                                double renderRadius = field.computeRenderRadius(renderState.worldPartialTicks);
                                renderSphereRings(pose, consumer, field.center, renderRadius, rgba, timeSeconds, field);
                            } else {
                                renderBoxWireframe(pose, consumer, field.box, rgba, timeSeconds, field);
                            }
                        }
                    });
                }
            }
        }

        renderEraOutlines(camPos, collector);

        // 3. Render Phase Caliper Pos1/Pos2 selection preview, Chain beams, and Foresight Lens overlays
        renderCaliperOverlays(camPos, fields, collector);
        ForesightRenderer.render(camPos, renderState.worldPartialTicks, collector);
    }

    private static void renderCaliperOverlays(
            Vec3 camPos, ClientFieldCache.ClientField[] fields, SubmitNodeCollector collector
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
                        emitLine(pose, consumer,
                                master.center.x, master.center.y, master.center.z,
                                follower.center.x, follower.center.y, follower.center.z,
                                195, 130, 255, 220, 2.5f);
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

        collector.submitCustomGeometry(poseStack, RenderTypes.linesTranslucent(), (pose, consumer) ->
                drawBoxEdges(pose, consumer, box, 255, 220, 64, 220, 2.5f)
        );
    }

    private static int packRgba(int r, int g, int b, int a) {
        return ((r & 0xFF) << 24) | ((g & 0xFF) << 16) | ((b & 0xFF) << 8) | (a & 0xFF);
    }

    private static int getFieldShellColor(ClientFieldCache.ClientField field, float time) {
        if (field.pausedUnloaded || field.starvedOfFlux) {
            return packRgba(120, 120, 130, 26);
        }
        float pulse = 0.85f + 0.15f * (float) Math.sin(time * 2.5f);
        return switch (field.mode) {
            case STASIS -> packRgba(215, 232, 248, (int) (46 * pulse));
            case REWIND -> packRgba(192, 100, 255, (int) (54 * pulse));
            case LOOP -> packRgba(46, 218, 162, (int) (44 * pulse));
            case ANOMALY -> {
                float phase = time * 2.3f;
                int cr = (int) (155 + 100 * Math.sin(phase));
                int cg = (int) (130 + 110 * Math.sin(phase + 2.1f));
                int cb = (int) (165 + 90 * Math.sin(phase + 4.2f));
                yield packRgba(cr, cg, cb, (int) (58 * pulse));
            }
            case KINETIC -> {
                float t = Math.clamp((float) ((field.effectiveScale - 0.05) / 1.45), 0.0f, 1.0f);
                int cr = (int) (34 + t * 220);
                int cg = (int) (211 - t * 145);
                int cb = (int) (238 - t * 165);
                yield packRgba(cr, cg, cb, (int) (46 * pulse));
            }
            case PULSE -> {
                float warn = field.pulseTicksUntilSwitch <= 10 ? 1.35f : 1.0f;
                int a = Math.min(95, (int) (46 * pulse * warn));
                if (field.effectiveScale == 0.0) yield packRgba(215, 232, 248, a);
                if (field.effectiveScale < 0.99) yield packRgba(45, 185, 250, a);
                if (field.effectiveScale > 1.01) yield packRgba(250, 175, 40, a);
                yield packRgba(160, 210, 235, 24);
            }
            case DILATION -> {
                if (field.effectiveScale < 0.99) {
                    yield packRgba(45, 185, 250, (int) (42 * pulse));
                } else if (field.effectiveScale > 1.01) {
                    yield packRgba(250, 175, 40, (int) (46 * pulse));
                } else {
                    yield packRgba(160, 210, 235, 22);
                }
            }
        };
    }

    private static int getFieldEdgeColor(ClientFieldCache.ClientField field, float time) {
        if (field.overloaded) {
            int flash = ((int) (time * 8.0f) % 2 == 0) ? 255 : 140;
            return packRgba(255, 65, 65, flash);
        }
        if (field.pausedUnloaded || field.starvedOfFlux) {
            return packRgba(150, 150, 165, 120);
        }
        return switch (field.mode) {
            case STASIS -> packRgba(235, 246, 255, 195);
            case REWIND -> packRgba(225, 135, 255, 220);
            case LOOP -> packRgba(75, 245, 185, 210);
            case ANOMALY -> {
                float phase = time * 4.5f;
                int cr = (int) (180 + 75 * Math.sin(phase));
                int cg = (int) (140 + 115 * Math.sin(phase + 2.4f));
                int cb = (int) (200 + 55 * Math.sin(phase + 4.8f));
                yield packRgba(cr, cg, cb, 235);
            }
            case KINETIC -> {
                float t = Math.clamp((float) ((field.effectiveScale - 0.05) / 1.45), 0.0f, 1.0f);
                int cr = (int) (75 + t * 180);
                int cg = (int) (235 - t * 155);
                int cb = (int) (255 - t * 175);
                yield packRgba(cr, cg, cb, 220);
            }
            case PULSE -> {
                int alpha = field.pulseTicksUntilSwitch <= 10 ? 255 : 210;
                if (field.effectiveScale == 0.0) yield packRgba(235, 246, 255, alpha);
                if (field.effectiveScale < 0.99) yield packRgba(80, 220, 255, alpha);
                if (field.effectiveScale > 1.01) yield packRgba(255, 200, 70, alpha);
                yield packRgba(180, 220, 240, 150);
            }
            case DILATION -> {
                if (field.effectiveScale < 0.99) {
                    yield packRgba(80, 220, 255, 200);
                } else if (field.effectiveScale > 1.01) {
                    yield packRgba(255, 200, 70, 215);
                } else {
                    yield packRgba(180, 220, 240, 110);
                }
            }
        };
    }

    private static void renderSphereShell(
            PoseStack.Pose pose, VertexConsumer consumer,
            Vec3 center, double radius, int rgba, float time, ClientFieldCache.ClientField field
    ) {
        int r = (rgba >>> 24) & 0xFF, g = (rgba >>> 16) & 0xFF, b = (rgba >>> 8) & 0xFF, baseA = rgba & 0xFF;
        float speed = field.mode == TimeMode.REWIND ? -2.2f : (field.mode == TimeMode.STASIS ? 0.0f : (field.mode == TimeMode.ANOMALY ? 2.4f : (float) field.effectiveScale));
        float phase = time * (0.4f + 0.6f * speed);
        double cx = center.x, cy = center.y, cz = center.z;

        for (int i = 0; i < SPHERE_STACKS; i++) {
            double phi0 = SPHERE_PHI[i];
            float y00 = (float) (cy + radius * SPHERE_SIN_PHI[i]);
            float y11 = (float) (cy + radius * SPHERE_SIN_PHI[i + 1]);
            double rad0 = radius * SPHERE_COS_PHI[i];
            double rad1 = radius * SPHERE_COS_PHI[i + 1];

            for (int j = 0; j < SPHERE_SLICES; j++) {
                double cos0 = SPHERE_COS_THETA[j], sin0 = SPHERE_SIN_THETA[j];
                double cos1 = SPHERE_COS_THETA[j + 1], sin1 = SPHERE_SIN_THETA[j + 1];

                float wave = 0.72f + 0.28f * (float) Math.sin(phi0 * 4.0 + SPHERE_THETA[j] * 2.0 + phase * 3.0);
                int a = Math.clamp((int) (baseA * wave), 8, 220);

                float x00 = (float) (cx + rad0 * cos0);
                float z00 = (float) (cz + rad0 * sin0);
                float x10 = (float) (cx + rad0 * cos1);
                float z10 = (float) (cz + rad0 * sin1);
                float x11 = (float) (cx + rad1 * cos1);
                float z11 = (float) (cz + rad1 * sin1);
                float x01 = (float) (cx + rad1 * cos0);
                float z01 = (float) (cz + rad1 * sin0);

                // Front & back winding so shell is visible from both outside and inside
                emitQuad(pose, consumer, x00, y00, z00, x10, y00, z10, x11, y11, z11, x01, y11, z01, r, g, b, a);
                emitQuad(pose, consumer, x01, y11, z01, x11, y11, z11, x10, y00, z10, x00, y00, z00, r, g, b, a / 2);
            }
        }
    }

    private static void renderSphereRings(
            PoseStack.Pose pose, VertexConsumer consumer,
            Vec3 center, double radius, int rgba, float time, ClientFieldCache.ClientField field
    ) {
        int red = (rgba >>> 24) & 0xFF, g = (rgba >>> 16) & 0xFF, b = (rgba >>> 8) & 0xFF, alpha = rgba & 0xFF;
        float rot = field.mode == TimeMode.STASIS ? 0.0f : (field.mode == TimeMode.ANOMALY ? time * 1.9f : time * (float) (field.mode == TimeMode.REWIND ? -1.4 : 0.45 * Math.max(0.2, field.effectiveScale)));
        double rad = radius + 0.02;
        double cx = center.x, cy = center.y, cz = center.z;

        // Equatorial ring + 2 tilted temporal gyroscope rings (rotation recurrence: 6 trig calls total instead of 240!)
        for (int ring = 0; ring < 3; ring++) {
            double cTilt = RING_TILT_COS[ring];
            double sTilt = RING_TILT_SIN[ring];
            double spin = rot + ring * 1.1;
            double cYaw = Math.cos(spin * 0.4);
            double sYaw = Math.sin(spin * 0.4);

            double cosA = Math.cos(spin);
            double sinA = Math.sin(spin);
            double lx0 = rad * cosA;
            double lz0 = rad * sinA;
            double ry0 = -lz0 * sTilt;
            double rz0 = lz0 * cTilt;
            double px = cx + lx0 * cYaw + rz0 * sYaw;
            double py = cy + ry0;
            double pz = cz - lx0 * sYaw + rz0 * cYaw;

            for (int i = 1; i <= RING_SEGMENTS; i++) {
                double nextCos = cosA * RING_COS_STEP - sinA * RING_SIN_STEP;
                double nextSin = sinA * RING_COS_STEP + cosA * RING_SIN_STEP;
                cosA = nextCos;
                sinA = nextSin;
                double lx1 = rad * cosA;
                double lz1 = rad * sinA;
                double ry1 = -lz1 * sTilt;
                double rz1 = lz1 * cTilt;
                double nx = cx + lx1 * cYaw + rz1 * sYaw;
                double ny = cy + ry1;
                double nz = cz - lx1 * sYaw + rz1 * cYaw;

                emitLine(pose, consumer, px, py, pz, nx, ny, nz, red, g, b, alpha, 2.0f);
                px = nx;
                py = ny;
                pz = nz;
            }
        }
    }

    private static void renderBoxShell(PoseStack.Pose pose, VertexConsumer consumer, AABB b, int rgba) {
        float x0 = (float) b.minX, y0 = (float) b.minY, z0 = (float) b.minZ;
        float x1 = (float) b.maxX, y1 = (float) b.maxY, z1 = (float) b.maxZ;
        int r = (rgba >>> 24) & 0xFF, g = (rgba >>> 16) & 0xFF, bl = (rgba >>> 8) & 0xFF, a = rgba & 0xFF;

        // 6 faces (both sides for inside/outside visibility)
        emitDoubleQuad(pose, consumer, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0, r, g, bl, a); // North
        emitDoubleQuad(pose, consumer, x0, y0, z1, x0, y1, z1, x1, y1, z1, x1, y0, z1, r, g, bl, a); // South
        emitDoubleQuad(pose, consumer, x0, y0, z0, x0, y1, z0, x0, y1, z1, x0, y0, z1, r, g, bl, a); // West
        emitDoubleQuad(pose, consumer, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0, r, g, bl, a); // East
        emitDoubleQuad(pose, consumer, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1, r, g, bl, a); // Top
        emitDoubleQuad(pose, consumer, x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0, r, g, bl, a); // Bottom
    }

    private static void renderBoxWireframe(
            PoseStack.Pose pose, VertexConsumer consumer, AABB b, int rgba, float time, ClientFieldCache.ClientField field
    ) {
        int r = (rgba >>> 24) & 0xFF, g = (rgba >>> 16) & 0xFF, bl = (rgba >>> 8) & 0xFF, a = rgba & 0xFF;
        drawBoxEdges(pose, consumer, b, r, g, bl, a, 2.2f);
        // Animated horizontal scanline ring sliding up/down the box (reversed during Rewind!)
        float dir = field.mode == TimeMode.REWIND ? -1.0f : (field.mode == TimeMode.STASIS ? 0.0f : 1.0f);
        float t = field.mode == TimeMode.STASIS ? 0.5f : ((time * 0.45f * dir) % 1.0f + 1.0f) % 1.0f;
        double scanY = b.minY + (b.maxY - b.minY) * t;
        emitLine(pose, consumer, b.minX, scanY, b.minZ, b.maxX, scanY, b.minZ, r, g, bl, a, 1.8f);
        emitLine(pose, consumer, b.maxX, scanY, b.minZ, b.maxX, scanY, b.maxZ, r, g, bl, a, 1.8f);
        emitLine(pose, consumer, b.maxX, scanY, b.maxZ, b.minX, scanY, b.maxZ, r, g, bl, a, 1.8f);
        emitLine(pose, consumer, b.minX, scanY, b.maxZ, b.minX, scanY, b.minZ, r, g, bl, a, 1.8f);
    }

    private static void drawBoxEdges(
            PoseStack.Pose pose, VertexConsumer consumer, AABB b, int r, int g, int bl, int a, float width
    ) {
        double x0 = b.minX, y0 = b.minY, z0 = b.minZ;
        double x1 = b.maxX, y1 = b.maxY, z1 = b.maxZ;

        // Bottom
        emitLine(pose, consumer, x0, y0, z0, x1, y0, z0, r, g, bl, a, width);
        emitLine(pose, consumer, x1, y0, z0, x1, y0, z1, r, g, bl, a, width);
        emitLine(pose, consumer, x1, y0, z1, x0, y0, z1, r, g, bl, a, width);
        emitLine(pose, consumer, x0, y0, z1, x0, y0, z0, r, g, bl, a, width);
        // Top
        emitLine(pose, consumer, x0, y1, z0, x1, y1, z0, r, g, bl, a, width);
        emitLine(pose, consumer, x1, y1, z0, x1, y1, z1, r, g, bl, a, width);
        emitLine(pose, consumer, x1, y1, z1, x0, y1, z1, r, g, bl, a, width);
        emitLine(pose, consumer, x0, y1, z1, x0, y1, z0, r, g, bl, a, width);
        // Verticals
        emitLine(pose, consumer, x0, y0, z0, x0, y1, z0, r, g, bl, a, width);
        emitLine(pose, consumer, x1, y0, z0, x1, y1, z0, r, g, bl, a, width);
        emitLine(pose, consumer, x1, y0, z1, x1, y1, z1, r, g, bl, a, width);
        emitLine(pose, consumer, x0, y0, z1, x0, y1, z1, r, g, bl, a, width);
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
            double ax, double ay, double az,
            double bx, double by, double bz,
            int r, int g, int bl, int alpha, float lineWidth
    ) {
        float dx = (float) (bx - ax);
        float dy = (float) (by - ay);
        float dz = (float) (bz - az);
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-5f) return;
        float nx = dx / len, ny = dy / len, nz = dz / len;
        consumer.addVertex(pose, (float) ax, (float) ay, (float) az)
                .setColor(r, g, bl, alpha)
                .setNormal(pose, nx, ny, nz)
                .setLineWidth(lineWidth);
        consumer.addVertex(pose, (float) bx, (float) by, (float) bz)
                .setColor(r, g, bl, alpha)
                .setNormal(pose, nx, ny, nz)
                .setLineWidth(lineWidth);
    }
}
