package com.chronofield.client.screen;

import com.chronofield.client.ClientFieldCache;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldShape;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import com.chronofield.network.OpenAnchorScreenPayload;
import com.chronofield.network.UpdateAnchorPayload;
import com.chronofield.registry.ModRegistry;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Tabbed configuration screen for the Chrono Anchor block:
 * - General tab: Status, Mode, Priority, Radius & Time Scale sliders, Shape, Border, Redstone, Exemption & Mob Filter,
 *   field offset.
 * - Rewind tab: Per-anchor Rewind history window (15s..180s), Rewind speed, Auto-Rewind on Explosion, Trigger & Clear History.
 * - Loop tab: Loop duration, Max Echoes (1..4), Ghost Workers toggle, Record/+Overdub, Play & Stop.
 * Edits remain local drafts across tab switches until the player clicks Done (ESC / Cancel discards).
 */
public class ChronoAnchorScreen extends Screen {
    private enum Tab {
        GENERAL("gui.chronofield.tab.general"),
        REWIND("gui.chronofield.tab.rewind"),
        LOOP("gui.chronofield.tab.loop");

        final String translationKey;

        Tab(String translationKey) {
            this.translationKey = translationKey;
        }
    }

    private static final double[] DILATION_PRESETS = {0.05, 0.1, 0.25, 0.5, 1.0, 2.0, 3.0, 4.0};
    private static final double[] PULSE_SCALE_PRESETS = {0.0, 0.1, 0.25, 0.5, 1.0, 2.0, 3.0, 4.0};
    private static final int[] PULSE_INTERVAL_PRESETS = {20, 40, 60, 100, 200}; // 1s, 2s, 3s, 5s, 10s
    private static final double[] REWIND_PRESETS = {-0.5, -1.0, -1.5, -2.0};
    private static final int[] REWIND_MAX_DURATIONS = {300, 600, 1200, 2400, 3600}; // 15s, 30s, 60s, 120s, 180s
    private static final int[] LOOP_DURATIONS = {100, 200, 300, 600}; // 5s, 10s, 15s, 30s
    private static final int[] PRIORITY_PRESETS = {0, 1, 2, 3, 5, -1};
    private static final String[] REDSTONE_KEYS = {
            "gui.chronofield.redstone.ignore",
            "gui.chronofield.redstone.toggle",
            "gui.chronofield.redstone.analog",
            "gui.chronofield.redstone.rewind_pulse"
    };

    private static final int PANEL_W = 340;
    private static final int PANEL_H = 228;
    private static final int ROW_STEP = 22;

    private static ChronoAnchorScreen activeInstance;

    public static ChronoAnchorScreen getActiveInstanceForTest() {
        return activeInstance;
    }

    private final BlockPos anchorPos;
    private final String fieldId;
    private final boolean creativeMode;
    private final int maxRadius;
    private double fluxCurrent;
    private double fluxMax;
    private int recordedRewindTicks;
    private int loopRecordedLayers;
    private String loopState;
    private String linkedFieldId;
    private int linkedFollowerCount;

    private Tab currentTab = Tab.GENERAL;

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
    private double pulseScaleA;
    private double pulseScaleB;
    private int pulseIntervalTicks;
    private final FieldShape initialShape;
    private final double initialRadius;
    private final Vec3i initialOffset;
    /** What the player asked for; {@link #effectiveOffset()} is what the field gets. */
    private Vec3i offset;
    private final List<OffsetSlider> offsetSliders = new ArrayList<>(3);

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
        this.maxRadius = Math.max(3, data.maxRadius());
        this.pulseScaleA = data.pulseScaleA();
        this.pulseScaleB = data.pulseScaleB();
        this.pulseIntervalTicks = data.pulseIntervalTicks();
        this.initialShape = data.shape();
        this.initialRadius = data.radius();
        this.initialOffset = data.offset();
        this.offset = data.offset();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.minecraft != null && this.minecraft.level != null
                && !this.minecraft.level.getBlockState(anchorPos).is(ModRegistry.CHRONO_ANCHOR_BLOCK)) {
            onClose();
            return;
        }
        ClientFieldCache.ClientField live = ClientFieldCache.getField(fieldId);
        if (live != null) {
            if (this.mode == TimeMode.REWIND && live.mode != TimeMode.REWIND) {
                this.mode = live.mode;
                this.timeScale = live.configuredScale;
            }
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
        return Component.translatable("gui.chronofield.echoes", loopRecordedLayers, loopMaxLayers);
    }

    private Component buildLoopRecordLabel() {
        boolean canOverdub = "PLAYING".equals(loopState) && loopRecordedLayers > 0 && loopRecordedLayers < loopMaxLayers;
        return Component.translatable(canOverdub ? "gui.chronofield.loop_overdub" : "gui.chronofield.loop_rec");
    }

    private Component buildRewindButtonLabel() {
        String secs = String.format(Locale.ROOT, "%.1f", recordedRewindTicks / 20.0);
        int maxSecs = Math.max(1, maxRewindTicks / 20);
        return Component.translatable("gui.chronofield.trigger_rewind", secs, maxSecs);
    }

    @Override
    protected void init() {
        activeInstance = this;
        this.clearWidgets();
        this.rewindTriggerButton = null;
        this.clearHistoryButton = null;
        this.echoCountButton = null;
        this.loopRecordButton = null;
        this.offsetSliders.clear();

        int cx = this.width / 2;
        int top = Math.max(4, (this.height - PANEL_H) / 2);
        int colL = cx - 160;
        int contentW = 320;
        int btnH = 20;

        // Tab Bar (3 tabs across the top of the panel)
        int tabY = top + 30;
        int tabGap = 4;
        int tabW = (contentW - tabGap * 2) / 3;
        Tab[] tabs = Tab.values();
        for (int i = 0; i < tabs.length; i++) {
            Tab tab = tabs[i];
            int bx = colL + i * (tabW + tabGap);
            int w = (i == tabs.length - 1) ? (colL + contentW - bx) : tabW;
            Button tabBtn = Button.builder(
                    Component.translatable(tab.translationKey),
                    b -> {
                        if (this.currentTab != tab) {
                            this.currentTab = tab;
                            init();
                        }
                    }
            ).bounds(bx, tabY, w, 18).build();
            tabBtn.active = (this.currentTab != tab);
            addRenderableWidget(tabBtn);
        }

        // Active Tab Body
        switch (this.currentTab) {
            case GENERAL -> buildGeneralTab(colL, contentW, top + 58, btnH);
            case REWIND -> buildRewindTab(colL, contentW, top + 62, btnH);
            case LOOP -> buildLoopTab(colL, contentW, top + 62, btnH);
        }

        // Persistent Footer: Done + Cancel
        int footerY = top + PANEL_H - 28;
        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.done"),
                b -> commitAndClose()
        ).bounds(cx - 104, footerY, 100, btnH).build());

        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.cancel"),
                b -> onClose()
        ).bounds(cx + 4, footerY, 100, btnH).build());
    }

    private void buildGeneralTab(int colL, int contentW, int row, int btnH) {
        int colR = colL + 164;
        int halfW = 156;

        // Row 1: Status + Mode + Priority
        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.status", onOff(active)),
                b -> {
                    active = !active;
                    init();
                }).bounds(colL, row, 100, btnH).build());

        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.mode", modeLabel(mode)),
                b -> {
                    mode = nextPrimaryMode(mode);
                    if (mode == TimeMode.DILATION && timeScale <= 0.0) timeScale = 0.25;
                    if (mode == TimeMode.KINETIC && timeScale < 0.5) timeScale = 1.5;
                    if (mode == TimeMode.STASIS) timeScale = 0.0;
                    if (mode == TimeMode.LOOP) timeScale = 1.0;
                    init();
                }).bounds(colL + 104, row, 118, btnH).build());

        String prioText = priority > 0 ? "+" + priority : String.valueOf(priority);
        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.priority", prioText),
                b -> {
                    cyclePriority();
                    init();
                }).bounds(colL + 226, row, contentW - 226, btnH).build());

        row += ROW_STEP;

        // Row 2: Smooth Radius Slider + Dilation Speed Slider
        int minR = 2;
        int maxR = Math.max(minR + 1, this.maxRadius);
        double normR = Math.clamp((radius - minR) / (double) (maxR - minR), 0.0, 1.0);
        addRenderableWidget(new RadiusSlider(colL, row, halfW, btnH, minR, maxR, normR));

        boolean speedEditable = (mode == TimeMode.DILATION || mode == TimeMode.KINETIC);
        double normSpeed = findNearestDilationIndex(timeScale) / (double) (DILATION_PRESETS.length - 1);
        SpeedSlider speedSlider = new SpeedSlider(colR, row, halfW, btnH, normSpeed);
        speedSlider.active = speedEditable;
        addRenderableWidget(speedSlider);

        row += ROW_STEP;

        // Row 3: Shape + Border Visibility + Redstone Mode
        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.shape", shapeLabel(shape)),
                b -> {
                    shape = shape.next();
                    init();
                }).bounds(colL, row, 86, btnH).build());

        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.border", borderLabel(visibility)),
                b -> {
                    visibility = visibility.next();
                    init();
                }).bounds(colL + 90, row, 90, btnH).build());

        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.redstone", redstoneLabel(redstoneMode)),
                b -> {
                    redstoneMode = (redstoneMode + 1) % 4;
                    init();
                }).bounds(colL + 184, row, contentW - 184, btnH).build());

        row += ROW_STEP;

        // Row 4: Exemption + Self Exempt + Target Filter + Mob Picker
        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.exempt", exemptionLabel(exemptionMode)),
                b -> {
                    exemptionMode = exemptionMode.next();
                    init();
                }).bounds(colL, row, 82, btnH).build());

        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.self_exempt", yesNo(selfExempt)),
                b -> {
                    selfExempt = !selfExempt;
                    init();
                }).bounds(colL + 86, row, 74, btnH).build());

        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.filter", filterLabel(filterMode)),
                b -> {
                    filterMode = filterMode.next();
                    init();
                }).bounds(colL + 164, row, 82, btnH).build());

        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.mobs", filteredEntities.size()),
                b -> Minecraft.getInstance().setScreenAndShow(
                        new AnchorFilterScreen(this, filterMode, filteredEntities)
                )
        ).bounds(colL + 250, row, contentW - 250, btnH).build());

        row += ROW_STEP;

        // Row 5: Field offset from the anchor (X, Y, Z) + reset
        for (Direction.Axis axis : Direction.Axis.values()) {
            OffsetSlider slider = new OffsetSlider(colL + axis.ordinal() * 100, row, 96, btnH, axis);
            offsetSliders.add(slider);
            addRenderableWidget(slider);
        }
        addRenderableWidget(Button.builder(
                Component.literal("0"),
                b -> {
                    offset = Vec3i.ZERO;
                    refreshOffsetSliders();
                }).bounds(colL + 300, row, contentW - 300, btnH)
                .tooltip(Tooltip.create(Component.translatable("gui.chronofield.offset_reset")))
                .build());

        if (mode == TimeMode.PULSE) {
            row += ROW_STEP;
            int thirdGap = 4;
            int thirdW = (contentW - thirdGap * 2) / 3;
            addRenderableWidget(Button.builder(
                    Component.translatable("gui.chronofield.pulse_a", pulseScaleLabel(pulseScaleA)),
                    b -> {
                        pulseScaleA = nextPulseScale(pulseScaleA);
                        init();
                    }).bounds(colL, row, thirdW, btnH).build());

            addRenderableWidget(Button.builder(
                    Component.translatable("gui.chronofield.pulse_b", pulseScaleLabel(pulseScaleB)),
                    b -> {
                        pulseScaleB = nextPulseScale(pulseScaleB);
                        init();
                    }).bounds(colL + thirdW + thirdGap, row, thirdW, btnH).build());

            addRenderableWidget(Button.builder(
                    Component.translatable("gui.chronofield.pulse_interval", Math.max(1, pulseIntervalTicks / 20)),
                    b -> {
                        pulseIntervalTicks = nextPulseInterval(pulseIntervalTicks);
                        init();
                    }).bounds(colL + (thirdW + thirdGap) * 2, row, contentW - (thirdW + thirdGap) * 2, btnH).build());
        }
    }

    private void buildRewindTab(int colL, int contentW, int row, int btnH) {
        int halfW = (contentW - 8) / 2;

        // Row 1: Max History + Rewind Speed
        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.rewind_max", maxRewindTicks / 20),
                b -> {
                    cycleMaxRewindDuration();
                    init();
                }).bounds(colL, row, halfW, btnH).build());

        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.rewind_speed", String.format(Locale.ROOT, "%.1f", rewindSpeed)),
                b -> {
                    cycleRewindSpeed();
                    init();
                }).bounds(colL + halfW + 8, row, contentW - halfW - 8, btnH).build());

        row += 28;

        // Row 2: Auto-Rewind on Explosion
        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.auto_boom", onOff(autoRewindOnExplosion)),
                b -> {
                    autoRewindOnExplosion = !autoRewindOnExplosion;
                    init();
                }).bounds(colL, row, contentW, btnH).build());

        row += 28;

        // Row 3: Trigger Rewind + Clear History
        this.rewindTriggerButton = Button.builder(
                buildRewindButtonLabel(),
                b -> commitWithActionAndClose(UpdateAnchorPayload.Action.TRIGGER_REWIND)
        ).bounds(colL, row, 206, btnH).build();
        this.rewindTriggerButton.active = !this.pendingClearHistory && this.recordedRewindTicks > 0;
        addRenderableWidget(this.rewindTriggerButton);

        this.clearHistoryButton = Button.builder(
                Component.translatable(pendingClearHistory ? "gui.chronofield.clear_pending" : "gui.chronofield.clear_history"),
                b -> {
                    pendingClearHistory = true;
                    recordedRewindTicks = 0;
                    init();
                }).bounds(colL + 210, row, contentW - 210, btnH).build();
        this.clearHistoryButton.active = !this.pendingClearHistory && this.recordedRewindTicks > 0;
        addRenderableWidget(this.clearHistoryButton);
    }

    private void buildLoopTab(int colL, int contentW, int row, int btnH) {
        int halfW = (contentW - 8) / 2;

        // Row 1: Loop Duration + Max Echoes (1..4)
        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.loop_duration", loopDurationTicks / 20),
                b -> {
                    cycleLoopDuration();
                    init();
                }).bounds(colL, row, halfW, btnH).build());

        this.echoCountButton = Button.builder(
                buildEchoCountLabel(),
                b -> {
                    loopMaxLayers = (loopMaxLayers % 4) + 1;
                    if (loopRecordedLayers > loopMaxLayers) {
                        loopRecordedLayers = loopMaxLayers;
                    }
                    init();
                }).bounds(colL + halfW + 8, row, contentW - halfW - 8, btnH).build();
        addRenderableWidget(this.echoCountButton);

        row += 28;

        // Row 2: Ghost Workers toggle (full width for readability)
        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.workers", onOff(ghostWorkers)),
                b -> {
                    ghostWorkers = !ghostWorkers;
                    init();
                }).bounds(colL, row, contentW, btnH).build());

        row += 28;

        // Row 3: Record/+Overdub + Play + Stop
        int thirdGap = 6;
        int thirdW = (contentW - thirdGap * 2) / 3;
        this.loopRecordButton = Button.builder(
                buildLoopRecordLabel(),
                b -> commitWithActionAndClose(UpdateAnchorPayload.Action.LOOP_RECORD)
        ).bounds(colL, row, thirdW, btnH).build();
        addRenderableWidget(this.loopRecordButton);

        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.loop_play"),
                b -> commitWithActionAndClose(UpdateAnchorPayload.Action.LOOP_PLAY)
        ).bounds(colL + thirdW + thirdGap, row, thirdW, btnH).build());

        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.loop_stop"),
                b -> commitWithActionAndClose(UpdateAnchorPayload.Action.LOOP_STOP)
        ).bounds(colL + (thirdW + thirdGap) * 2, row, contentW - (thirdW + thirdGap) * 2, btnH).build());
    }

    private final class RadiusSlider extends AbstractSliderButton {
        private final int minRadius;
        private final int maxRadius;

        RadiusSlider(int x, int y, int w, int h, int minRadius, int maxRadius, double initialValue) {
            super(x, y, w, h, Component.empty(), initialValue);
            this.minRadius = minRadius;
            this.maxRadius = maxRadius;
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            this.setMessage(Component.translatable("gui.chronofield.radius", String.format(Locale.ROOT, "%.0f", radius)));
        }

        @Override
        protected void applyValue() {
            radius = Math.round(minRadius + this.value * (maxRadius - minRadius));
            refreshOffsetSliders();
        }
    }

    private Vec3i effectiveOffset() {
        boolean sameSize = radius == initialRadius && shape == initialShape;
        // Untouched values are passed through, so a Phase Caliper box that misses its anchor stays where it is
        if (sameSize && offset.equals(initialOffset)) return offset;
        return clampOffset(offset);
    }

    private Vec3i clampOffset(Vec3i requested) {
        double halfX = radius;
        double halfY = radius;
        double halfZ = radius;
        ClientFieldCache.ClientField live = ClientFieldCache.getField(fieldId);
        // A box only keeps its custom dimensions while neither its shape nor its radius is edited
        if (shape == FieldShape.BOX && initialShape == FieldShape.BOX && radius == initialRadius && live != null) {
            halfX = live.box.getXsize() * 0.5;
            halfY = live.box.getYsize() * 0.5;
            halfZ = live.box.getZsize() * 0.5;
        }
        return ChronoField.clampAnchorOffset(shape, requested, halfX, halfY, halfZ);
    }

    private void refreshOffsetSliders() {
        offsetSliders.forEach(OffsetSlider::refresh);
    }

    private final class OffsetSlider extends AbstractSliderButton {
        private final Direction.Axis axis;

        OffsetSlider(int x, int y, int w, int h, Direction.Axis axis) {
            super(x, y, w, h, Component.empty(), 0.5);
            this.axis = axis;
            refresh();
        }

        private int limit() {
            return clampOffset(Vec3i.ZERO.relative(axis, 1024)).get(axis);
        }

        void refresh() {
            int limit = limit();
            this.value = limit == 0 ? 0.5 : Math.clamp(0.5 + effectiveOffset().get(axis) / (2.0 * limit), 0.0, 1.0);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            this.setMessage(Component.translatable("gui.chronofield.offset", axis.getName().toUpperCase(Locale.ROOT), effectiveOffset().get(axis)));
        }

        @Override
        protected void applyValue() {
            int limit = limit();
            int target = (int) Math.round((this.value * 2.0 - 1.0) * limit);
            offset = offset.relative(axis, target - offset.get(axis));
            refreshOffsetSliders();
        }
    }

    private final class SpeedSlider extends AbstractSliderButton {
        SpeedSlider(int x, int y, int w, int h, double initialValue) {
            super(x, y, w, h, Component.empty(), initialValue);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            String formatted = switch (mode) {
                case STASIS -> "0.00";
                case LOOP -> "1.00";
                case ANOMALY -> "???";
                case REWIND -> String.format(Locale.ROOT, "%.2f", rewindSpeed);
                case KINETIC -> String.format(Locale.ROOT, "0.05..%.2f", Math.max(0.5, timeScale));
                case PULSE -> pulseScaleLabel(pulseScaleA) + " / " + pulseScaleLabel(pulseScaleB);
                case DILATION -> String.format(Locale.ROOT, "%.2f", timeScale);
            };
            this.setMessage(Component.translatable("gui.chronofield.speed", formatted));
        }

        @Override
        protected void applyValue() {
            if (mode == TimeMode.DILATION || mode == TimeMode.KINETIC) {
                int idx = (int) Math.round(this.value * (DILATION_PRESETS.length - 1));
                idx = Math.clamp(idx, 0, DILATION_PRESETS.length - 1);
                timeScale = mode == TimeMode.KINETIC ? Math.max(0.5, DILATION_PRESETS[idx]) : DILATION_PRESETS[idx];
            }
        }
    }

    private static int findNearestDilationIndex(double scale) {
        int bestIdx = 0;
        double bestDiff = Double.MAX_VALUE;
        for (int i = 0; i < DILATION_PRESETS.length; i++) {
            double d = Math.abs(DILATION_PRESETS[i] - scale);
            if (d < bestDiff) {
                bestDiff = d;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static TimeMode nextPrimaryMode(TimeMode current) {
        return switch (current) {
            case DILATION -> TimeMode.STASIS;
            case STASIS -> TimeMode.KINETIC;
            case KINETIC -> TimeMode.PULSE;
            case PULSE -> TimeMode.LOOP;
            case LOOP, REWIND, ANOMALY -> TimeMode.DILATION;
        };
    }

    private static String pulseScaleLabel(double scale) {
        if (scale <= 0.0) return "STASIS";
        return String.format(Locale.ROOT, "%.2fx", scale);
    }

    private static double nextPulseScale(double current) {
        for (int i = 0; i < PULSE_SCALE_PRESETS.length; i++) {
            if (Math.abs(PULSE_SCALE_PRESETS[i] - current) < 0.02) {
                return PULSE_SCALE_PRESETS[(i + 1) % PULSE_SCALE_PRESETS.length];
            }
        }
        return PULSE_SCALE_PRESETS[0];
    }

    private static int nextPulseInterval(int current) {
        for (int i = 0; i < PULSE_INTERVAL_PRESETS.length; i++) {
            if (PULSE_INTERVAL_PRESETS[i] == current) {
                return PULSE_INTERVAL_PRESETS[(i + 1) % PULSE_INTERVAL_PRESETS.length];
            }
        }
        return PULSE_INTERVAL_PRESETS[2];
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

    public static Component onOff(boolean value) {
        return Component.translatable(value ? "gui.chronofield.on" : "gui.chronofield.off");
    }

    private static Component yesNo(boolean value) {
        return Component.translatable(value ? "gui.chronofield.yes" : "gui.chronofield.no");
    }

    public static Component modeLabel(TimeMode mode) {
        return Component.translatable("gui.chronofield.mode." + mode.name().toLowerCase(Locale.ROOT));
    }

    public static Component shapeLabel(FieldShape shape) {
        return Component.translatable("gui.chronofield.shape." + shape.name().toLowerCase(Locale.ROOT));
    }

    public static Component borderLabel(FieldVisibility vis) {
        return switch (vis) {
            case FULL -> Component.translatable("gui.chronofield.border.full");
            case OUTLINE -> Component.translatable("gui.chronofield.border.outline");
            case HIDDEN -> Component.translatable("gui.chronofield.border.hidden");
        };
    }

    private static Component redstoneLabel(int mode) {
        return Component.translatable(REDSTONE_KEYS[Math.floorMod(mode, REDSTONE_KEYS.length)]);
    }

    private static Component exemptionLabel(ExemptionMode mode) {
        return switch (mode) {
            case LISTED_ONLY -> Component.translatable("gui.chronofield.exemption.listed");
            case ALL_PLAYERS -> Component.translatable("gui.chronofield.exemption.all");
            case NONE -> Component.translatable("gui.chronofield.exemption.none");
        };
    }

    public static Component filterLabel(TargetFilterMode mode) {
        return switch (mode) {
            case ALL -> Component.translatable("gui.chronofield.filter.all");
            case WHITELIST -> Component.translatable("gui.chronofield.filter.whitelist");
            case BLACKLIST -> Component.translatable("gui.chronofield.filter.blacklist");
            case HOSTILES -> Component.translatable("gui.chronofield.filter.hostiles");
        };
    }

    public static Component loopStateLabel(String state) {
        if ("RECORDING".equals(state)) return Component.translatable("gui.chronofield.loop_state.recording");
        if ("PLAYING".equals(state)) return Component.translatable("gui.chronofield.loop_state.playing");
        return Component.translatable("gui.chronofield.loop_state.idle");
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
        if (pendingClearHistory && action != UpdateAnchorPayload.Action.TRIGGER_REWIND) {
            sendUpdate(UpdateAnchorPayload.Action.CLEAR_REWIND_HISTORY);
        }
        sendUpdate(action);
        onClose();
    }

    public void setDraftRadiusForTest(double radius) {
        this.radius = radius;
    }

    public void setDraftOffsetForTest(Vec3i offset) {
        this.offset = offset;
        refreshOffsetSliders();
    }

    private void sendUpdate(UpdateAnchorPayload.Action action) {
        if (!ClientPlayNetworking.canSend(UpdateAnchorPayload.TYPE)) return;
        ClientPlayNetworking.send(new UpdateAnchorPayload(
                anchorPos, mode, shape, radius, timeScale, exemptionMode, redstoneMode,
                active, loopDurationTicks, maxRewindTicks, rewindSpeed, autoRewindOnExplosion,
                priority, loopMaxLayers, visibility, filterMode, new ArrayList<>(filteredEntities),
                pulseScaleA, pulseScaleB, pulseIntervalTicks, effectiveOffset(), action
        ));
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int cx = this.width / 2;
        int top = Math.max(4, (this.height - PANEL_H) / 2);
        int panelL = cx - PANEL_W / 2;
        int panelR = cx + PANEL_W / 2;
        int panelB = top + PANEL_H;
        int colL = cx - 160;
        int contentW = 320;

        // Outer panel background & accent border
        graphics.fill(panelL, top, panelR, panelB, 0xDC0B1220);
        graphics.outline(panelL, top, PANEL_W, PANEL_H, 0xFF38BDF8);

        // Header
        graphics.centeredText(this.font, this.title, cx, top + 6, 0xFF38BDF8);
        Component fluxText = creativeMode
                ? Component.translatable("gui.chronofield.subtitle_flux_inf")
                : Component.literal(String.format(Locale.ROOT, "%.0f/%.0f", fluxCurrent, fluxMax));
        var subtitle = Component.translatable("gui.chronofield.subtitle", fieldId, fluxText);
        if (!linkedFieldId.isEmpty()) {
            subtitle.append(Component.literal(" | <- " + linkedFieldId));
        }
        if (linkedFollowerCount > 0) {
            subtitle.append(Component.translatable("gui.chronofield.subtitle_chain", linkedFollowerCount));
        }
        if (!"IDLE".equals(loopState)) {
            subtitle.append(Component.translatable("gui.chronofield.subtitle_loop", loopStateLabel(loopState)));
        }
        graphics.centeredText(this.font, subtitle, cx, top + 17, 0xFF94A3B8);

        // Divider below tab bar + active tab highlight strip
        int tabBottom = top + 50;
        graphics.fill(colL, tabBottom, colL + contentW, tabBottom + 1, 0x5538BDF8);
        int tabGap = 4;
        int tabW = (contentW - tabGap * 2) / 3;
        int activeIdx = this.currentTab.ordinal();
        int activeX = colL + activeIdx * (tabW + tabGap);
        int activeW = (activeIdx == 2) ? (colL + contentW - activeX) : tabW;
        graphics.fill(activeX, tabBottom - 1, activeX + activeW, tabBottom + 1, 0xFF38BDF8);

        // Contextual tab footer info / progress bars
        int infoY = top + 168;
        if (this.currentTab == Tab.GENERAL) {
            if (this.mode != TimeMode.PULSE) {
                graphics.centeredText(this.font, Component.translatable("gui.chronofield.general_hint"), cx, top + 176, 0xFF64748B);
            }
        } else if (this.currentTab == Tab.REWIND) {
            int barX = colL;
            int barY = top + 154;
            int barH = 10;
            double ratio = maxRewindTicks > 0 ? Math.clamp((double) recordedRewindTicks / maxRewindTicks, 0.0, 1.0) : 0.0;
            graphics.fill(barX, barY, barX + contentW, barY + barH, 0x881E293B);
            int fillW = (int) Math.round(contentW * ratio);
            if (fillW > 0) {
                graphics.fill(barX, barY, barX + fillW, barY + barH, 0xFF8B5CF6);
            }
            graphics.outline(barX, barY, contentW, barH, 0x88C084FC);
            Component bufLabel = Component.translatable(
                    "gui.chronofield.rewind_buffer_label",
                    String.format(Locale.ROOT, "%.1f", recordedRewindTicks / 20.0),
                    Math.max(1, maxRewindTicks / 20)
            );
            graphics.centeredText(this.font, bufLabel, cx, barY + 14, 0xFFCBD5E1);
        } else if (this.currentTab == Tab.LOOP) {
            Component hint = Component.translatable(
                    ghostWorkers ? "gui.chronofield.workers_hint_on" : "gui.chronofield.workers_hint_off"
            );
            graphics.centeredText(this.font, hint, cx, infoY, ghostWorkers ? 0xFF34D399 : 0xFF94A3B8);
        }

        // Divider above Done/Cancel footer
        int footerDivY = top + PANEL_H - 34;
        graphics.fill(colL, footerDivY, colL + contentW, footerDivY + 1, 0x3338BDF8);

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
