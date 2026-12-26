package com.chronofield.client.screen;

import com.chronofield.core.GateMath;
import com.chronofield.core.GateSettings;
import com.chronofield.network.OpenGateScreenPayload;
import com.chronofield.network.UpdateGatePayload;
import com.chronofield.registry.ModRegistry;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.function.Supplier;

/** Settings of a Chronometer Gate track. Changes are drafts until Done. */
public class ChronoGateScreen extends Screen {
    private static final int WIDTH = 240;
    private static final int ROW_STEP = 22;
    /** Seven controls, the times and the Done row. */
    private static final int ROWS = 9;

    private final BlockPos pos;
    private final int lastTime;
    private final int bestTime;
    private boolean enabled;
    private boolean recordOnRedstone;
    private boolean replayOnRedstone;
    private boolean repeat;
    private boolean race;
    private int trackWidth;
    private boolean clearRecordings;
    private int top;

    public ChronoGateScreen(OpenGateScreenPayload data) {
        super(Component.translatable("screen.chronofield.chrono_gate"));
        pos = data.pos();
        lastTime = data.lastTime();
        bestTime = data.bestTime();
        GateSettings settings = data.settings();
        enabled = settings.enabled();
        recordOnRedstone = settings.recordOnRedstone();
        replayOnRedstone = settings.replayOnRedstone();
        repeat = settings.repeat();
        race = settings.race();
        trackWidth = settings.width();
    }

    @Override
    protected void init() {
        int left = (width - WIDTH) / 2;
        top = Math.max(22, (height - ROWS * ROW_STEP) / 2);
        toggle(0, () -> option("enabled", enabled ? "on" : "off"), () -> enabled = !enabled);
        toggle(1, () -> option("record", recordOnRedstone ? "redstone" : "passing"),
                () -> recordOnRedstone = !recordOnRedstone);
        toggle(2, () -> option("replay_start", replayOnRedstone ? "redstone" : "finishing"),
                () -> replayOnRedstone = !replayOnRedstone);
        toggle(3, () -> option("replay", repeat ? "repeat" : "once"), () -> repeat = !repeat);
        toggle(4, () -> option("race", race ? "on" : "off"), () -> race = !race);
        addRenderableWidget(new WidthSlider(left, top + 5 * ROW_STEP));
        Button clear = addRenderableWidget(Button.builder(Component.translatable("gui.chronofield.gate.clear"), button -> {
            clearRecordings = true;
            button.active = false;
        }).bounds(left, top + 6 * ROW_STEP, WIDTH, 20).build());
        clear.active = !clearRecordings && lastTime > 0;

        int half = (WIDTH - 4) / 2;
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> {
            if (ClientPlayNetworking.canSend(UpdateGatePayload.TYPE)) {
                ClientPlayNetworking.send(new UpdateGatePayload(pos,
                        new GateSettings(enabled, recordOnRedstone, replayOnRedstone, repeat, race, trackWidth), clearRecordings));
            }
            onClose();
        }).bounds(left, top + 8 * ROW_STEP, half, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), button -> onClose())
                .bounds(left + half + 4, top + 8 * ROW_STEP, half, 20).build());
    }

    private void toggle(int row, Supplier<Component> label, Runnable flip) {
        addRenderableWidget(Button.builder(label.get(), button -> {
            flip.run();
            button.setMessage(label.get());
        }).bounds((width - WIDTH) / 2, top + row * ROW_STEP, WIDTH, 20).build());
    }

    private static Component option(String name, String value) {
        return Component.translatable("gui.chronofield.gate." + name,
                Component.translatable("gui.chronofield.gate.value." + value));
    }

    private static String time(int ticks) {
        return ticks > 0 ? GateMath.formatTime(ticks) : "-";
    }

    @Override
    public void tick() {
        super.tick();
        if (minecraft.level != null && !minecraft.level.getBlockState(pos).is(ModRegistry.CHRONO_GATE_BLOCK)) onClose();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int cx = width / 2;
        int panelTop = top - 18;
        int panelHeight = ROWS * ROW_STEP + 22;
        graphics.fill(cx - WIDTH / 2 - 8, panelTop, cx + WIDTH / 2 + 8, panelTop + panelHeight, 0xDC0B1220);
        graphics.outline(cx - WIDTH / 2 - 8, panelTop, WIDTH + 16, panelHeight, 0xFF38BDF8);
        graphics.centeredText(font, title, cx, panelTop + 6, 0xFF38BDF8);
        graphics.centeredText(font, Component.translatable("gui.chronofield.gate.times",
                        time(clearRecordings ? 0 : bestTime), time(clearRecordings ? 0 : lastTime)),
                cx, top + 7 * ROW_STEP + 6, 0xFFE8D27A);
        super.extractRenderState(graphics);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private final class WidthSlider extends AbstractSliderButton {
        private static final int SPAN = GateSettings.MAX_WIDTH - GateSettings.MIN_WIDTH;

        private WidthSlider(int x, int y) {
            super(x, y, WIDTH, 20, Component.empty(), (trackWidth - GateSettings.MIN_WIDTH) / (double) SPAN);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            setMessage(Component.translatable("gui.chronofield.gate.width", trackWidth));
        }

        @Override
        protected void applyValue() {
            trackWidth = GateSettings.MIN_WIDTH + (int) Math.round(value * SPAN);
        }
    }
}
