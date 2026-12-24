package com.chronofield.client.render;

import com.chronofield.client.ClientFieldCache;
import com.chronofield.client.screen.ChronoAnchorScreen;
import com.chronofield.core.ChronoFieldTags;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.TemporalRiftSpawner;
import com.chronofield.item.PhaseCaliperItem;
import com.chronofield.item.RiftBarometerItem;
import com.chronofield.registry.ModEnchantments;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Client HUD Renderer:
 * 1. Renders subtle immersive screen-edge temporal tint when the player stands inside a ChronoField
 *    (frosted Stasis haze, violet Rewind chromatic border, cool cyan slowdown, warm amber acceleration).
 * 2. When holding Phase Caliper, renders a localized technical telemetry HUD displaying active field(s),
 *    time scale, accumulator, Temporal Flux, Rewind buffer, Loop progress, TPS budget & OVERLOADED alerts,
 *    plus targeted entity temporal state and Pos1/Pos2/Link bindings.
 */
public final class PhaseCaliperHud {
    private static final int COLOR_TITLE = 0xFF38BDF8;
    private static final int COLOR_NORMAL = 0xFFE2E8F0;
    private static final int COLOR_WARN = 0xFFFBBF24;
    private static final int COLOR_ALERT = 0xFFFF4D6D;

    private record HudLine(Component text, int color) {}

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
        int nextPanelY = 8;
        ItemStack caliper = getHeldCaliper(player);
        if (!caliper.isEmpty()) {
            nextPanelY = renderCaliperTelemetry(graphics, mc, player, caliper, inside);
        }

        // 3. Rift Barometer HUD (only shown while holding it AND standing inside a Chrono Anchor field)
        ItemStack barometer = getHeldBarometer(player);
        if (!barometer.isEmpty()) {
            ClientFieldCache.ClientField anchorField = ClientFieldCache.findAnchorFieldAt(
                    player.getX(), player.getY() + player.getBbHeight() * 0.5, player.getZ()
            );
            if (anchorField != null) {
                renderRiftBarometer(graphics, mc, anchorField, nextPanelY);
            }
        }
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
            case ANOMALY -> {
                long t = System.currentTimeMillis();
                int shift = (int) ((t / 250L) % 3L);
                tintColor = shift == 0 ? 0x22E879F9 : (shift == 1 ? 0x2222D3EE : 0x22FBBF24);
                borderColor = shift == 0 ? 0x88E879F9 : (shift == 1 ? 0x8822D3EE : 0x88FBBF24);
            }
            case KINETIC -> {
                if (field.effectiveScale < 0.35) {
                    tintColor = 0x1606B6D4;
                    borderColor = 0x5522D3EE;
                } else if (field.effectiveScale > 1.05) {
                    tintColor = 0x16EF4444;
                    borderColor = 0x55F87171;
                } else {
                    return;
                }
            }
            case PULSE -> {
                if (field.effectiveScale == 0.0) {
                    tintColor = 0x18DCE8F5;
                    borderColor = field.pulseTicksUntilSwitch <= 10 ? 0x99F8FAFC : 0x55E2E8F0;
                } else if (field.effectiveScale < 0.98) {
                    tintColor = 0x1438BDF8;
                    borderColor = field.pulseTicksUntilSwitch <= 10 ? 0x9938BDF8 : 0x5538BDF8;
                } else if (field.effectiveScale > 1.02) {
                    tintColor = 0x14F59E0B;
                    borderColor = field.pulseTicksUntilSwitch <= 10 ? 0x99FBBF24 : 0x55FBBF24;
                } else {
                    return;
                }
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
        // Subtle 3-pixel chromatic frame around screen edges
        int t = 3;
        graphics.fill(0, 0, w, t, borderColor);
        graphics.fill(0, h - t, w, h, borderColor);
        graphics.fill(0, t, t, h - t, borderColor);
        graphics.fill(w - t, t, w, h - t, borderColor);
    }

    private static int renderCaliperTelemetry(
            GuiGraphicsExtractor graphics,
            Minecraft mc,
            Player player,
            ItemStack caliper,
            ClientFieldCache.ClientField standingField
    ) {
        Font font = mc.font;
        List<HudLine> lines = new ArrayList<>(10);
        lines.add(new HudLine(Component.translatable("hud.chronofield.title"), COLOR_TITLE));

        // Determine inspected field: standing field, or closest field within 32 blocks
        ClientFieldCache.ClientField[] allFields = ClientFieldCache.getFieldArray();
        ClientFieldCache.ClientField targetField = standingField;
        if (targetField == null) {
            double bestDist = 32.0 * 32.0;
            for (int i = 0; i < allFields.length; i++) {
                ClientFieldCache.ClientField f = allFields[i];
                double d = f.center.distanceToSqr(player.position());
                if (d < bestDist) {
                    bestDist = d;
                    targetField = f;
                }
            }
        }

        if (targetField != null) {
            Component statusTag = Component.empty();
            int fieldColor = COLOR_NORMAL;
            if (!targetField.active) {
                statusTag = Component.translatable("hud.chronofield.tag_off");
            } else if (targetField.pausedUnloaded) {
                statusTag = Component.translatable("hud.chronofield.tag_paused");
                fieldColor = COLOR_WARN;
            } else if (targetField.starvedOfFlux) {
                statusTag = Component.translatable("hud.chronofield.tag_low_flux");
                fieldColor = COLOR_WARN;
            } else if (targetField.overloaded) {
                statusTag = Component.translatable("hud.chronofield.tag_overloaded");
                fieldColor = COLOR_ALERT;
            }

            lines.add(new HudLine(
                    Component.translatable("hud.chronofield.field", targetField.id, statusTag),
                    fieldColor
            ));
            lines.add(new HudLine(
                    Component.translatable(
                            "hud.chronofield.mode_scale",
                            ChronoAnchorScreen.modeLabel(targetField.mode),
                            String.format(Locale.ROOT, "%.2f", targetField.effectiveScale),
                            String.format(Locale.ROOT, "%.2f", targetField.clientAccumulator)
                    ),
                    COLOR_NORMAL
            ));
            lines.add(new HudLine(
                    Component.translatable(
                            "hud.chronofield.shape_line",
                            ChronoAnchorScreen.shapeLabel(targetField.shape),
                            String.format(Locale.ROOT, "%.1f", targetField.radius),
                            ChronoAnchorScreen.borderLabel(targetField.visibility),
                            ChronoAnchorScreen.filterLabel(targetField.filterMode),
                            targetField.filteredEntityTypes.size()
                    ),
                    COLOR_NORMAL
            ));

            if (targetField.creativeMode) {
                lines.add(new HudLine(Component.translatable("hud.chronofield.flux_inf"), COLOR_NORMAL));
            } else {
                lines.add(new HudLine(
                        Component.translatable(
                                "hud.chronofield.flux",
                                String.format(Locale.ROOT, "%.0f", targetField.fluxCurrent),
                                String.format(Locale.ROOT, "%.0f", targetField.fluxMax)
                        ),
                        targetField.starvedOfFlux ? COLOR_WARN : COLOR_NORMAL
                ));
            }

            Component autoBoomTag = targetField.autoRewindOnExplosion
                    ? Component.translatable("hud.chronofield.auto_boom_tag")
                    : Component.empty();
            lines.add(new HudLine(
                    Component.translatable(
                            "hud.chronofield.rewind_buf",
                            String.format(Locale.ROOT, "%.1f", targetField.rewindRecordedTicks / 20.0f),
                            Math.max(1, targetField.rewindMaxTicks / 20),
                            String.format(Locale.ROOT, "%.1f", targetField.rewindSpeed),
                            autoBoomTag,
                            String.format(Locale.ROOT, "%.2f", targetField.lastTickMs)
                    ),
                    COLOR_NORMAL
            ));

            if (targetField.mode == TimeMode.PULSE) {
                String pLabel = String.format(Locale.ROOT, "%.2fx -> %.2fx (%ds)",
                        targetField.pulseScaleA, targetField.pulseScaleB,
                        Math.max(1, targetField.pulseTicksUntilSwitch / 20 + (targetField.pulseTicksUntilSwitch % 20 > 0 ? 1 : 0)));
                lines.add(new HudLine(Component.literal("Pulse: " + pLabel), COLOR_TITLE));
            }
            if (targetField.mode == TimeMode.LOOP || !"IDLE".equals(targetField.loopState)) {
                lines.add(new HudLine(
                        Component.translatable(
                                "hud.chronofield.loop_line",
                                ChronoAnchorScreen.loopStateLabel(targetField.loopState),
                                Math.round(targetField.loopProgress * 100.0f),
                                targetField.loopRecordedLayers,
                                Math.max(1, targetField.loopMaxLayers)
                        ),
                        COLOR_NORMAL
                ));
            }
            if (!targetField.linkedFieldId.isEmpty()) {
                lines.add(new HudLine(
                        Component.translatable("hud.chronofield.chain_follower", targetField.linkedFieldId),
                        COLOR_NORMAL
                ));
            }
            if (targetField.linkedFollowerCount > 0) {
                lines.add(new HudLine(
                        Component.translatable("hud.chronofield.chain_master", targetField.linkedFollowerCount),
                        COLOR_NORMAL
                ));
            }
        } else {
            lines.add(new HudLine(
                    Component.translatable("hud.chronofield.no_field", allFields.length),
                    COLOR_NORMAL
            ));
        }

        // Targeted Entity inspection
        HitResult hit = mc.hitResult;
        if (hit instanceof EntityHitResult ehr) {
            Entity e = ehr.getEntity();
            Component state;
            if (e.typeHolder().is(ChronoFieldTags.IMMUNE_ENTITIES)
                    || (!ClientFieldCache.isEntityInsideAnomaly(e) && ModEnchantments.hasTemporalProtection(e))) {
                state = Component.translatable("hud.chronofield.target_normal");
            } else if (ClientFieldCache.isEntityInLocalStasis(e.getId())) {
                state = ChronoAnchorScreen.modeLabel(TimeMode.STASIS).copy()
                        .append(Component.literal(" 0.00x"));
            } else {
                ClientFieldCache.ClientField ef = ClientFieldCache.findPrimaryAtForEntity(
                        e.getX(), e.getY() + e.getBbHeight() * 0.5, e.getZ(), e
                );
                state = ef == null
                        ? Component.translatable("hud.chronofield.target_normal")
                        : ChronoAnchorScreen.modeLabel(ef.mode).copy()
                        .append(Component.literal(String.format(Locale.ROOT, " %.2fx", ef.effectiveScale)));
            }
            lines.add(new HudLine(
                    Component.translatable("hud.chronofield.target", e.getName(), state),
                    COLOR_NORMAL
            ));
        }

        // Phase Caliper stored Pos1/Pos2/Link
        BlockPos p1 = PhaseCaliperItem.getPos1(caliper);
        BlockPos p2 = PhaseCaliperItem.getPos2(caliper);
        String link = PhaseCaliperItem.getLinkSourceField(caliper);
        if (p1 != null || p2 != null) {
            lines.add(new HudLine(
                    Component.translatable(
                            "hud.chronofield.selection",
                            p1 != null ? p1.toShortString() : "-",
                            p2 != null ? p2.toShortString() : "-"
                    ),
                    COLOR_NORMAL
            ));
        }
        if (link != null) {
            lines.add(new HudLine(
                    Component.translatable("hud.chronofield.link_source", link),
                    COLOR_NORMAL
            ));
        }

        int panelX = 8;
        int panelY = 8;
        int maxTextWidth = 0;
        for (HudLine line : lines) {
            maxTextWidth = Math.max(maxTextWidth, font.width(line.text()));
        }
        int panelW = maxTextWidth + 14;
        int panelH = lines.size() * 11 + 10;

        int borderCol = (targetField != null && targetField.overloaded) ? 0xFFE11D48 : 0xCC38BDF8;
        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xB00B1220);
        graphics.outline(panelX, panelY, panelW, panelH, borderCol);

        int y = panelY + 6;
        for (HudLine line : lines) {
            graphics.text(font, line.text(), panelX + 7, y, line.color());
            y += 11;
        }
        return panelY + panelH + 4;
    }

    private static void renderRiftBarometer(
            GuiGraphicsExtractor graphics,
            Minecraft mc,
            ClientFieldCache.ClientField field,
            int panelY
    ) {
        Font font = mc.font;
        List<HudLine> lines = new ArrayList<>(6);
        int titleColor = 0xFFC084FC;
        int borderCol = 0xCCA855F7;

        lines.add(new HudLine(Component.translatable("hud.chronofield.barometer.title"), titleColor));
        lines.add(new HudLine(Component.translatable("hud.chronofield.barometer.anchor", field.id), COLOR_NORMAL));

        if (field.suppressedByRift || field.riftBlockedReason == TemporalRiftSpawner.REASON_RIFT_ACTIVE) {
            borderCol = 0xFFE11D48;
            lines.add(new HudLine(Component.translatable("hud.chronofield.barometer.rift_active"), COLOR_ALERT));
            lines.add(new HudLine(Component.translatable("hud.chronofield.barometer.rift_active_hint"), COLOR_WARN));
        } else if (field.riftBlockedReason == TemporalRiftSpawner.REASON_ELIGIBLE && field.riftChancePerCheck > 0.0f) {
            double pct = field.riftChancePerCheck * 100.0;
            int chanceColor = pct >= 28.0 ? COLOR_ALERT : (pct >= 12.0 ? COLOR_WARN : 0xFF38BDF8);
            borderCol = pct >= 28.0 ? 0xFFE11D48 : (pct >= 12.0 ? 0xCCFBBF24 : 0xCCA855F7);

            lines.add(new HudLine(
                    Component.translatable("hud.chronofield.barometer.chance", formatPercent(pct)),
                    chanceColor
            ));
            lines.add(new HudLine(
                    Component.translatable("hud.chronofield.barometer.next_check", formatDurationTicks(field.riftTicksUntilCheck)),
                    COLOR_NORMAL
            ));
            long etaTicks = TemporalRiftSpawner.estimateExpectedTicks(
                    field.riftChancePerCheck, field.riftCheckIntervalTicks, field.riftTicksUntilCheck);
            if (etaTicks >= 0L) {
                lines.add(new HudLine(
                        Component.translatable("hud.chronofield.barometer.eta", formatDurationTicks(etaTicks)),
                        chanceColor
                ));
            }
            int bonusPct = (int) Math.round(field.riftRewindStacks * TemporalRiftSpawner.REWIND_STRESS_BONUS * 100.0);
            lines.add(new HudLine(
                    Component.translatable("hud.chronofield.barometer.stress", field.riftRewindStacks, bonusPct),
                    field.riftRewindStacks > 0 ? COLOR_WARN : COLOR_NORMAL
            ));
        } else {
            lines.add(new HudLine(Component.translatable("hud.chronofield.barometer.chance_zero"), COLOR_NORMAL));
            lines.add(new HudLine(barometerReasonText(field.riftBlockedReason), COLOR_WARN));
        }

        int panelX = 8;
        int maxTextWidth = 0;
        for (HudLine line : lines) {
            maxTextWidth = Math.max(maxTextWidth, font.width(line.text()));
        }
        int panelW = maxTextWidth + 14;
        int panelH = lines.size() * 11 + 10;

        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xB00B1220);
        graphics.outline(panelX, panelY, panelW, panelH, borderCol);

        int y = panelY + 6;
        for (HudLine line : lines) {
            graphics.text(font, line.text(), panelX + 7, y, line.color());
            y += 11;
        }
    }

    private static Component barometerReasonText(byte reason) {
        return switch (reason) {
            case TemporalRiftSpawner.REASON_DISABLED -> Component.translatable("hud.chronofield.barometer.reason.disabled");
            case TemporalRiftSpawner.REASON_PEACEFUL_OR_NO_SPAWN -> Component.translatable("hud.chronofield.barometer.reason.peaceful");
            case TemporalRiftSpawner.REASON_CAP_REACHED -> Component.translatable("hud.chronofield.barometer.reason.cap_reached");
            case TemporalRiftSpawner.REASON_SAFE_FIELD -> Component.translatable("hud.chronofield.barometer.reason.safe");
            case TemporalRiftSpawner.REASON_STABLE_TIME -> Component.translatable("hud.chronofield.barometer.reason.stable");
            case TemporalRiftSpawner.REASON_NO_SURVIVAL_PLAYER -> Component.translatable("hud.chronofield.barometer.reason.no_survival");
            default -> Component.translatable("hud.chronofield.barometer.reason.inactive");
        };
    }

    private static String formatPercent(double pct) {
        return Math.abs(pct - Math.rint(pct)) < 0.05
                ? String.format(Locale.ROOT, "%.0f", pct)
                : String.format(Locale.ROOT, "%.1f", pct);
    }

    private static String formatDurationTicks(long ticks) {
        long totalSeconds = Math.max(0L, (ticks + 10L) / 20L);
        if (totalSeconds < 60L) {
            return totalSeconds + "s";
        }
        long minutes = totalSeconds / 60L;
        long seconds = totalSeconds % 60L;
        if (minutes < 60L) {
            return seconds == 0L ? (minutes + "m") : (minutes + "m " + seconds + "s");
        }
        long hours = minutes / 60L;
        long remMinutes = minutes % 60L;
        return remMinutes == 0L ? (hours + "h") : (hours + "h " + remMinutes + "m");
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

    private static ItemStack getHeldBarometer(Player player) {
        if (player.getMainHandItem().getItem() instanceof RiftBarometerItem) {
            return player.getMainHandItem();
        }
        if (player.getOffhandItem().getItem() instanceof RiftBarometerItem) {
            return player.getOffhandItem();
        }
        return ItemStack.EMPTY;
    }
}
