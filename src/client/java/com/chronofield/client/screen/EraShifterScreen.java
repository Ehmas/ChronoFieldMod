package com.chronofield.client.screen;

import com.chronofield.core.EraRegion;
import com.chronofield.network.OpenEraScreenPayload;
import com.chronofield.network.UpdateEraPayload;
import com.chronofield.registry.ModRegistry;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

import java.util.function.IntConsumer;

/** Region and controls of an Era Shifter. The sliders are drafts until a button other than Cancel. */
public class EraShifterScreen extends Screen {
    private static final int WIDTH = 240;
    private static final int ROW_STEP = 22;
    /** Three sliders, the outline switch, the status, Save, Shift and the Done row. */
    private static final int ROWS = 8;

    private final OpenEraScreenPayload data;
    private int radius;
    private int regionHeight;
    private int offset;
    private boolean outline;
    private Button shift;
    private Button done;
    /** Done was pressed once although it would forget the stored era. */
    private boolean confirming;
    private int top;

    public EraShifterScreen(OpenEraScreenPayload data) {
        super(Component.translatable("screen.chronofield.era_shifter"));
        this.data = data;
        radius = Math.min(data.region().radius(), data.maxRadius());
        regionHeight = Math.min(data.region().height(), data.maxHeight());
        offset = data.region().offset();
        outline = data.outline();
    }

    @Override
    protected void init() {
        int left = (width - WIDTH) / 2;
        top = Math.max(22, (height - ROWS * ROW_STEP) / 2);
        slider(0, "radius", EraRegion.MIN_RADIUS, data.maxRadius(), radius, value -> radius = value);
        slider(1, "height", EraRegion.MIN_HEIGHT, data.maxHeight(), regionHeight, value -> regionHeight = value);
        slider(2, "offset", -EraRegion.MAX_OFFSET, EraRegion.MAX_OFFSET, offset, value -> offset = value);
        addRenderableWidget(Button.builder(outlineLabel(), button -> {
            outline = !outline;
            button.setMessage(outlineLabel());
        }).bounds(left, top + 3 * ROW_STEP, WIDTH, 20).build());

        Button save = addRenderableWidget(Button.builder(Component.translatable("gui.chronofield.era.save"),
                        button -> send(UpdateEraPayload.Action.SAVE))
                .bounds(left, top + 5 * ROW_STEP, WIDTH, 20).build());
        save.active = !data.sweeping();
        shift = addRenderableWidget(Button.builder(Component.translatable("gui.chronofield.era.shift"),
                        button -> send(UpdateEraPayload.Action.SHIFT))
                .bounds(left, top + 6 * ROW_STEP, WIDTH, 20).build());

        int half = (WIDTH - 4) / 2;
        done = addRenderableWidget(Button.builder(Component.translatable("gui.done"), button -> {
            if (data.hasEra() && regionChanged() && !confirming) {
                confirming = true;
                button.setMessage(Component.translatable("gui.chronofield.era.confirm"));
            } else {
                send(UpdateEraPayload.Action.APPLY);
            }
        }).bounds(left, top + 7 * ROW_STEP, half, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.cancel"), button -> onClose())
                .bounds(left + half + 4, top + 7 * ROW_STEP, half, 20).build());
        changed();
    }

    private EraRegion region() {
        return new EraRegion(radius, regionHeight, offset);
    }

    private boolean regionChanged() {
        return !region().equals(data.region());
    }

    private void changed() {
        if (done == null) return;
        confirming = false;
        done.setMessage(Component.translatable("gui.done"));
        // Shifting swaps the stored region, not the one still being chosen
        shift.active = data.hasEra() && !data.sweeping() && !regionChanged();
    }

    private void send(UpdateEraPayload.Action action) {
        if (ClientPlayNetworking.canSend(UpdateEraPayload.TYPE)) {
            ClientPlayNetworking.send(new UpdateEraPayload(data.pos(), action, region(), outline));
        }
        onClose();
    }

    private Component outlineLabel() {
        return Component.translatable("gui.chronofield.era.outline." + (outline ? "on" : "off"));
    }

    private void slider(int row, String name, int min, int max, int initial, IntConsumer store) {
        addRenderableWidget(new AbstractSliderButton((width - WIDTH) / 2, top + row * ROW_STEP, WIDTH, 20,
                Component.translatable("gui.chronofield.era." + name, initial),
                (initial - min) / (double) Math.max(1, max - min)) {
            private int current = initial;

            @Override
            protected void updateMessage() {
                setMessage(Component.translatable("gui.chronofield.era." + name, current));
            }

            @Override
            protected void applyValue() {
                current = min + (int) Math.round(value * (max - min));
                store.accept(current);
                changed();
            }
        });
    }

    @Override
    public void tick() {
        super.tick();
        BlockPos pos = data.pos();
        if (minecraft.level != null && !minecraft.level.getBlockState(pos).is(ModRegistry.ERA_SHIFTER_BLOCK)) onClose();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int cx = width / 2;
        int panelTop = top - 18;
        int panelHeight = ROWS * ROW_STEP + 22;
        graphics.fill(cx - WIDTH / 2 - 8, panelTop, cx + WIDTH / 2 + 8, panelTop + panelHeight, 0xDC0B1220);
        graphics.outline(cx - WIDTH / 2 - 8, panelTop, WIDTH + 16, panelHeight, 0xFF38BDF8);
        graphics.centeredText(font, title, cx, panelTop + 6, 0xFF38BDF8);
        String status = data.sweeping() ? "sweeping" : data.hasEra() ? "saved" : "empty";
        graphics.centeredText(font, Component.translatable("gui.chronofield.era.status." + status),
                cx, top + 4 * ROW_STEP + 6, 0xFFE8D27A);
        super.extractRenderState(graphics);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
