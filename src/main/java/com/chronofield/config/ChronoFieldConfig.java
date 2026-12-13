package com.chronofield.config;

import com.chronofield.ChronoFieldMod;
import com.chronofield.core.CausalityMode;
import com.chronofield.core.OverlapRule;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;

public class ChronoFieldConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static ChronoFieldConfig INSTANCE = new ChronoFieldConfig();

    public String overlapRule = OverlapRule.PRIORITY_MULTIPLICATIVE.getSerializedName();
    public String causalityMode = CausalityMode.SOFT.getSerializedName();

    // Causality ring-buffer budgets
    public int maxRingBufferTicks = 600; // 30 seconds default
    public int maxRingBufferBytes = 4 * 1024 * 1024; // 4 MiB per field

    // TPS & volume safety guards
    public double maxMsPerTickPerField = 4.0;
    public int maxAcceleratedVolumeBlocks = 4096; // 16x16x16 cap for > 1.0x in survival
    public double minTimeScale = 0.05;
    public double maxTimeScale = 4.0;
    public int maxSurvivalRadius = 16;
    // Only whoever placed an anchor (or an operator) may change its settings
    public boolean anchorOwnerOnly = true;
    public int maxCreativeRadius = 64;

    // Survival Temporal Flux economy
    public boolean requireFluxInSurvival = true;
    public double fluxCostPerTickDilation = 1.0;
    public double fluxCostPerTickStasis = 3.5;
    public double fluxCostPerTickRewind = 8.0;
    public double fluxCostPerTickLoop = 4.0;
    public double capacitorMaxFlux = 20000.0;
    public double capacitorPassiveChargePerTick = 2.0;
    public double capacitorRedstoneBonusPerPower = 0.5;
    public double capacitorFluxPerXpPoint = 25.0;

    // Phase Caliper single-entity local stasis
    public int caliperEntityStasisTicks = 100; // 5 seconds

    public static ChronoFieldConfig get() {
        return INSTANCE;
    }

    public OverlapRule getOverlapRule() {
        return OverlapRule.byName(overlapRule);
    }

    public void setOverlapRule(OverlapRule rule) {
        this.overlapRule = rule.getSerializedName();
        save();
    }

    public CausalityMode getCausalityMode() {
        return CausalityMode.byName(causalityMode);
    }

    public void setCausalityMode(CausalityMode mode) {
        this.causalityMode = mode.getSerializedName();
        save();
    }

    public static void load() {
        Path path = getConfigPath();
        if (Files.exists(path)) {
            try (Reader reader = Files.newBufferedReader(path)) {
                ChronoFieldConfig loaded = GSON.fromJson(reader, ChronoFieldConfig.class);
                if (loaded != null) {
                    INSTANCE = loaded;
                }
            } catch (Exception e) {
                ChronoFieldMod.LOGGER.warn("Failed to read chronofield.json config, using defaults", e);
            }
        }
        save();
    }

    public static void save() {
        Path path = getConfigPath();
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path)) {
                GSON.toJson(INSTANCE, writer);
            }
        } catch (IOException e) {
            ChronoFieldMod.LOGGER.warn("Failed to save chronofield.json config", e);
        }
    }

    private static Path getConfigPath() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve("chronofield.json");
        } catch (Throwable t) {
            // Fallback during unit tests outside FabricLoader
            return Path.of("build", "test-config", "chronofield.json");
        }
    }
}
