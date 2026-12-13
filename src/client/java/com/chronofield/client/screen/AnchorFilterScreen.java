package com.chronofield.client.screen;

import com.chronofield.core.ChronoField;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.registry.ModRegistry;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Searchable, paginated mob/entity target filter screen opened from ChronoAnchorScreen.
 * Supports adding/removing any registered vanilla or modded EntityType and switching between
 * ALL, WHITELIST (Only listed), BLACKLIST (Exclude listed), and HOSTILES modes.
 */
public class AnchorFilterScreen extends Screen {
    private static final int PANEL_W = 332;
    private static final int PANEL_H = 228;
    private static final int ROWS = 5;
    private static final int COLS = 2;
    private static final int PAGE_SIZE = ROWS * COLS;

    private static final List<String> COMMON_ORDER = List.of(
            "minecraft:zombie",
            "minecraft:skeleton",
            "minecraft:creeper",
            "minecraft:spider",
            "minecraft:enderman",
            "minecraft:witch",
            "minecraft:phantom",
            "minecraft:blaze",
            "minecraft:ghast",
            "minecraft:wither_skeleton",
            "minecraft:piglin",
            "minecraft:pillager",
            "minecraft:ravager",
            "minecraft:warden",
            "minecraft:slime",
            "minecraft:villager",
            "minecraft:iron_golem",
            "minecraft:sheep",
            "minecraft:cow",
            "minecraft:pig",
            "minecraft:chicken",
            "minecraft:wolf",
            "minecraft:horse",
            "minecraft:arrow",
            "minecraft:spectral_arrow",
            "minecraft:tnt",
            "minecraft:item",
            "minecraft:falling_block",
            "minecraft:fireball"
    );

    private record Entry(Identifier id, String displayName, String searchKey) {}

    private final ChronoAnchorScreen parent;
    private final String fieldId;
    private TargetFilterMode filterMode;
    private final Set<Identifier> selectedEntities = new LinkedHashSet<>();

    private final List<Entry> allEntries = new ArrayList<>();
    private final List<Entry> visibleEntries = new ArrayList<>();
    private final Button[] slotButtons = new Button[PAGE_SIZE];
    private final Identifier[] slotIds = new Identifier[PAGE_SIZE];

    private EditBox searchBox;
    private String searchQuery = "";
    private int page = 0;

    private Button modeButton;
    private Button clearButton;
    private Button prevButton;
    private Button pageLabelButton;
    private Button nextButton;

    public AnchorFilterScreen(
            ChronoAnchorScreen parent,
            String fieldId,
            TargetFilterMode initialMode,
            Collection<Identifier> initialEntities
    ) {
        super(Component.translatable("screen.chronofield.anchor_filter"));
        this.parent = parent;
        this.fieldId = fieldId;
        this.filterMode = initialMode;
        this.selectedEntities.addAll(initialEntities);
        buildAllEntries();
    }

    private void buildAllEntries() {
        allEntries.clear();
        Set<Identifier> nearbyTypes = new LinkedHashSet<>();
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != null && mc.player != null) {
            for (Entity e : mc.level.getEntities(mc.player, mc.player.getBoundingBox().inflate(32.0))) {
                EntityType<?> t = e.getType();
                if (t != EntityTypes.PLAYER && t != ModRegistry.ECHO_PHANTOM_ENTITY) {
                    nearbyTypes.add(BuiltInRegistries.ENTITY_TYPE.getKey(t));
                }
            }
        }

        List<Entry> selectedList = new ArrayList<>();
        List<Entry> nearbyList = new ArrayList<>();
        List<Entry> commonList = new ArrayList<>();
        List<Entry> restList = new ArrayList<>();

        for (Identifier id : BuiltInRegistries.ENTITY_TYPE.keySet()) {
            EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getValue(id);
            if (type == null || type == EntityTypes.PLAYER || type == ModRegistry.ECHO_PHANTOM_ENTITY) {
                continue;
            }
            String display = type.getDescription().getString();
            String key = (display + " " + id.toString() + " " + id.getPath()).toLowerCase(Locale.ROOT);
            Entry entry = new Entry(id, display, key);

            if (selectedEntities.contains(id)) {
                selectedList.add(entry);
            } else if (nearbyTypes.contains(id)) {
                nearbyList.add(entry);
            } else if (COMMON_ORDER.contains(id.toString())) {
                commonList.add(entry);
            } else {
                restList.add(entry);
            }
        }

        Comparator<Entry> alpha = Comparator.comparing(e -> e.displayName.toLowerCase(Locale.ROOT));
        selectedList.sort(alpha);
        nearbyList.sort(alpha);
        commonList.sort(Comparator.comparingInt(e -> COMMON_ORDER.indexOf(e.id.toString())));
        restList.sort(alpha);

        allEntries.addAll(selectedList);
        allEntries.addAll(nearbyList);
        allEntries.addAll(commonList);
        allEntries.addAll(restList);
    }

    @Override
    protected void init() {
        this.clearWidgets();
        int cx = this.width / 2;
        int top = Math.max(4, (this.height - PANEL_H) / 2);
        int colL = cx - 156;
        int btnH = 20;

        // Row 1: Filter Mode + Search Box + Clear
        int row = top + 29;
        this.modeButton = addRenderableWidget(Button.builder(
                buildModeLabel(),
                b -> {
                    filterMode = filterMode.next();
                    syncToParent();
                    refreshWidgets();
                }).bounds(colL, row, 106, btnH).build());

        this.searchBox = new EditBox(this.font, colL + 110, row, 146, btnH, Component.translatable("gui.chronofield.filter_search"));
        this.searchBox.setMaxLength(48);
        this.searchBox.setValue(searchQuery);
        this.searchBox.setHint(Component.translatable("gui.chronofield.filter_search_hint"));
        this.searchBox.setResponder(text -> {
            this.searchQuery = text != null ? text : "";
            this.page = 0;
            rebuildFilteredList();
            refreshWidgets();
        });
        addRenderableWidget(this.searchBox);

        this.clearButton = addRenderableWidget(Button.builder(
                buildClearLabel(),
                b -> {
                    selectedEntities.clear();
                    syncToParent();
                    refreshWidgets();
                }).bounds(colL + 260, row, 52, btnH).build());

        // Rows 2..6: 2-column x 5-row mob toggle grid
        int gridTop = top + 53;
        for (int r = 0; r < ROWS; r++) {
            for (int c = 0; c < COLS; c++) {
                int idx = r * COLS + c;
                int bx = c == 0 ? colL : colL + 158;
                int by = gridTop + r * 22;
                final int slot = idx;
                slotButtons[idx] = addRenderableWidget(Button.builder(
                        Component.empty(),
                        b -> onSlotClicked(slot)
                ).bounds(bx, by, 154, btnH).build());
            }
        }

        // Row 7: Pagination
        int navRow = top + 169;
        this.prevButton = addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.filter_prev"),
                b -> {
                    if (page > 0) {
                        page--;
                        refreshWidgets();
                    }
                }).bounds(colL, navRow, 66, btnH).build());

        this.pageLabelButton = addRenderableWidget(Button.builder(
                Component.empty(),
                b -> {}
        ).bounds(colL + 70, navRow, 172, btnH).build());
        this.pageLabelButton.active = false;

        this.nextButton = addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.filter_next"),
                b -> {
                    int maxPage = Math.max(0, (visibleEntries.size() - 1) / PAGE_SIZE);
                    if (page < maxPage) {
                        page++;
                        refreshWidgets();
                    }
                }).bounds(colL + 246, navRow, 66, btnH).build());

        // Row 8: Back to Anchor
        addRenderableWidget(Button.builder(
                Component.translatable("gui.chronofield.back"),
                b -> onClose()
        ).bounds(cx - 65, top + 197, 130, btnH).build());

        rebuildFilteredList();
        refreshWidgets();
    }

    private void onSlotClicked(int slot) {
        Identifier id = slotIds[slot];
        if (id == null) return;

        if (selectedEntities.contains(id)) {
            selectedEntities.remove(id);
        } else if (selectedEntities.size() < ChronoField.MAX_FILTERED_ENTITY_TYPES) {
            selectedEntities.add(id);
            // Friendly auto-switch: adding a mob while in default ALL mode switches to WHITELIST ("Only")
            // so the user's filter immediately takes effect!
            if (filterMode == TargetFilterMode.ALL) {
                filterMode = TargetFilterMode.WHITELIST;
            }
        }
        syncToParent();
        refreshWidgets();
    }

    private void rebuildFilteredList() {
        visibleEntries.clear();
        String q = searchQuery.trim().toLowerCase(Locale.ROOT);
        for (Entry e : allEntries) {
            if (q.isEmpty() || e.searchKey.contains(q)) {
                visibleEntries.add(e);
            }
        }
        int maxPage = Math.max(0, (visibleEntries.size() - 1) / PAGE_SIZE);
        if (page > maxPage) {
            page = maxPage;
        }
    }

    private void refreshWidgets() {
        if (modeButton != null) {
            modeButton.setMessage(buildModeLabel());
        }
        if (clearButton != null) {
            clearButton.setMessage(buildClearLabel());
            clearButton.active = !selectedEntities.isEmpty();
        }

        int totalPages = Math.max(1, (visibleEntries.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int start = page * PAGE_SIZE;

        for (int i = 0; i < PAGE_SIZE; i++) {
            int dataIdx = start + i;
            Button btn = slotButtons[i];
            if (btn == null) continue;
            if (dataIdx < visibleEntries.size()) {
                Entry entry = visibleEntries.get(dataIdx);
                slotIds[i] = entry.id;
                boolean selected = selectedEntities.contains(entry.id);
                btn.setVisible(true);
                btn.active = true;
                String shortName = trimLabel(entry.displayName, 17);
                if (selected) {
                    btn.setMessage(Component.literal("[+] ").withStyle(ChatFormatting.GREEN)
                            .append(Component.literal(shortName).withStyle(ChatFormatting.WHITE)));
                } else {
                    btn.setMessage(Component.literal("[ ] ").withStyle(ChatFormatting.GRAY)
                            .append(Component.literal(shortName).withStyle(ChatFormatting.GRAY)));
                }
            } else {
                slotIds[i] = null;
                btn.setVisible(false);
                btn.active = false;
            }
        }

        if (prevButton != null) {
            prevButton.active = page > 0;
        }
        if (nextButton != null) {
            nextButton.active = (page + 1) < totalPages;
        }
        if (pageLabelButton != null) {
            pageLabelButton.setMessage(Component.translatable(
                    "gui.chronofield.filter_page",
                    page + 1, totalPages, selectedEntities.size()
            ));
        }
    }

    private Component buildModeLabel() {
        return Component.translatable("gui.chronofield.mode", ChronoAnchorScreen.filterLabel(filterMode));
    }

    private Component buildClearLabel() {
        return Component.translatable("gui.chronofield.filter_clear", selectedEntities.size());
    }

    private static String trimLabel(String text, int maxChars) {
        if (text.length() <= maxChars) return text;
        return text.substring(0, Math.max(1, maxChars - 2)) + "..";
    }

    private void syncToParent() {
        parent.applyTargetFilter(filterMode, selectedEntities);
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreenAndShow(parent);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int cx = this.width / 2;
        int top = Math.max(4, (this.height - PANEL_H) / 2);
        int panelL = cx - PANEL_W / 2;
        int panelR = cx + PANEL_W / 2;
        int panelB = top + PANEL_H;

        graphics.fill(panelL, top, panelR, panelB, 0xE00B1220);
        graphics.outline(panelL, top, PANEL_W, PANEL_H, 0xFF38BDF8);

        graphics.centeredText(this.font, this.title, cx, top + 6, 0xFF38BDF8);
        Component hint = switch (filterMode) {
            case ALL -> Component.translatable("gui.chronofield.filter_hint.all");
            case WHITELIST -> Component.translatable("gui.chronofield.filter_hint.whitelist");
            case BLACKLIST -> Component.translatable("gui.chronofield.filter_hint.blacklist");
            case HOSTILES -> Component.translatable("gui.chronofield.filter_hint.hostiles");
        };
        graphics.centeredText(this.font, hint, cx, top + 17, 0xFF94A3B8);

        super.extractRenderState(graphics);
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }
}
