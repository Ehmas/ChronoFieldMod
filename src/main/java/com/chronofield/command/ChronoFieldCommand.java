package com.chronofield.command;

import com.chronofield.config.ChronoFieldConfig;
import com.chronofield.core.CausalityMode;
import com.chronofield.core.ChronoField;
import com.chronofield.core.ChronoFieldManager;
import com.chronofield.core.ExemptionMode;
import com.chronofield.core.FieldVisibility;
import com.chronofield.core.OverlapRule;
import com.chronofield.core.TargetFilterMode;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.TemporalRiftSpawner;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.DoubleArgument;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.arguments.coordinates.Vec3Argument;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Full mapmaker & server administrator command suite (/chronofield):
 * - /chronofield create <id> box <pos1> <pos2> <mode> [scale]
 * - /chronofield create <id> sphere <center> <radius> <mode> [scale]
 * - /chronofield remove <id>
 * - /chronofield list
 * - /chronofield info <id>
 * - /chronofield mode <id> dilation <scale>
 * - /chronofield mode <id> stasis
 * - /chronofield mode <id> rewind <duration> [speed]
 * - /chronofield exempt <id> add|remove <players>
 * - /chronofield exempt <id> mode <none|listed_only|all_players>
 * - /chronofield loop <id> record <duration> | play | stop
 * - /chronofield link <targetId> <sourceId> | unlink <targetId>
 * - /chronofield config overlap <rule> | causality <mode>
 */
public final class ChronoFieldCommand {
    private static final SimpleCommandExceptionType ERR_FIELD_NOT_FOUND =
            new SimpleCommandExceptionType(Component.literal("ChronoField not found."));
    private static final SimpleCommandExceptionType ERR_INVALID_DURATION =
            new SimpleCommandExceptionType(Component.literal("Invalid duration. Use ticks like '200t' or seconds like '10s'."));
    private static final SimpleCommandExceptionType ERR_REWIND_EMPTY =
            new SimpleCommandExceptionType(Component.literal("No recorded causality history to rewind yet."));

    private static CompletableFuture<Suggestions> suggestStrings(Iterable<String> candidates, SuggestionsBuilder builder) {
        String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
        for (String candidate : candidates) {
            if (candidate.toLowerCase(Locale.ROOT).startsWith(remaining)) {
                builder.suggest(candidate);
            }
        }
        return builder.buildFuture();
    }

    private static final SuggestionProvider<CommandSourceStack> SUGGEST_FIELD_IDS =
            SuggestionProviders.serverOnly((server, ctx, builder) -> {
                ServerLevel level = ctx.getSource() instanceof CommandSourceStack css
                        ? css.getLevel()
                        : server.overworld();
                String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
                ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
                if (mgr != null) {
                    for (ChronoField field : mgr.getAllFields()) {
                        if (field.getId().toLowerCase(Locale.ROOT).startsWith(remaining)) {
                            builder.suggest(field.getId());
                        }
                    }
                }
                return builder.buildFuture();
            });
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_CREATE_MODES =
            SuggestionProviders.serverOnly((server, ctx, builder) -> suggestStrings(List.of("dilation", "stasis", "kinetic", "pulse", "loop"), builder));
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_EXEMPT_MODES =
            SuggestionProviders.serverOnly((server, ctx, builder) -> suggestStrings(List.of("none", "listed_only", "all_players"), builder));
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_OVERLAP_RULES =
            SuggestionProviders.serverOnly((server, ctx, builder) -> suggestStrings(List.of("priority_multiplicative", "newest", "min_speed", "max_speed"), builder));
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_CAUSALITY_MODES =
            SuggestionProviders.serverOnly((server, ctx, builder) -> suggestStrings(List.of("soft", "strict"), builder));
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_DURATIONS =
            SuggestionProviders.serverOnly((server, ctx, builder) -> suggestStrings(List.of("5s", "10s", "15s", "30s"), builder));
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_VISIBILITY =
            SuggestionProviders.serverOnly((server, ctx, builder) -> suggestStrings(List.of("full", "outline", "hidden"), builder));
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_FILTER_MODES =
            SuggestionProviders.serverOnly((server, ctx, builder) -> suggestStrings(List.of("all", "whitelist", "blacklist", "hostiles"), builder));
    private static final SuggestionProvider<CommandSourceStack> SUGGEST_ENTITY_TYPES =
            SuggestionProviders.serverOnly((server, ctx, builder) -> {
                String remaining = builder.getRemaining().toLowerCase(Locale.ROOT);
                for (Identifier id : BuiltInRegistries.ENTITY_TYPE.keySet()) {
                    String full = id.toString();
                    if (full.startsWith(remaining) || id.getPath().startsWith(remaining)) {
                        builder.suggest(full);
                    }
                }
                return builder.buildFuture();
            });

    private ChronoFieldCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("chronofield")
                .requires(Commands.hasPermission(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)))
                // create
                .then(Commands.literal("create")
                        .then(Commands.argument("id", StringArgument.word())
                                .then(Commands.literal("box")
                                        .then(Commands.argument("from", Vec3Argument.vec3())
                                                .then(Commands.argument("to", Vec3Argument.vec3())
                                                        .then(Commands.argument("mode", StringArgument.word())
                                                                .suggests(SUGGEST_CREATE_MODES)
                                                                .executes(ctx -> createBox(ctx, 0.25))
                                                                .then(Commands.argument("scale", DoubleArgument.doubleArg(-2.0, 4.0))
                                                                        .executes(ctx -> createBox(ctx, DoubleArgument.getDouble(ctx, "scale"))))))))
                                .then(Commands.literal("sphere")
                                        .then(Commands.argument("center", Vec3Argument.vec3())
                                                .then(Commands.argument("radius", DoubleArgument.doubleArg(1.0, 128.0))
                                                        .then(Commands.argument("mode", StringArgument.word())
                                                                .suggests(SUGGEST_CREATE_MODES)
                                                                .executes(ctx -> createSphere(ctx, 0.25))
                                                                .then(Commands.argument("scale", DoubleArgument.doubleArg(-2.0, 4.0))
                                                                        .executes(ctx -> createSphere(ctx, DoubleArgument.getDouble(ctx, "scale"))))))))))
                // remove
                .then(Commands.literal("remove")
                        .then(Commands.argument("id", StringArgument.word())
                                .suggests(SUGGEST_FIELD_IDS)
                                .executes(ChronoFieldCommand::removeField)))
                // list
                .then(Commands.literal("list")
                        .executes(ChronoFieldCommand::listFields))
                // info
                .then(Commands.literal("info")
                        .then(Commands.argument("id", StringArgument.word())
                                .suggests(SUGGEST_FIELD_IDS)
                                .executes(ChronoFieldCommand::fieldInfo)))
                // mode
                .then(Commands.literal("mode")
                        .then(Commands.argument("id", StringArgument.word())
                                .suggests(SUGGEST_FIELD_IDS)
                                .then(Commands.literal("dilation")
                                        .then(Commands.argument("scale", DoubleArgument.doubleArg(0.05, 4.0))
                                                .executes(ChronoFieldCommand::setModeDilation)))
                                .then(Commands.literal("stasis")
                                        .executes(ChronoFieldCommand::setModeStasis))
                                .then(Commands.literal("kinetic")
                                        .executes(ctx -> setModeKinetic(ctx, 1.5))
                                        .then(Commands.argument("maxScale", DoubleArgument.doubleArg(0.5, 4.0))
                                                .executes(ctx -> setModeKinetic(ctx, DoubleArgument.getDouble(ctx, "maxScale")))))
                                .then(Commands.literal("pulse")
                                        .then(Commands.argument("scaleA", DoubleArgument.doubleArg(0.0, 4.0))
                                                .then(Commands.argument("scaleB", DoubleArgument.doubleArg(0.0, 4.0))
                                                        .executes(ctx -> setModePulse(ctx, 60))
                                                        .then(Commands.argument("interval", StringArgument.word())
                                                                .suggests(SUGGEST_DURATIONS)
                                                                .executes(ctx -> setModePulse(ctx, parseDurationTicks(StringArgument.getString(ctx, "interval"))))))))
                                .then(Commands.literal("rewind")
                                        .then(Commands.argument("duration", StringArgument.word())
                                                .suggests(SUGGEST_DURATIONS)
                                                .executes(ctx -> setModeRewind(ctx, -1.0))
                                                .then(Commands.argument("speed", DoubleArgument.doubleArg(-2.0, -0.5))
                                                        .executes(ctx -> setModeRewind(ctx, DoubleArgument.getDouble(ctx, "speed"))))))))
                // exempt
                .then(Commands.literal("exempt")
                        .then(Commands.argument("id", StringArgument.word())
                                .suggests(SUGGEST_FIELD_IDS)
                                .then(Commands.literal("add")
                                        .then(Commands.argument("targets", EntityArgument.players())
                                                .executes(ctx -> modifyExempt(ctx, true))))
                                .then(Commands.literal("remove")
                                        .then(Commands.argument("targets", EntityArgument.players())
                                                .executes(ctx -> modifyExempt(ctx, false))))
                                .then(Commands.literal("mode")
                                        .then(Commands.argument("exemptionMode", StringArgument.word())
                                                .suggests(SUGGEST_EXEMPT_MODES)
                                                .executes(ChronoFieldCommand::setExemptMode)))))
                // loop
                .then(Commands.literal("loop")
                        .then(Commands.argument("id", StringArgument.word())
                                .suggests(SUGGEST_FIELD_IDS)
                                .then(Commands.literal("record")
                                        .then(Commands.argument("duration", StringArgument.word())
                                                .suggests(SUGGEST_DURATIONS)
                                                .executes(ChronoFieldCommand::loopRecord)))
                                .then(Commands.literal("play")
                                        .executes(ChronoFieldCommand::loopPlay))
                                .then(Commands.literal("stop")
                                        .executes(ChronoFieldCommand::loopStop))))
                // link / unlink
                .then(Commands.literal("link")
                        .then(Commands.argument("targetId", StringArgument.word())
                                .suggests(SUGGEST_FIELD_IDS)
                                .then(Commands.argument("sourceId", StringArgument.word())
                                        .suggests(SUGGEST_FIELD_IDS)
                                        .executes(ChronoFieldCommand::linkFields))))
                .then(Commands.literal("unlink")
                        .then(Commands.argument("targetId", StringArgument.word())
                                .suggests(SUGGEST_FIELD_IDS)
                                .executes(ChronoFieldCommand::unlinkField)))
                // visibility
                .then(Commands.literal("visibility")
                        .then(Commands.argument("id", StringArgument.word())
                                .suggests(SUGGEST_FIELD_IDS)
                                .then(Commands.argument("visibility", StringArgument.word())
                                        .suggests(SUGGEST_VISIBILITY)
                                        .executes(ChronoFieldCommand::setVisibility))))
                // filter
                .then(Commands.literal("filter")
                        .then(Commands.argument("id", StringArgument.word())
                                .suggests(SUGGEST_FIELD_IDS)
                                .then(Commands.literal("mode")
                                        .then(Commands.argument("filterMode", StringArgument.word())
                                                .suggests(SUGGEST_FILTER_MODES)
                                                .executes(ChronoFieldCommand::setFilterMode)))
                                .then(Commands.literal("add")
                                        .then(Commands.argument("entityType", IdentifierArgument.id())
                                                .suggests(SUGGEST_ENTITY_TYPES)
                                                .executes(ctx -> modifyFilterEntity(ctx, true))))
                                .then(Commands.literal("remove")
                                        .then(Commands.argument("entityType", IdentifierArgument.id())
                                                .suggests(SUGGEST_ENTITY_TYPES)
                                                .executes(ctx -> modifyFilterEntity(ctx, false))))
                                .then(Commands.literal("clear")
                                        .executes(ChronoFieldCommand::clearFilterEntities))))
                // config
                .then(Commands.literal("config")
                        .then(Commands.literal("overlap")
                                .then(Commands.argument("rule", StringArgument.word())
                                        .suggests(SUGGEST_OVERLAP_RULES)
                                        .executes(ChronoFieldCommand::setOverlapRule)))
                        .then(Commands.literal("causality")
                                .then(Commands.argument("mode", StringArgument.word())
                                        .suggests(SUGGEST_CAUSALITY_MODES)
                                        .executes(ChronoFieldCommand::setCausalityMode))))
                // rift (survival-only chaotic Temporal Rift)
                .then(Commands.literal("rift")
                        .then(Commands.literal("spawn")
                                .executes(ctx -> spawnRift(ctx, 8.0))
                                .then(Commands.argument("radius", DoubleArgument.doubleArg(4.0, 20.0))
                                        .executes(ctx -> spawnRift(ctx, DoubleArgument.getDouble(ctx, "radius")))))
                        .then(Commands.literal("clear")
                                .executes(ChronoFieldCommand::clearRifts)))
        );
    }

    private static int spawnRift(CommandContext<CommandSourceStack> ctx, double radius) {
        ServerLevel level = ctx.getSource().getLevel();
        Vec3 pos = ctx.getSource().getPosition().add(0.0, 1.0, 0.0);
        ChronoField rift = TemporalRiftSpawner.openRift(
                level, pos, radius, ChronoFieldConfig.get().riftDurationTicks);
        ctx.getSource().sendSuccess(() -> Component.literal("Opened Temporal Rift '" + rift.getId()
                + "' (base R=" + radius + ", pulsing ±1.5 blocks)."), true);
        return 1;
    }

    private static int clearRifts(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
        if (mgr == null) return 0;
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (ChronoField f : mgr.getAllFields()) {
            if (f.getMode() == TimeMode.ANOMALY) ids.add(f.getId());
        }
        for (String id : ids) mgr.removeField(id);
        int count = ids.size();
        ctx.getSource().sendSuccess(() -> Component.literal("Cleared " + count + " Temporal Rift(s)."), true);
        return count;
    }

    private static int createBox(CommandContext<CommandSourceStack> ctx, double scale) {
        ServerLevel level = ctx.getSource().getLevel();
        String id = StringArgument.getString(ctx, "id");
        Vec3 from = Vec3Argument.getVec3(ctx, "from");
        Vec3 to = Vec3Argument.getVec3(ctx, "to");
        TimeMode mode = TimeMode.byName(StringArgument.getString(ctx, "mode"));
        if (mode == TimeMode.REWIND || mode == TimeMode.ANOMALY) {
            mode = TimeMode.DILATION;
            scale = 1.0;
        }

        double minX = Math.min(from.x, to.x), maxX = Math.max(from.x, to.x);
        double minY = Math.min(from.y, to.y), maxY = Math.max(from.y, to.y);
        double minZ = Math.min(from.z, to.z), maxZ = Math.max(from.z, to.z);
        if (maxX == minX) maxX += 1.0;
        if (maxY == minY) maxY += 1.0;
        if (maxZ == minZ) maxZ += 1.0;
        if (maxX - minX > 256.0 || maxY - minY > 256.0 || maxZ - minZ > 256.0) {
            ctx.getSource().sendFailure(Component.literal("Box dimensions must not exceed 256 blocks per axis."));
            return 0;
        }
        AABB box = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
        ChronoFieldManager manager = ChronoFieldManager.get(level);
        ChronoField field = manager.createBoxField(id, box, mode, scale, true);
        if (ctx.getSource().getPlayer() != null) {
            field.addExemptPlayer(ctx.getSource().getPlayer().getUUID());
            manager.markDirtyAndSync(field);
        }
        ctx.getSource().sendSuccess(() -> Component.literal(
                "Created box ChronoField '" + field.getId() + "' [" + field.getMode().getSerializedName()
                        + " @ " + String.format(java.util.Locale.ROOT, "%.2fx", field.getConfiguredTimeScale()) + "]"), true);
        return 1;
    }

    private static int createSphere(CommandContext<CommandSourceStack> ctx, double scale) {
        ServerLevel level = ctx.getSource().getLevel();
        String id = StringArgument.getString(ctx, "id");
        Vec3 center = Vec3Argument.getVec3(ctx, "center");
        double radius = DoubleArgument.getDouble(ctx, "radius");
        TimeMode mode = TimeMode.byName(StringArgument.getString(ctx, "mode"));
        if (mode == TimeMode.REWIND || mode == TimeMode.ANOMALY) {
            mode = TimeMode.DILATION;
            scale = 1.0;
        }

        ChronoFieldManager manager = ChronoFieldManager.get(level);
        ChronoField field = manager.createSphereField(id, center, radius, mode, scale, true);
        if (ctx.getSource().getPlayer() != null) {
            field.addExemptPlayer(ctx.getSource().getPlayer().getUUID());
            manager.markDirtyAndSync(field);
        }
        ctx.getSource().sendSuccess(() -> Component.literal(
                "Created sphere ChronoField '" + field.getId() + "' r=" + radius + " [" + field.getMode().getSerializedName()
                        + " @ " + String.format(java.util.Locale.ROOT, "%.2fx", field.getConfiguredTimeScale()) + "]"), true);
        return 1;
    }

    private static int removeField(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        String id = StringArgument.getString(ctx, "id");
        ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
        if (mgr == null || !mgr.removeField(id)) {
            throw ERR_FIELD_NOT_FOUND.create();
        }
        ctx.getSource().sendSuccess(() -> Component.literal("Removed ChronoField '" + id + "'."), true);
        return 1;
    }

    private static int listFields(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(level);
        Collection<ChronoField> fields = mgr != null ? mgr.getAllFields() : List.of();
        if (fields.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.literal("No active ChronoFields in this dimension."), false);
            return 0;
        }
        ctx.getSource().sendSuccess(() -> Component.literal("ChronoFields (" + fields.size() + "):"), false);
        for (ChronoField f : fields) {
            ctx.getSource().sendSuccess(() -> Component.literal(
                    " - " + f.getId()
                            + " | " + f.getShape().getSerializedName()
                            + " | " + f.getMode().getSerializedName()
                            + " (" + String.format(java.util.Locale.ROOT, "%.2fx", f.getEffectiveTimeScale()) + ")"
                            + (f.isOverloaded() ? " [OVERLOADED]" : "")
                            + (f.isPausedUnloadedChunk() ? " [PAUSED:UNLOADED]" : "")
            ), false);
        }
        return fields.size();
    }

    private static int fieldInfo(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoFieldManager mgr = ChronoFieldManager.get(level);
        ChronoField f = requireField(ctx, "id");
        int followers = mgr.countLinkedFollowers(f.getId());
        ctx.getSource().sendSuccess(() -> Component.literal(
                "ChronoField '" + f.getId() + "':\n"
                        + "  Shape: " + f.getShape().getSerializedName() + " | Center: " + String.format(java.util.Locale.ROOT, "(%.1f, %.1f, %.1f)", f.getCenter().x, f.getCenter().y, f.getCenter().z) + " | Radius: " + String.format(java.util.Locale.ROOT, "%.1f", f.getRadius()) + " | Border: " + f.getVisibility().getSerializedName() + "\n"
                        + "  Mode: " + f.getMode().getSerializedName() + " | Scale: " + String.format(java.util.Locale.ROOT, "%.2fx", f.getEffectiveTimeScale()) + " (acc=" + String.format(java.util.Locale.ROOT, "%.2f", f.getTickAccumulator()) + ")\n"
                        + "  Exempt: " + f.getExemptionMode().getSerializedName() + " (" + f.getExemptPlayers().size() + " listed) | Filter: " + f.getFilterMode().getSerializedName() + " (" + f.getFilteredEntityTypes().size() + " mobs)\n"
                        + "  Causality Buffer: " + f.getCausalityRecorder().recordedTickCount() + "/" + f.getMaxRewindTicks() + " ticks (" + (f.getCausalityRecorder().estimatedBytes() / 1024) + " KB) | Auto-Rewind: " + (f.isAutoRewindOnExplosion() ? "ON" : "OFF") + "\n"
                        + "  Loop State: " + f.getLoopRecorder().getState() + " (" + f.getLoopRecorder().getCursorTick() + "/" + f.getLoopRecorder().getDurationTicks() + "t, echoes " + f.getLoopRecorder().getRecordedLayerCount() + "/" + f.getLoopRecorder().getMaxLayers() + ")\n"
                        + "  Chain: " + (f.getLinkedRedstoneFieldId() != null ? "follows '" + f.getLinkedRedstoneFieldId() + "'" : "independent") + (followers > 0 ? " | master of " + followers + " field(s)" : "") + "\n"
                        + "  TPS Budget: " + String.format(java.util.Locale.ROOT, "%.3f ms/t", f.getLastTickMs()) + (f.isOverloaded() ? " [OVERLOADED]" : " [OK]")
        ), false);
        return 1;
    }

    private static int setModeDilation(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoFieldManager mgr = ChronoFieldManager.get(level);
        ChronoField f = requireField(ctx, "id");
        double scale = DoubleArgument.getDouble(ctx, "scale");
        if (f.getMode() == TimeMode.REWIND) {
            f.getCausalityRecorder().releaseRewoundEntities(level);
        }
        f.getLoopRecorder().stop(level);
        f.setMode(TimeMode.DILATION);
        f.setConfiguredTimeScale(scale);
        mgr.markDirtyAndSync(f);
        mgr.propagateChainModeAndStatus(f);
        ctx.getSource().sendSuccess(() -> Component.literal("Set '" + f.getId() + "' to Dilation " + String.format(java.util.Locale.ROOT, "%.2fx", f.getConfiguredTimeScale())), true);
        return 1;
    }

    private static int setModeKinetic(CommandContext<CommandSourceStack> ctx, double maxScale) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoFieldManager mgr = ChronoFieldManager.get(level);
        ChronoField f = requireField(ctx, "id");
        if (f.getMode() == TimeMode.REWIND) {
            f.getCausalityRecorder().releaseRewoundEntities(level);
        }
        f.getLoopRecorder().stop(level);
        f.setMode(TimeMode.KINETIC);
        f.setConfiguredTimeScale(maxScale);
        mgr.markDirtyAndSync(f);
        mgr.propagateChainModeAndStatus(f);
        ctx.getSource().sendSuccess(() -> Component.literal("Set '" + f.getId() + "' to Kinetic (0.05x .. " + String.format(java.util.Locale.ROOT, "%.2fx", f.getConfiguredTimeScale()) + ")."), true);
        return 1;
    }

    private static int setModeStasis(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoFieldManager mgr = ChronoFieldManager.get(level);
        ChronoField f = requireField(ctx, "id");
        if (f.getMode() == TimeMode.REWIND) {
            f.getCausalityRecorder().releaseRewoundEntities(level);
        }
        f.getLoopRecorder().stop(level);
        f.setMode(TimeMode.STASIS);
        mgr.markDirtyAndSync(f);
        mgr.propagateChainModeAndStatus(f);
        ctx.getSource().sendSuccess(() -> Component.literal("Set '" + f.getId() + "' to Stasis (0.0x)."), true);
        return 1;
    }

    private static int setModePulse(CommandContext<CommandSourceStack> ctx, int intervalTicks) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoFieldManager mgr = ChronoFieldManager.get(level);
        ChronoField f = requireField(ctx, "id");
        double scaleA = DoubleArgument.getDouble(ctx, "scaleA");
        double scaleB = DoubleArgument.getDouble(ctx, "scaleB");
        if (f.getMode() == TimeMode.REWIND) {
            f.getCausalityRecorder().releaseRewoundEntities(level);
        }
        f.getLoopRecorder().stop(level);
        f.setMode(TimeMode.PULSE);
        f.setPulseScaleA(scaleA);
        f.setPulseScaleB(scaleB);
        f.setPulseIntervalTicks(intervalTicks);
        f.updatePulsePhase(level.getGameTime());
        f.syncPulseEffectiveScaleImmediate();
        mgr.markDirtyAndSync(f);
        mgr.propagateChainModeAndStatus(f);
        ctx.getSource().sendSuccess(() -> Component.literal(
                "Set '" + f.getId() + "' to Pulse (" + scaleA + "x <-> " + scaleB + "x every " + f.getPulseIntervalTicks() + "t)."), true);
        return 1;
    }

    private static int setModeRewind(CommandContext<CommandSourceStack> ctx, double speed) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoFieldManager mgr = ChronoFieldManager.get(level);
        ChronoField f = requireField(ctx, "id");
        int ticks = parseDurationTicks(StringArgument.getString(ctx, "duration"));
        int buffered = f.getCausalityRecorder().recordedTickCount();
        if (buffered <= 0) {
            throw ERR_REWIND_EMPTY.create();
        }
        f.getLoopRecorder().stop(level);
        f.setActive(true);
        f.startRewind(ticks, speed);
        mgr.markDirtyAndSync(f);
        int chainCount = mgr.propagateChainRewind(f, ticks, speed);
        int finalBuffered = f.getCausalityRecorder().recordedTickCount();
        ctx.getSource().sendSuccess(() -> Component.literal(
                "Started Rewind on '" + f.getId() + "' for " + ticks + " ticks @ " + String.format(java.util.Locale.ROOT, "%.2fx", speed)
                        + " (" + finalBuffered + "t buffered" + (chainCount > 0 ? ", +" + chainCount + " chained" : "") + ")"), true);
        return 1;
    }

    private static int modifyExempt(CommandContext<CommandSourceStack> ctx, boolean add) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoField f = requireField(ctx, "id");
        Collection<ServerPlayer> players = EntityArgument.getPlayers(ctx, "targets");
        int changed = 0;
        for (ServerPlayer p : players) {
            if (add ? f.addExemptPlayer(p.getUUID()) : f.removeExemptPlayer(p.getUUID())) {
                changed++;
            }
        }
        ChronoFieldManager.get(level).markDirtyAndSync(f);
        int finalChanged = changed;
        ctx.getSource().sendSuccess(() -> Component.literal((add ? "Added " : "Removed ") + finalChanged + " exempt player(s) on '" + f.getId() + "'."), true);
        return changed;
    }

    private static int setExemptMode(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoField f = requireField(ctx, "id");
        ExemptionMode mode = ExemptionMode.byName(StringArgument.getString(ctx, "exemptionMode"));
        f.setExemptionMode(mode);
        ChronoFieldManager.get(level).markDirtyAndSync(f);
        ctx.getSource().sendSuccess(() -> Component.literal("Set exemption mode on '" + f.getId() + "' to " + mode.getSerializedName()), true);
        return 1;
    }

    private static int loopRecord(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoField f = requireField(ctx, "id");
        int ticks = parseDurationTicks(StringArgument.getString(ctx, "duration"));
        if (f.getMode() == TimeMode.REWIND) {
            f.getCausalityRecorder().releaseRewoundEntities(level);
        }
        f.setMode(TimeMode.LOOP);
        f.getLoopRecorder().startRecording(level, f, ticks);
        ChronoFieldManager.get(level).markDirtyAndSync(f);
        ctx.getSource().sendSuccess(() -> Component.literal("Recording Chrono-Echo Loop on '" + f.getId() + "' for " + ticks + " ticks..."), true);
        return 1;
    }

    private static int loopPlay(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoField f = requireField(ctx, "id");
        if (f.getMode() == TimeMode.REWIND) {
            f.getCausalityRecorder().releaseRewoundEntities(level);
        }
        f.setMode(TimeMode.LOOP);
        f.getLoopRecorder().startPlayback(level, f);
        ChronoFieldManager.get(level).markDirtyAndSync(f);
        ctx.getSource().sendSuccess(() -> Component.literal("Started Chrono-Echo Loop playback on '" + f.getId() + "'."), true);
        return 1;
    }

    private static int loopStop(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoField f = requireField(ctx, "id");
        f.getLoopRecorder().stop(level);
        ChronoFieldManager.get(level).markDirtyAndSync(f);
        ctx.getSource().sendSuccess(() -> Component.literal("Stopped Loop on '" + f.getId() + "'."), true);
        return 1;
    }

    private static int linkFields(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoFieldManager mgr = ChronoFieldManager.get(level);
        ChronoField target = requireField(ctx, "targetId");
        ChronoField source = requireField(ctx, "sourceId");
        if (target.getId().equals(source.getId())) {
            throw new SimpleCommandExceptionType(Component.literal("Cannot link a ChronoField to itself.")).create();
        }
        target.setLinkedRedstoneFieldId(source.getId());
        mgr.markDirtyAndSync(target);
        mgr.broadcastFieldSync(source);
        ctx.getSource().sendSuccess(() -> Component.literal("Linked '" + target.getId() + "' into synchronized chain of '" + source.getId() + "'."), true);
        return 1;
    }

    private static int unlinkField(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoFieldManager mgr = ChronoFieldManager.get(level);
        ChronoField target = requireField(ctx, "targetId");
        String oldSource = target.getLinkedRedstoneFieldId();
        target.setLinkedRedstoneFieldId(null);
        target.setRedstoneOverridePower(-1);
        mgr.markDirtyAndSync(target);
        if (oldSource != null) {
            ChronoField src = mgr.getField(oldSource);
            if (src != null) mgr.broadcastFieldSync(src);
        }
        ctx.getSource().sendSuccess(() -> Component.literal("Unlinked '" + target.getId() + "'."), true);
        return 1;
    }

    private static int setVisibility(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoField f = requireField(ctx, "id");
        FieldVisibility vis = FieldVisibility.byName(StringArgument.getString(ctx, "visibility"));
        f.setVisibility(vis);
        ChronoFieldManager.get(level).markDirtyAndSync(f);
        ctx.getSource().sendSuccess(() -> Component.literal("Set border visibility on '" + f.getId() + "' to " + vis.getSerializedName() + "."), true);
        return 1;
    }

    private static int setFilterMode(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoField f = requireField(ctx, "id");
        TargetFilterMode mode = TargetFilterMode.byName(StringArgument.getString(ctx, "filterMode"));
        f.setFilterMode(mode);
        ChronoFieldManager.get(level).markDirtyAndSync(f);
        ctx.getSource().sendSuccess(() -> Component.literal(
                "Set target filter mode on '" + f.getId() + "' to " + mode.getSerializedName()
                        + " (" + f.getFilteredEntityTypes().size() + " listed)."), true);
        return 1;
    }

    private static int modifyFilterEntity(CommandContext<CommandSourceStack> ctx, boolean add) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoField f = requireField(ctx, "id");
        Identifier entityId = IdentifierArgument.getId(ctx, "entityType");
        if (!BuiltInRegistries.ENTITY_TYPE.containsKey(entityId)) {
            throw new SimpleCommandExceptionType(Component.literal("Unknown entity type: " + entityId)).create();
        }
        boolean changed = add ? f.addFilteredEntityType(entityId) : f.removeFilteredEntityType(entityId);
        ChronoFieldManager.get(level).markDirtyAndSync(f);
        ctx.getSource().sendSuccess(() -> Component.literal(
                (changed ? (add ? "Added " : "Removed ") : (add ? "Already listed / limit reached: " : "Not listed: "))
                        + entityId + " on '" + f.getId() + "' (" + f.getFilterMode().getSerializedName()
                        + ", " + f.getFilteredEntityTypes().size() + " listed)."), true);
        return changed ? 1 : 0;
    }

    private static int clearFilterEntities(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerLevel level = ctx.getSource().getLevel();
        ChronoField f = requireField(ctx, "id");
        f.clearFilteredEntityTypes();
        ChronoFieldManager.get(level).markDirtyAndSync(f);
        ctx.getSource().sendSuccess(() -> Component.literal(
                "Cleared filtered entity list on '" + f.getId() + "'."), true);
        return 1;
    }

    private static int setOverlapRule(CommandContext<CommandSourceStack> ctx) {
        OverlapRule rule = OverlapRule.byName(StringArgument.getString(ctx, "rule"));
        ChronoFieldConfig.get().setOverlapRule(rule);
        ctx.getSource().sendSuccess(() -> Component.literal("Global ChronoField overlap rule set to: " + rule.getSerializedName()), true);
        return 1;
    }

    private static int setCausalityMode(CommandContext<CommandSourceStack> ctx) {
        CausalityMode mode = CausalityMode.byName(StringArgument.getString(ctx, "mode"));
        ChronoFieldConfig.get().setCausalityMode(mode);
        ctx.getSource().sendSuccess(() -> Component.literal("Global ChronoField causality anti-dupe mode set to: " + mode.getSerializedName()), true);
        return 1;
    }

    private static ChronoField requireField(CommandContext<CommandSourceStack> ctx, String arg) throws CommandSyntaxException {
        String id = StringArgument.getString(ctx, arg);
        ChronoFieldManager mgr = ChronoFieldManager.getIfPresent(ctx.getSource().getLevel());
        ChronoField f = mgr != null ? mgr.getField(id) : null;
        if (f == null) throw ERR_FIELD_NOT_FOUND.create();
        return f;
    }

    public static int parseDurationTicks(String raw) throws CommandSyntaxException {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        try {
            int ticks;
            if (s.endsWith("t")) {
                ticks = Integer.parseInt(s.substring(0, s.length() - 1));
            } else if (s.endsWith("s")) {
                double seconds = Double.parseDouble(s.substring(0, s.length() - 1));
                if (!Double.isFinite(seconds) || seconds <= 0.0 || seconds > 36000.0) {
                    throw ERR_INVALID_DURATION.create();
                }
                ticks = Math.max(1, (int) Math.round(seconds * 20.0));
            } else {
                ticks = Integer.parseInt(s);
            }
            if (ticks <= 0 || ticks > 720000) {
                throw ERR_INVALID_DURATION.create();
            }
            return ticks;
        } catch (NumberFormatException e) {
            throw ERR_INVALID_DURATION.create();
        }
    }
}
