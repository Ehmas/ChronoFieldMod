package com.chronofield.client.render;

import com.chronofield.client.ClientFieldCache;
import com.chronofield.core.TimeMode;
import com.chronofield.item.PhaseCaliperItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.ArrayList;
import java.util.List;

/**
 * Client HUD Renderer:
 * 1. Renders subtle immersive screen-edge temporal tint when the player stands inside a ChronoField
 *    (frosted Stasis haze, violet Rewind chromatic border, cool cyan slowdown, warm amber acceleration).
 * 2. When holding Phase Caliper, renders a clean technical telemetry HUD displaying active field(s),
 *    time scale, accumulator, Temporal Flux, Rewind buffer, Loop progress, TPS budget & OVERLOADED alerts,
 *    plus targeted entity temporal state and Pos1/Pos2/Link bindings.
 */
public final class PhaseCaliperHud {
    private PhaseCaliperHud() {}

    public static void extractHud(GuiGraphicsExtractor graphics) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null) return;

        int w = graphics.guiWidth();
        int h = graphics.guiHeight();

        // 1. Subtle immersive interior screen-edge overlay when standing inside a ChronoField
        ClientFieldCache.ClientField inside = ClientFieldCache.findPrimaryAt(
                player.getX(), player.getEyeY(), player.getZ()
        );
        if (inside != null && inside.isOperational()) {
            renderFieldImmersionOverlay(graphics, w, h, inside);
        }

        // 2. Phase Caliper Inspection & Debug Telemetry HUD
        ItemStack caliper = getHeldCaliper(player);
        if (caliper.isEmpty()) return;

        renderCaliperTelemetry(graphics, mc, player, caliper, inside);
    }

    private static void renderFieldImmersionOverlay(
            GuiGraphicsExtractor graphics, int w, int h, ClientFieldCache.ClientField field
    ) {
        int tintColor;
        int borderColor;
        switch (field.mode) {
            case STASIS -> {
                tintColor = 0x18DCE8F5; // Crystalline desaturation wash
                borderColor = 0x55E2E8F0;
            }
            case REWIND -> {
                tintColor = 0x1CC064FF; // Violet/magenta rewind tint
                borderColor = 0x77E879F9;
            }
            case LOOP -> {
                tintColor = 0x1434D399;
                borderColor = 0x5534D399;
            }
            case DILATION -> {
                if (field.effectiveScale < 0.98) {
                    tintColor = 0x1438BDF8; // Cool cyan
                    borderColor = 0x5538BDF8;
                } else if (field.effectiveScale > 1.02) {
                    tintColor = 0x14F59E0B; // Warm amber
                    borderColor = 0x55FBBF24;
                } else {
                    return;
                }
            }
            default -> {
                return;
            }
        }

        // Fullscreen soft tint
        graphics.fill(0, 0, w, h, tintColor);
        // Subtle 4-pixel chromatic frame around screen edges
        int t = 3;
        graphics.fill(0, 0, w, t, borderColor);
        graphics.fill(0, h - t, w, h, borderColor);
        graphics.fill(0, t, t, h - t, borderColor);
        graphics.fill(w - t, t, w, h - t, borderColor);
    }

    private static void renderCaliperTelemetry(
            GuiGraphicsExtractor graphics,
            Minecraft mc,
            Player player,
            ItemStack caliper,
            ClientFieldCache.ClientField standingField
    ) {
        Font font = mc.font;
        List<String> lines = new ArrayList<>();
        lines.add("CHRONOFIELD // PHASE CALIPER");

        // Determine inspected field: standing field, or closest field within 32 blocks
        ClientFieldCache.ClientField targetField = standingField;
        if (targetField == null) {
            double bestDist = 32.0 * 32.0;
            for (ClientFieldCache.ClientField f : ClientFieldCache.getFields()) {
                double d = f.center.distanceToSqr(player.position());
                if (d < bestDist) {
                    bestDist = d;
                    targetField = f;
                }
            }
        }

        if (targetField != null) {
            String statusTag = "";
            if (!targetField.active) statusTag = " [OFF]";
            else if (targetField.pausedUnloaded) statusTag = " [PAUSED:CHUNK]";
            else if (targetField.starvedOfFlux) statusTag = " [LOW FLUX]";
            else if (targetField.overloaded) statusTag = " [OVERLOADED!]";

            lines.add("Field: " + targetField.id + statusTag);
            lines.add(String.format("Mode: %s | Scale: %.2fx (Acc: %.2f)",
                    targetField.mode.name(), targetField.effectiveScale, targetField.clientAccumulator));
            lines.add(String.format("Shape: %s | R: %.1f | Border: %s | Filter: %s(%d)",
                    targetField.shape.name(), targetField.radius, targetField.visibility.getShortLabel(),
                    targetField.filterMode.getShortLabel(), targetField.filteredEntityTypes.size()));

            if (targetField.creativeMode) {
                lines.add("Flux: INFINITE (Creative/Command)");
            } else {
                lines.add(String.format("Flux: %.0f / %.0f", targetField.fluxCurrent, targetField.fluxMax));
            }

            lines.add(String.format("Rewind Buf: %.1fs / %ds (%.1fx)%s | TPS: %.2f ms/t",
                    targetField.rewindRecordedTicks / 20.0f,
                    Math.max(1, targetField.rewindMaxTicks / 20),
                    targetField.rewindSpeed,
                    targetField.autoRewindOnExplosion ? " [AUTO-BOOM]" : "",
                    targetField.lastTickMs));

            if (targetField.mode == TimeMode.LOOP || !"IDLE".equals(targetField.loopState)) {
                lines.add(String.format("Loop: %s (%.0f%%) | Echoes: %d/%d",
                        targetField.loopState, targetField.loopProgress * 100.0f,
                        targetField.loopRecordedLayers, Math.max(1, targetField.loopMaxLayers)));
            }
            if (!targetField.linkedFieldId.isEmpty()) {
                lines.add("Chain Follower <- " + targetField.linkedFieldId);
            }
            if (targetField.linkedFollowerCount > 0) {
                lines.add("Chain Master -> " + targetField.linkedFollowerCount + " linked");
            }
        } else {
            lines.add("No ChronoField nearby (" + ClientFieldCache.getFields().size() + " synced)");
        }

        // Targeted Entity inspection
        HitResult hit = mc.hitResult;
        if (hit instanceof EntityHitResult ehr) {
            Entity e = ehr.getEntity();
            ClientFieldCache.ClientField ef = ClientFieldCache.findPrimaryAtForEntity(
                    e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ(), e
            );
            String state = ef == null ? "Normal (1.00x)" : (ef.mode.name() + " " + String.format("%.2fx", ef.effectiveScale));
            lines.add("Target: " + e.getName().getString() + " -> " + state);
        }

        // Phase Caliper stored Pos1/Pos2/Link
        BlockPos p1 = PhaseCaliperItem.getPos1(caliper);
        BlockPos p2 = PhaseCaliperItem.getPos2(caliper);
        String link = PhaseCaliperItem.getLinkSourceField(caliper);
        if (p1 != null || p2 != null) {
            lines.add("Sel: " + (p1 != null ? p1.toShortString() : "-") + " -> " + (p2 != null ? p2.toShortString() : "-"));
        }
        if (link != null) {
            lines.add("Link Source: " + link);
        }

        int panelX = 8;
        int panelY = 8;
        int maxTextWidth = 0;
        for (String line : lines) {
            maxTextWidth = Math.max(maxTextWidth, font.width(line));
        }
        int panelW = maxTextWidth + 14;
        int panelH = lines.size() * 11 + 10;

        int borderCol = (targetField != null && targetField.overloaded) ? 0xFFE11D48 : 0xCC38BDF8;
        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xB00B1220);
        graphics.outline(panelX, panelY, panelW, panelH, borderCol);

        int y = panelY + 6;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            int color = 0xFFE2E8F0;
            if (i == 0) color = 0xFF38BDF8;
            else if (line.contains("OVERLOADED")) color = 0xFFFF4D6D;
            else if (line.contains("LOW FLUX") || line.contains("PAUSED")) color = 0xFFFBBF24;
            graphics.text(font, line, panelX + 7, y, color);
            y += 11;
        }
    }

    private static ItemStack getHeldCaliper(Player player) {
        if (player.getMainHandItem().getItem() instanceof PhaseCaliperItem) {
            return player.getMainHandItem();
        }
        if (player.getOffhandItem().getItem() instanceof PhaseCaliperItem) {
            return player.getOffhandItem();
        }
        return ItemStack.EMPTY;
    }
}
