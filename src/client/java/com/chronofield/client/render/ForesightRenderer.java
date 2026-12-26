package com.chronofield.client.render;

import com.chronofield.block.ProjectileRedirectorBlock;
import com.chronofield.item.ChronoOrbItem;
import com.chronofield.item.ForesightLensItem;
import com.chronofield.network.ForesightSyncPayload;
import com.chronofield.registry.ModRegistry;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.EggItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SnowballItem;
import net.minecraft.world.item.TridentItem;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayList;
import java.util.List;

/**
 * Client-side 3D renderer for the Foresight Lens:
 * 1. Predicts & renders projectile trajectories and final impact points (held weapons AND nearby
 *    flying projectiles, accounting for gravity, drag, and up to 3 Projectile Redirector bounces).
 * 2. Renders translucent Echo Phantom silhouettes for players and faint ghostly prisms for mobs
 *    at Rewind earliest start points and Pocket Watch / Time Lock return destinations.
 */
public final class ForesightRenderer {
    private static final int MAX_FLYING_PROJECTILES = 24;
    private static final double PROJECTILE_RANGE = 40.0;
    private static final int MAX_SIM_STEPS = 70;
    private static final int MAX_BOUNCES = 3;

    private static final int[] COLOR_REWIND_PLAYER = {195, 125, 255};
    private static final int[] COLOR_REWIND_MOB = {185, 145, 255};
    private static final int[] COLOR_WATCH_PLAYER = {64, 220, 235};
    private static final int[] COLOR_WATCH_SELF = {75, 245, 195};
    private static final int[] COLOR_BOOKMARK_SELF = {255, 210, 80};
    private static final int[] COLOR_DEFAULT = {200, 200, 220};

    private static volatile List<ForesightSyncPayload.Marker> serverMarkers = List.of();

    private ForesightRenderer() {}

    public static void handleSync(ForesightSyncPayload payload) {
        serverMarkers = payload.markers();
    }

    private static long cachedProjectileTick = Long.MIN_VALUE;
    private static List<TrajectoryResult> cachedProjectileTrajectories = List.of();

    public static void clear() {
        serverMarkers = List.of();
        cachedProjectileTick = Long.MIN_VALUE;
        cachedProjectileTrajectories = List.of();
    }

    private record TrajectoryResult(List<Vec3> points, Vec3 impactPoint, boolean hitRedirector) {}

    public static void render(Vec3 camPos, float partialTicks, SubmitNodeCollector collector) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || !ForesightLensItem.isActiveFor(player)) {
            return;
        }

        List<TrajectoryResult> trajectories = collectTrajectories(level, player, partialTicks);
        List<ForesightSyncPayload.Marker> markers = serverMarkers;
        if (trajectories.isEmpty() && markers.isEmpty()) return;

        PoseStack poseStack = new PoseStack();
        poseStack.translate(-camPos.x, -camPos.y, -camPos.z);

        // 1. Lines: projectile arcs, impact rings, and tether lines to ghost endpoints
        collector.submitCustomGeometry(poseStack, RenderTypes.linesTranslucent(), (pose, consumer) -> {
            for (TrajectoryResult tr : trajectories) {
                int r = tr.hitRedirector ? 56 : 255;
                int g = tr.hitRedirector ? 225 : 215;
                int b = tr.hitRedirector ? 255 : 95;
                List<Vec3> pts = tr.points;
                for (int i = 0; i + 1 < pts.size(); i++) {
                    Vec3 a = pts.get(i);
                    Vec3 c = pts.get(i + 1);
                    int alpha = Math.max(70, 210 - (i * 2));
                    emitLine(pose, consumer, a.x, a.y, a.z, c.x, c.y, c.z, r, g, b, alpha, 2.0f);
                }
                if (tr.impactPoint != null) {
                    emitImpactCross(pose, consumer, tr.impactPoint, r, g, b, 235);
                }
            }

            // Tether lines from current entity position to its rewind / watch destination
            for (ForesightSyncPayload.Marker m : markers) {
                int[] rgb = colorForMarker(m.kind());
                Entity e = m.entityId() >= 0 ? level.getEntity(m.entityId()) : null;
                if (e != null) {
                    Vec3 cur = e.getPosition(partialTicks).add(0.0, e.getBbHeight() * 0.5, 0.0);
                    Vec3 dst = new Vec3(m.x(), m.y() + m.height() * 0.5, m.z());
                    if (cur.distanceToSqr(dst) > 0.25) {
                        emitLine(pose, consumer, cur.x, cur.y, cur.z, dst.x, dst.y, dst.z,
                                rgb[0], rgb[1], rgb[2], 145, 1.5f);
                    }
                }
                emitGroundRing(pose, consumer, m.x(), m.y() + 0.04, m.z(),
                        Math.max(0.35, m.width() * 0.65), rgb[0], rgb[1], rgb[2], 190);
            }
        });

        // 2. Translucent ghost figures (Echo Phantom style for players, faint prism for mobs)
        if (!markers.isEmpty()) {
            collector.submitCustomGeometry(poseStack, RenderTypes.debugQuads(), (pose, consumer) -> {
                for (ForesightSyncPayload.Marker m : markers) {
                    int[] rgb = colorForMarker(m.kind());
                    if (m.kind() == ForesightSyncPayload.KIND_REWIND_MOB) {
                        drawMobGhost(pose, consumer, m.x(), m.y(), m.z(), m.width(), m.height(),
                                rgb[0], rgb[1], rgb[2], 82);
                    } else {
                        drawPlayerGhost(pose, consumer, m.x(), m.y(), m.z(), m.yRot(),
                                rgb[0], rgb[1], rgb[2], 110);
                    }
                }
            });
        }
    }

    private static int[] colorForMarker(byte kind) {
        return switch (kind) {
            case ForesightSyncPayload.KIND_REWIND_PLAYER -> COLOR_REWIND_PLAYER;
            case ForesightSyncPayload.KIND_REWIND_MOB -> COLOR_REWIND_MOB;
            case ForesightSyncPayload.KIND_WATCH_PLAYER -> COLOR_WATCH_PLAYER;
            case ForesightSyncPayload.KIND_WATCH_SELF -> COLOR_WATCH_SELF;
            case ForesightSyncPayload.KIND_BOOKMARK_SELF -> COLOR_BOOKMARK_SELF;
            default -> COLOR_DEFAULT;
        };
    }

    private static List<TrajectoryResult> collectTrajectories(ClientLevel level, Player player, float partialTicks) {
        List<TrajectoryResult> results = new ArrayList<>(6);

        // 1. Held weapon / throwable trajectory prediction
        TrajectoryResult held = predictHeldItem(level, player, partialTicks);
        if (held != null) {
            results.add(held);
        }

        // 2. Airborne projectile entities within range (cached per client tick to avoid 100+ FPS raycast spikes)
        long gameTime = level.getGameTime();
        if (gameTime != cachedProjectileTick) {
            cachedProjectileTick = gameTime;
            AABB search = player.getBoundingBox().inflate(PROJECTILE_RANGE);
            List<Projectile> projectiles = level.getEntitiesOfClass(Projectile.class, search,
                    p -> !p.isRemoved() && p.getDeltaMovement().lengthSqr() > 0.0025);
            int count = Math.min(MAX_FLYING_PROJECTILES, projectiles.size());
            if (count == 0) {
                cachedProjectileTrajectories = List.of();
            } else {
                List<TrajectoryResult> computed = new ArrayList<>(count);
                for (int i = 0; i < count; i++) {
                    Projectile p = projectiles.get(i);
                    double gravity = 0.03;
                    double drag = 0.99;
                    if (p instanceof AbstractArrow) {
                        gravity = 0.05;
                        drag = 0.99;
                    } else if (p instanceof AbstractHurtingProjectile) {
                        gravity = 0.0;
                        drag = 1.0;
                    } else if (p instanceof ThrowableItemProjectile) {
                        gravity = 0.03;
                        drag = 0.99;
                    }
                    computed.add(simulateTrajectory(level, p.position(), p.getDeltaMovement(), gravity, drag));
                }
                cachedProjectileTrajectories = computed;
            }
        }
        results.addAll(cachedProjectileTrajectories);

        return results;
    }

    private static TrajectoryResult predictHeldItem(ClientLevel level, Player player, float partialTicks) {
        if (player.isUsingItem()) {
            TrajectoryResult useRes = predictStack(level, player, player.getUseItem(), true, partialTicks);
            if (useRes != null) return useRes;
        }
        TrajectoryResult mainRes = predictStack(level, player, player.getMainHandItem(), false, partialTicks);
        if (mainRes != null) return mainRes;
        return predictStack(level, player, player.getOffhandItem(), false, partialTicks);
    }

    private static TrajectoryResult predictStack(ClientLevel level, Player player, ItemStack stack,
                                                 boolean isUsing, float partialTicks) {
        if (stack.isEmpty()) return null;

        Item item = stack.getItem();
        double speed;
        double gravity;
        double drag = 0.99;

        if (item instanceof BowItem && isUsing) {
            int used = player.getTicksUsingItem();
            float power = BowItem.getPowerForTime(used);
            if (power < 0.1f) return null;
            speed = power * 3.0;
            gravity = 0.05;
        } else if (item instanceof CrossbowItem) {
            ChargedProjectiles charged = stack.get(DataComponents.CHARGED_PROJECTILES);
            if (charged == null || charged.isEmpty()) return null;
            speed = 3.15;
            gravity = 0.05;
        } else if (item instanceof TridentItem && isUsing) {
            speed = 2.5;
            gravity = 0.05;
        } else if (item == Items.ENDER_PEARL || item instanceof SnowballItem
                || item instanceof EggItem || item instanceof ChronoOrbItem) {
            speed = 1.5;
            gravity = 0.03;
        } else {
            return null;
        }

        Vec3 eye = player.getEyePosition(partialTicks);
        Vec3 dir = player.getViewVector(partialTicks).normalize();
        Vec3 start = eye.add(0.0, -0.1, 0.0);
        return simulateTrajectory(level, start, dir.scale(speed), gravity, drag);
    }

    private static TrajectoryResult simulateTrajectory(
            ClientLevel level, Vec3 startPos, Vec3 startVel, double gravity, double drag
    ) {
        List<Vec3> points = new ArrayList<>(24);
        Vec3 pos = startPos;
        Vec3 vel = startVel;
        Vec3 impact = null;
        boolean hitRedirector = false;
        int bounces = 0;

        points.add(pos);
        for (int i = 0; i < MAX_SIM_STEPS; i++) {
            Vec3 next = pos.add(vel);
            BlockHitResult hit = level.clip(new ClipContext(
                    pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, CollisionContext.empty()));
            if (hit.getType() != HitResult.Type.MISS) {
                BlockPos hitPos = hit.getBlockPos();
                BlockState state = level.getBlockState(hitPos);
                points.add(hit.getLocation());
                if (state.is(ModRegistry.PROJECTILE_REDIRECTOR_BLOCK)
                        && state.hasProperty(ProjectileRedirectorBlock.FACING)
                        && bounces < MAX_BOUNCES) {
                    hitRedirector = true;
                    bounces++;
                    Direction facing = state.getValue(ProjectileRedirectorBlock.FACING);
                    double spd = Math.max(0.5, vel.length());
                    vel = Vec3.atLowerCornerOf(facing.getUnitVec3i()).scale(spd);
                    pos = Vec3.atCenterOf(hitPos).add(Vec3.atLowerCornerOf(facing.getUnitVec3i()).scale(0.65));
                    points.add(pos);
                    continue;
                }
                impact = hit.getLocation();
                break;
            }
            pos = next;
            points.add(pos);
            vel = vel.scale(drag).add(0.0, -gravity, 0.0);
            if (pos.y < level.getMinY() - 16) {
                impact = pos;
                break;
            }
        }
        if (impact == null && points.size() > 1) {
            impact = points.getLast();
        }
        return new TrajectoryResult(points, impact, hitRedirector);
    }

    private static void drawPlayerGhost(
            PoseStack.Pose pose, VertexConsumer c,
            double x, double y, double z, float yRotDeg,
            int r, int g, int b, int a
    ) {
        double rad = Math.toRadians(-yRotDeg);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);
        float fx = (float) x, fy = (float) y, fz = (float) z;
        // Legs
        rotBox(pose, c, fx, fy, fz, cos, sin, -0.22f, 0.0f, -0.11f, -0.02f, 0.72f, 0.11f, r, g, b, a);
        rotBox(pose, c, fx, fy, fz, cos, sin, 0.02f, 0.0f, -0.11f, 0.22f, 0.72f, 0.11f, r, g, b, a);
        // Torso
        rotBox(pose, c, fx, fy, fz, cos, sin, -0.24f, 0.72f, -0.12f, 0.24f, 1.38f, 0.12f, r, g, b, a + 15);
        // Arms
        rotBox(pose, c, fx, fy, fz, cos, sin, -0.44f, 0.74f, -0.10f, -0.24f, 1.36f, 0.10f, r, g, b, a);
        rotBox(pose, c, fx, fy, fz, cos, sin, 0.24f, 0.74f, -0.10f, 0.44f, 1.36f, 0.10f, r, g, b, a);
        // Head
        rotBox(pose, c, fx, fy, fz, cos, sin, -0.22f, 1.40f, -0.22f, 0.22f, 1.84f, 0.22f,
                Math.min(255, r + 40), Math.min(255, g + 30), Math.min(255, b + 30), a + 25);
    }

    private static void drawMobGhost(
            PoseStack.Pose pose, VertexConsumer c,
            double x, double y, double z, float width, float height,
            int r, int g, int b, int a
    ) {
        float hw = Math.max(0.2f, width * 0.5f);
        float fx = (float) x, fy = (float) y, fz = (float) z;
        drawBox(pose, c, fx - hw, fy, fz - hw, fx + hw, fy + height, fz + hw, r, g, b, a);
    }

    private static void rotBox(
            PoseStack.Pose pose, VertexConsumer c,
            float ox, float oy, float oz, float cos, float sin,
            float x0, float y0, float z0, float x1, float y1, float z1,
            int r, int g, int b, int a
    ) {
        float x000 = ox + x0 * cos + z0 * sin, z000 = oz - x0 * sin + z0 * cos;
        float x100 = ox + x1 * cos + z0 * sin, z100 = oz - x1 * sin + z0 * cos;
        float x001 = ox + x0 * cos + z1 * sin, z001 = oz - x0 * sin + z1 * cos;
        float x101 = ox + x1 * cos + z1 * sin, z101 = oz - x1 * sin + z1 * cos;
        float wy0 = oy + y0, wy1 = oy + y1;
        quadRaw(pose, c, x000, wy0, z000, x100, wy0, z100, x100, wy1, z100, x000, wy1, z000, r, g, b, a);
        quadRaw(pose, c, x001, wy0, z001, x001, wy1, z001, x101, wy1, z101, x101, wy0, z101, r, g, b, a);
        quadRaw(pose, c, x000, wy0, z000, x000, wy1, z000, x001, wy1, z001, x001, wy0, z001, r, g, b, a);
        quadRaw(pose, c, x100, wy0, z100, x101, wy0, z101, x101, wy1, z101, x100, wy1, z100, r, g, b, a);
        quadRaw(pose, c, x000, wy1, z000, x100, wy1, z100, x101, wy1, z101, x001, wy1, z001, r, g, b, a);
        quadRaw(pose, c, x000, wy0, z000, x001, wy0, z001, x101, wy0, z101, x100, wy0, z100, r, g, b, a);
    }

    private static void drawBox(
            PoseStack.Pose pose, VertexConsumer c,
            float x0, float y0, float z0, float x1, float y1, float z1,
            int r, int g, int b, int a
    ) {
        quadRaw(pose, c, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0, r, g, b, a);
        quadRaw(pose, c, x0, y0, z1, x0, y1, z1, x1, y1, z1, x1, y0, z1, r, g, b, a);
        quadRaw(pose, c, x0, y0, z0, x0, y1, z0, x0, y1, z1, x0, y0, z1, r, g, b, a);
        quadRaw(pose, c, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0, r, g, b, a);
        quadRaw(pose, c, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1, r, g, b, a);
        quadRaw(pose, c, x0, y0, z0, x0, y0, z1, x1, y0, z1, x1, y0, z0, r, g, b, a);
    }

    private static void quadRaw(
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

    private static void emitImpactCross(PoseStack.Pose pose, VertexConsumer c, Vec3 p, int r, int g, int b, int a) {
        double s = 0.25;
        emitLine(pose, c, p.x - s, p.y, p.z, p.x + s, p.y, p.z, r, g, b, a, 2.5f);
        emitLine(pose, c, p.x, p.y - s, p.z, p.x, p.y + s, p.z, r, g, b, a, 2.5f);
        emitLine(pose, c, p.x, p.y, p.z - s, p.x, p.y, p.z + s, r, g, b, a, 2.5f);
    }

    private static void emitGroundRing(PoseStack.Pose pose, VertexConsumer c, double cx, double cy, double cz,
                                       double radius, int r, int g, int b, int a) {
        int segs = 16;
        double prevX = cx + radius;
        double prevZ = cz;
        for (int i = 1; i <= segs; i++) {
            double ang = 2.0 * Math.PI * i / segs;
            double nx = cx + Math.cos(ang) * radius;
            double nz = cz + Math.sin(ang) * radius;
            emitLine(pose, c, prevX, cy, prevZ, nx, cy, nz, r, g, b, a, 1.5f);
            prevX = nx;
            prevZ = nz;
        }
    }

    private static void emitLine(PoseStack.Pose pose, VertexConsumer c,
                                 double x0, double y0, double z0, double x1, double y1, double z1,
                                 int r, int g, int b, int a, float width) {
        float dx = (float) (x1 - x0);
        float dy = (float) (y1 - y0);
        float dz = (float) (z1 - z0);
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = len > 1.0E-5f ? dx / len : 0.0f;
        float ny = len > 1.0E-5f ? dy / len : 1.0f;
        float nz = len > 1.0E-5f ? dz / len : 0.0f;
        c.addVertex(pose, (float) x0, (float) y0, (float) z0).setColor(r, g, b, a).setNormal(pose, nx, ny, nz).setLineWidth(width);
        c.addVertex(pose, (float) x1, (float) y1, (float) z1).setColor(r, g, b, a).setNormal(pose, nx, ny, nz).setLineWidth(width);
    }
}
