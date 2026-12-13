package com.chronofield.client.screen;

import com.chronofield.client.ClientFieldCache;
import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import com.chronofield.network.OpenAnchorScreenPayload;
import com.chronofield.network.UpdateAnchorPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Interactive configuration screen for the Chrono Anchor block.
 * Supports per-anchor Rewind history window (15s..180s), Rewind speed (-0.5x..-2.0x),
 * Clear History checkpointing, field Priority, Mode, Shape, Radius, Time Scale,
 * Player Exemption, Redstone Mode, and Chrono-Echo Loop controls with live synced telemetry.
 */
public class ChronoAnchorScreen extends Screen {
    private static final double[] DILATION_PRESETS = {0.05, 0.1, 0.25, 0.5, 1.0, 2.0, 3.0, 4.0};
    private static final double[] REWIND_PRESETS = {-0.5, -1.0, -1.5, -2.0};
    private static final int[] REWIND_MAX_DURATIONS = {300, 600, 1200, 2400, 3600}; // 15s, 30s, 60s, 120s, 180s
    private static final int[] LOOP_DURATIONS = {100, 200, 300, 600}; // 5s, 10s, 15s, 30s
    private static final int[] PRIORITY_PRESETS = {0, 1, 2, 3, 5, -1};
    private static final String[] REDSTONE_LABELS = {"Ignore", "Toggle", "Analog", "Rewind Pulse"};

    private static final int PANEL_W = 332;
    private static final int PANEL_H = 228;

    private static ChronoAnchorScreen activeInstance;

    public static ChronoAnchorScreen getActiveInstanceForTest() {
        return activeInstance;
    }

    private final BlockPos anchorPos;
    private final String fieldId;
    private final boolean creativeMode;
    private double fluxCurrent;
    private double fluxMax;
    private int recordedRewindTicks;
    private int loopRecordedLayers;
    private String loopState;
    private String linkedFieldId;
    private int linkedFollowerCount;

    private TimeMode mode;
    private FieldShape shape;
    private FieldVisibility visibility;
    private double radius;
    private double timeScale;
    private int maxRewindTicks;
    private double rewindSpeed;
    private boolean autoRewindOnExplosion;
    private int priority;
    private ExemptionMode exemptionMode;
    private final boolean initialSelfExempt;
    private boolean selfExempt;
    private final boolean initialGhostWorkers;
    private boolean ghostWorkers;
    private boolean pendingClearHistory = false;
    private TargetFilterMode filterMode;
    private final Set<Identifier> filteredEntities = new LinkedHashSet<>();
    private int redstoneMode;
    private boolean active;
    private int loopDurationTicks;
    private int loopMaxLayers;

    private Button rewindTriggerButton;
    private Button clearHistoryButton;
    private Button echoCountButton;
    private Button loopRecordButton;

    public ChronoAnchorScreen(OpenAnchorScreenPayload data) {
        super(Component.translatable("screen.chronofield.chrono_anchor"));
        this.anchorPos = data.pos();
        this.fieldId = data.fieldId();
        this.mode = data.mode();
        this.shape = data.shape();
        this.visibility = data.visibility();
        this.filterMode = data.filterMode();
        this.filteredEntities.addAll(data.filteredEntities());
        this.radius = data.radius();
        this.timeScale = data.timeScale();
        this.exemptionMode = data.exemptionMode();
        this.initialSelfExempt = data.selfExempt();
        this.selfExempt = data.selfExempt();
        this.initialGhostWorkers = data.ghostWorkers();
        this.ghostWorkers = data.ghostWorkers();
        this.redstoneMode = data.redstoneMode();
        this.active = data.active();
        this.creativeMode = data.creativeMode();
        this.loopDurationTicks = data.loopDurationTicks();
        this.fluxCurrent = data.fluxCurrent();
        this.fluxMax = data.fluxMax();
        this.recordedRewindTicks = data.recordedRewindTicks();
        this.maxRewindTicks = data.maxRewindTicks();
        this.rewindSpeed = data.rewindSpeed();
        this.autoRewindOnExplosion = data.autoRewindOnExplosion();
        this.priority = data.priority();
        this.loopRecordedLayers = data.loopRecordedLayers();
        this.loopMaxLayers = Math.clamp(data.loopMaxLayers(), 1, 4);
        this.loopState = data.loopState();
        this.linkedFieldId = data.linkedFieldId();
        this.linkedFollowerCount = data.linkedFollowerCount();
    }

    @Override
    public void tick() {
        super.tick();
        ClientFieldCache.ClientField live = ClientFieldCache.getField(fieldId);
        if (live != null) {
            this.fluxCurrent = live.fluxCurrent;
            this.fluxMax = live.fluxMax;
            if (!this.pendingClearHistory) {
                this.recordedRewindTicks = live.rewindRecordedTicks;
            }
            this.loopRecordedLayers = live.loopRecordedLayers;
            this.loopState = live.loopState;
            this.linkedFieldId = live.linkedFieldId;
            this.linkedFollowerCount = live.linkedFollowerCount;
            if (this.rewindTriggerButton != null) {
                this.rewindTriggerButton.active = !this.pendingClearHistory && this.recordedRewindTicks > 0;
                this.rewindTriggerButton.setMessage(buildRewindButtonLabel());
            }
            if (this.clearHistoryButton != null) {
                this.clearHistoryButton.active = !this.pendingClearHistory && this.recordedRewindTicks > 0;
            }
            if (this.echoCountButton != null) {
                this.echoCountButton.setMessage(buildEchoCountLabel());
            }
            if (this.loopRecordButton != null) {
                this.loopRecordButton.setMessage(buildLoopRecordLabel());
            }
        }
    }

    private Component buildEchoCountLabel() {
        return Component.literal("Echoes: " + loopRecordedLayers + "/" + loopMaxLayers);
    }

    private Component buildLoopRecordLabel() {
        boolean canOverdub = "PLAYING".equals(loopState) && loopRecordedLayers > 0 && loopRecordedLayers < loopMaxLayers;
        return Component.literal(canOverdub ? "+Rec" : "Rec");
    }

    private Component buildRewindButtonLabel() {
        double secs = recordedRewindTicks / 20.0;
        int maxSecs = maxRewindTicks / 20;
        return Component.literal(String.format("Rewind (%.1fs / %ds)", secs, maxSecs));
    }

    @Override
    protected void init() {
        activeInstance = this;
        this.clearWidgets();
        int cx = this.width / 2;
        int top = Math.max(4, (this.height - PANEL_H) / 2);

        int colL = cx - 156;
        int colR = cx + 2;
        int halfW = 154;
        int btnH = 20;
        int row = top + 30;

        // Row 1: Status + Mode (DILATION / STASIS / LOOP) + Priority
        addRenderableWidget(Button.builder(
                Component.literal("Status: " + (active ? "ON" : "OFF")),
                b -> {
                    active = !active;
                    init();
                }).bounds(colL, row, 98, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal("Mode: " + mode.name()),
                b -> {
                    mode = nextPrimaryMode(mode);
                    if (mode == TimeMode.DILATION && timeScale <= 0.0) timeScale = 0.25;
                    if (mode == TimeMode.STASIS) timeScale = 0.0;
                    if (mode == TimeMode.LOOP) timeScale = 1.0;
                    init();
                }).bounds(colL + 102, row, 114, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal("Prio: " + (priority > 0 ? "+" + priority : priority)),
                b -> {
                    cyclePriority();
                    init();
                }).bounds(colL + 220, row, 92, btnH).build());

        row += 23;

        // Row 2: Shape (Sphere/Box) + Border Visibility (Full/Line/Off) + Radius (- / +)
        addRenderableWidget(Button.builder(
                Component.literal(shape == FieldShape.SPHERE ? "Sphere" : "Box"),
                b -> {
                    shape = shape.next();
                    init();
                }).bounds(colL, row, 66, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal("Border: " + visibility.getShortLabel()),
                b -> {
                    visibility = visibility.next();
                    init();
                }).bounds(colL + 70, row, 84, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal("-"),
                b -> {
                    radius = Math.max(2.0, radius - 1.0);
                    init();
                }).bounds(colR, row, 26, btnH).build());

        Button radiusLabel = Button.builder(
                Component.literal(String.format("Radius: %.0f", radius)),
                b -> {}
        ).bounds(colR + 28, row, 98, btnH).build();
        radiusLabel.active = false;
        addRenderableWidget(radiusLabel);

        addRenderableWidget(Button.builder(
                Component.literal("+"),
                b -> {
                    ChronoFieldConfig cfg = ChronoFieldConfig.get();
                    int maxR = creativeMode ? cfg.maxCreativeRadius : cfg.maxSurvivalRadius;
                    radius = Math.min(maxR, radius + 1.0);
                    init();
                }).bounds(colR + 128, row, 26, btnH).build());

        row += 23;

        // Row 3: Dilation TimeScale (- / +) + Redstone mode
        boolean speedEditable = (mode == TimeMode.DILATION);
        Button speedDown = Button.builder(
                Component.literal("<"),
                b -> {
                    cycleDilationScale(-1);
                    init();
                }).bounds(colL, row, 24, btnH).build();
        speedDown.active = speedEditable;
        addRenderableWidget(speedDown);

        String speedText = switch (mode) {
            case STASIS -> "Speed: 0.00x";
            case LOOP -> "Speed: 1.00x";
            case REWIND -> String.format("Speed: %.2fx", rewindSpeed);
            case DILATION -> String.format("Speed: %.2fx", timeScale);
        };
        Button speedLabel = Button.builder(Component.literal(speedText), b -> {})
                .bounds(colL + 26, row, 102, btnH).build();
        speedLabel.active = false;
        addRenderableWidget(speedLabel);

        Button speedUp = Button.builder(
                Component.literal(">"),
                b -> {
                    cycleDilationScale(1);
                    init();
                }).bounds(colL + 130, row, 24, btnH).build();
        speedUp.active = speedEditable;
        addRenderableWidget(speedUp);

        addRenderableWidget(Button.builder(
                Component.literal("Redstone: " + REDSTONE_LABELS[Math.floorMod(redstoneMode, 4)]),
                b -> {
                    redstoneMode = (redstoneMode + 1) % 4;
                    init();
                }).bounds(colR, row, halfW, btnH).build());

        row += 23;

        // Row 4: Exemption mode + Self exempt + Target Filter mode + Mob Picker
        addRenderableWidget(Button.builder(
                Component.literal("Ex:" + shortExemption(exemptionMode)),
                b -> {
                    exemptionMode = exemptionMode.next();
                    init();
                }).bounds(colL, row, 82, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal("Self:" + (selfExempt ? "YES" : "NO")),
                b -> {
                    selfExempt = !selfExempt;
                    init();
                }
        ).bounds(colL + 86, row, 68, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal("Filter:" + filterMode.getShortLabel()),
                b -> {
                    filterMode = filterMode.next();
                    init();
                }
        ).bounds(colL + 158, row, 82, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal("Mobs(" + filteredEntities.size() + ")"),
                b -> Minecraft.getInstance().setScreenAndShow(
                        new AnchorFilterScreen(this, fieldId, filterMode, filteredEntities)
                )
        ).bounds(colL + 244, row, 68, btnH).build());

        row += 26;

        // Row 5: Per-Anchor Rewind Max Duration (15s..180s) + Rewind Speed + Optional Auto-Rewind on Explosion
        addRenderableWidget(Button.builder(
                Component.literal("RewMax: " + (maxRewindTicks / 20) + "s"),
                b -> {
                    cycleMaxRewindDuration();
                    init();
                }).bounds(colL, row, 96, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal(String.format("Spd: %.1fx", rewindSpeed)),
                b -> {
                    cycleRewindSpeed();
                    init();
                }).bounds(colL + 100, row, 88, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal("Auto-Boom: " + (autoRewindOnExplosion ? "ON" : "OFF")),
                b -> {
                    autoRewindOnExplosion = !autoRewindOnExplosion;
                    init();
                }).bounds(colL + 192, row, 120, btnH).build());

        row += 23;

        // Row 6: Trigger Rewind (live recorded / max) + Clear History checkpoint
        this.rewindTriggerButton = Button.builder(
                buildRewindButtonLabel(),
                b -> commitWithActionAndClose(UpdateAnchorPayload.Action.TRIGGER_REWIND)
        ).bounds(colL, row, 210, btnH).build();
        this.rewindTriggerButton.active = !this.pendingClearHistory && this.recordedRewindTicks > 0;
        addRenderableWidget(this.rewindTriggerButton);

        this.clearHistoryButton = Button.builder(
                Component.literal(pendingClearHistory ? "Clear (Pending)" : "Clear History"),
                b -> {
                    pendingClearHistory = true;
                    recordedRewindTicks = 0;
                    init();
                }).bounds(colL + 214, row, 98, btnH).build();
        this.clearHistoryButton.active = !this.pendingClearHistory && this.recordedRewindTicks > 0;
        addRenderableWidget(this.clearHistoryButton);

        row += 26;

        // Row 7: Loop Length + Max Echo Phantoms (1..4) + Record/+Rec + Play + Stop
        addRenderableWidget(Button.builder(
                Component.literal("Loop:" + (loopDurationTicks / 20) + "s"),
                b -> {
                    cycleLoopDuration();
                    init();
                }).bounds(colL, row, 62, btnH).build());

        this.echoCountButton = Button.builder(
                buildEchoCountLabel(),
                b -> {
                    loopMaxLayers = (loopMaxLayers % 4) + 1;
                    if (loopRecordedLayers > loopMaxLayers) {
                        loopRecordedLayers = loopMaxLayers;
                    }
                    init();
                }).bounds(colL + 66, row, 74, btnH).build();
        addRenderableWidget(this.echoCountButton);

        this.loopRecordButton = Button.builder(
                buildLoopRecordLabel(),
                b -> commitWithActionAndClose(UpdateAnchorPayload.Action.LOOP_RECORD)
        ).bounds(colL + 144, row, 54, btnH).build();
        addRenderableWidget(this.loopRecordButton);

        addRenderableWidget(Button.builder(
                Component.literal("Play"),
                b -> commitWithActionAndClose(UpdateAnchorPayload.Action.LOOP_PLAY)
        ).bounds(colL + 202, row, 54, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal("Stop"),
                b -> commitWithActionAndClose(UpdateAnchorPayload.Action.LOOP_STOP)
        ).bounds(colL + 260, row, 52, btnH).build());

        row += 26;

        // Row 8: Done (apply all changes & exit) + Cancel (discard changes & exit)
        // Ghost Workers: loop clones really break and place blocks, using the chest next to the Anchor
        addRenderableWidget(Button.builder(
                Component.literal("Workers: " + (ghostWorkers ? "ON" : "OFF")),
                b -> {
                    ghostWorkers = !ghostWorkers;
                    init();
                }).bounds(colL, row, 100, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal("Done"),
                b -> commitAndClose()
        ).bounds(cx - 50, row, 100, btnH).build());

        addRenderableWidget(Button.builder(
                Component.literal("Cancel"),
                b -> onClose()
        ).bounds(cx + 54, row, 100, btnH).build());
    }

    private static TimeMode nextPrimaryMode(TimeMode current) {
        return switch (current) {
            case DILATION -> TimeMode.STASIS;
            case STASIS -> TimeMode.LOOP;
            case LOOP, REWIND -> TimeMode.DILATION;
        };
    }

    private void cycleDilationScale(int delta) {
        int bestIdx = 0;
        double bestDiff = Double.MAX_VALUE;
        for (int i = 0; i < DILATION_PRESETS.length; i++) {
            double d = Math.abs(DILATION_PRESETS[i] - timeScale);
            if (d < bestDiff) {
                bestDiff = d;
                bestIdx = i;
            }
        }
        int next = Math.max(0, Math.min(DILATION_PRESETS.length - 1, bestIdx + delta));
        timeScale = DILATION_PRESETS[next];
    }

    private void cycleRewindSpeed() {
        for (int i = 0; i < REWIND_PRESETS.length; i++) {
            if (Math.abs(REWIND_PRESETS[i] - rewindSpeed) < 0.05) {
                rewindSpeed = REWIND_PRESETS[(i + 1) % REWIND_PRESETS.length];
                return;
            }
        }
        rewindSpeed = REWIND_PRESETS[1];
    }

    private void cycleMaxRewindDuration() {
        for (int i = 0; i < REWIND_MAX_DURATIONS.length; i++) {
            if (REWIND_MAX_DURATIONS[i] == maxRewindTicks) {
                maxRewindTicks = REWIND_MAX_DURATIONS[(i + 1) % REWIND_MAX_DURATIONS.length];
                return;
            }
        }
        maxRewindTicks = REWIND_MAX_DURATIONS[1];
    }

    private void cyclePriority() {
        for (int i = 0; i < PRIORITY_PRESETS.length; i++) {
            if (PRIORITY_PRESETS[i] == priority) {
                priority = PRIORITY_PRESETS[(i + 1) % PRIORITY_PRESETS.length];
                return;
            }
        }
        priority = 0;
    }

    private void cycleLoopDuration() {
        for (int i = 0; i < LOOP_DURATIONS.length; i++) {
            if (LOOP_DURATIONS[i] == loopDurationTicks) {
                loopDurationTicks = LOOP_DURATIONS[(i + 1) % LOOP_DURATIONS.length];
                return;
            }
        }
        loopDurationTicks = LOOP_DURATIONS[1];
    }

    private static String shortExemption(ExemptionMode mode) {
        return switch (mode) {
            case LISTED_ONLY -> "List";
            case ALL_PLAYERS -> "All";
            case NONE -> "None";
        };
    }

    public void applyTargetFilter(TargetFilterMode newMode, Collection<Identifier> newEntities) {
        this.filterMode = newMode;
        this.filteredEntities.clear();
        this.filteredEntities.addAll(newEntities);
    }

    /**
     * Applies all draft edits to the server Anchor and closes the screen.
     * Nothing is sent until the player clicks Done (ESC / Cancel discards edits).
     */
    public void commitAndClose() {
        sendUpdate(UpdateAnchorPayload.Action.APPLY_SETTINGS);
        if (ghostWorkers != initialGhostWorkers) {
            sendUpdate(UpdateAnchorPayload.Action.TOGGLE_GHOST_WORKERS);
        }
        if (selfExempt != initialSelfExempt) {
            sendUpdate(UpdateAnchorPayload.Action.TOGGLE_SELF_EXEMPT);
        }
        if (pendingClearHistory) {
            sendUpdate(UpdateAnchorPayload.Action.CLEAR_REWIND_HISTORY);
        }
        onClose();
    }

    private void commitWithActionAndClose(UpdateAnchorPayload.Action action) {
        if (selfExempt != initialSelfExempt) {
            sendUpdate(UpdateAnchorPayload.Action.TOGGLE_SELF_EXEMPT);
        }
        // Must arrive before the loop action, because switching modes discards the recording
        if (ghostWorkers != initialGhostWorkers) {
            sendUpdate(UpdateAnchorPayload.Action.TOGGLE_GHOST_WORKERS);
        }
        sendUpdate(action);
        onClose();
    }

    public void setDraftRadiusForTest(double radius) {
        this.radius = radius;
    }

    private void sendUpdate(UpdateAnchorPayload.Action action) {
        ClientPlayNetworking.send(new UpdateAnchorPayload(
                anchorPos, mode, shape, radius, timeScale, exemptionMode, redstoneMode,
                active, loopDurationTicks, maxRewindTicks, rewindSpeed, autoRewindOnExplosion,
                priority, loopMaxLayers, visibility, filterMode, new ArrayList<>(filteredEntities), action
        ));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int cx = this.width / 2;
        int top = Math.max(4, (this.height - PANEL_H) / 2);
        int panelL = cx - PANEL_W / 2;
        int panelR = cx + PANEL_W / 2;
        int panelB = top + PANEL_H;

        graphics.fill(panelL, top, panelR, panelB, 0xD80B1220);
        graphics.outline(panelL, top, PANEL_W, PANEL_H, 0xFF38BDF8);

        graphics.centeredText(this.font, this.title, cx, top + 6, 0xFF38BDF8);
        String subtitle = "ID: " + fieldId
                + " | Flux: " + (creativeMode ? "INF" : String.format("%.0f/%.0f", fluxCurrent, fluxMax))
                + (!linkedFieldId.isEmpty() ? " | <- " + linkedFieldId : "")
                + (linkedFollowerCount > 0 ? " | Chain: " + linkedFollowerCount : "")
                + (!"IDLE".equals(loopState) ? " | Loop: " + loopState : "");
        graphics.centeredText(this.font, subtitle, cx, top + 17, 0xFF94A3B8);

        super.extractRenderState(graphics);
    }

    @Override
    public void removed() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        super.removed();
    }

    @Override
    public void onClose() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        super.onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }
}
