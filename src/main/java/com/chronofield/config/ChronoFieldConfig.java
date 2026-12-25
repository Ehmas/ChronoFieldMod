package com.chronofield.config;

import com.chronofield.ChronoFieldMod;
import com.chronofield.core.CausalityMode;
import com.chronofield.core.EraRegion;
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

    // Pocket Watch & Death Insurance
    public int pocketWatchCooldownTicks = 600;     // 30 seconds
    public int deathInsuranceCooldownTicks = 6000; // 5 minutes
    public int temporalBookmarkTicks = 300;        // 15 seconds

    // Hourglass: a slow-motion bubble that follows its user
    public int hourglassCooldownTicks = 900;       // 45 seconds
    public int hourglassDurationTicks = 120;       // 6 seconds
    public double hourglassRadius = 6.0;
    public double hourglassTimeScale = 0.25;

    // Return Pearl
    public int returnPearlDelayTicks = 80;         // 4 seconds away
    public int returnPearlCooldownTicks = 200;     // 10 seconds, doubled when the return is cancelled

    // Era Shifter
    public boolean enableEraShifter = true;
    public int eraShifterMaxSurvivalRadius = 8;
    public int eraShifterMaxCreativeRadius = 16;

    // Chrono Arrow
    public int chronoArrowStasisTicks = 60;        // 3 seconds

    // Recall Rod
    public int recallRodCooldownTicks = 30;        // 1.5 seconds

    // Chrono Rune
    public int chronoRuneCooldownTicks = 100;      // 5 seconds in Survival
    public double chronoRuneFluxCostStasis = 120.0;
    public double chronoRuneFluxCostDilation = 80.0;

    // Wireless Flux Relay
    public int fluxRelayRange = 24;

    // Survival-only chaotic Temporal Rifts (TimeMode.ANOMALY)
    public boolean enableTemporalRifts = true;
    public int riftCheckIntervalTicks = 1200;      // 60 seconds
    public int riftDurationTicks = 1800;           // 90 seconds
    public int maxRiftsPerDimension = 2;

    private transient OverlapRule cachedOverlapRule = OverlapRule.PRIORITY_MULTIPLICATIVE;
    private transient CausalityMode cachedCausalityMode = CausalityMode.SOFT;

    public static ChronoFieldConfig get() {
        return INSTANCE;
    }

    public OverlapRule getOverlapRule() {
        return cachedOverlapRule;
    }

    public void setOverlapRule(OverlapRule rule) {
        this.cachedOverlapRule = rule != null ? rule : OverlapRule.PRIORITY_MULTIPLICATIVE;
        this.overlapRule = this.cachedOverlapRule.getSerializedName();
        save();
    }

    public CausalityMode getCausalityMode() {
        return cachedCausalityMode;
    }

    public void setCausalityMode(CausalityMode mode) {
        this.cachedCausalityMode = mode != null ? mode : CausalityMode.SOFT;
        this.causalityMode = this.cachedCausalityMode.getSerializedName();
        save();
    }

    private void sanitize() {
        cachedOverlapRule = OverlapRule.byName(overlapRule);
        overlapRule = cachedOverlapRule.getSerializedName();
        cachedCausalityMode = CausalityMode.byName(causalityMode);
        causalityMode = cachedCausalityMode.getSerializedName();

        maxRingBufferTicks = Math.clamp(maxRingBufferTicks, 20, 3600);
        maxRingBufferBytes = Math.clamp(maxRingBufferBytes, 65536, 32 * 1024 * 1024);
        maxMsPerTickPerField = Double.isFinite(maxMsPerTickPerField) ? Math.clamp(maxMsPerTickPerField, 0.25, 50.0) : 4.0;
        maxAcceleratedVolumeBlocks = Math.max(64, maxAcceleratedVolumeBlocks);
        minTimeScale = Double.isFinite(minTimeScale) ? Math.clamp(minTimeScale, 0.01, 1.0) : 0.05;
        maxTimeScale = Double.isFinite(maxTimeScale) ? Math.clamp(maxTimeScale, Math.max(1.0, minTimeScale), 4.0) : 4.0;
        maxSurvivalRadius = Math.clamp(maxSurvivalRadius, 2, 128);
        maxCreativeRadius = Math.clamp(maxCreativeRadius, maxSurvivalRadius, 256);

        fluxCostPerTickDilation = sanitizeNonNeg(fluxCostPerTickDilation, 1.0);
        fluxCostPerTickStasis = sanitizeNonNeg(fluxCostPerTickStasis, 3.5);
        fluxCostPerTickRewind = sanitizeNonNeg(fluxCostPerTickRewind, 8.0);
        fluxCostPerTickLoop = sanitizeNonNeg(fluxCostPerTickLoop, 4.0);
        capacitorMaxFlux = Double.isFinite(capacitorMaxFlux) ? Math.max(100.0, capacitorMaxFlux) : 20000.0;
        capacitorPassiveChargePerTick = sanitizeNonNeg(capacitorPassiveChargePerTick, 2.0);
        capacitorRedstoneBonusPerPower = sanitizeNonNeg(capacitorRedstoneBonusPerPower, 0.5);
        capacitorFluxPerXpPoint = Double.isFinite(capacitorFluxPerXpPoint) && capacitorFluxPerXpPoint > 0.0 ? capacitorFluxPerXpPoint : 25.0;
        caliperEntityStasisTicks = Math.clamp(caliperEntityStasisTicks, 1, 1200);
        pocketWatchCooldownTicks = Math.clamp(pocketWatchCooldownTicks, 0, 72000);
        deathInsuranceCooldownTicks = Math.clamp(deathInsuranceCooldownTicks, 0, 72000);
        temporalBookmarkTicks = Math.clamp(temporalBookmarkTicks, 20, 1200);
        hourglassCooldownTicks = Math.clamp(hourglassCooldownTicks, 0, 72000);
        hourglassDurationTicks = Math.clamp(hourglassDurationTicks, 20, 1200);
        hourglassRadius = Double.isFinite(hourglassRadius) ? Math.clamp(hourglassRadius, 2.0, 16.0) : 6.0;
        hourglassTimeScale = Double.isFinite(hourglassTimeScale) ? Math.clamp(hourglassTimeScale, 0.05, 0.9) : 0.25;
        returnPearlDelayTicks = Math.clamp(returnPearlDelayTicks, 20, 600);
        returnPearlCooldownTicks = Math.clamp(returnPearlCooldownTicks, 0, 36000);
        eraShifterMaxSurvivalRadius = Math.clamp(eraShifterMaxSurvivalRadius, EraRegion.MIN_RADIUS, EraRegion.MAX_RADIUS);
        eraShifterMaxCreativeRadius = Math.clamp(eraShifterMaxCreativeRadius, eraShifterMaxSurvivalRadius, EraRegion.MAX_RADIUS);
        chronoArrowStasisTicks = Math.clamp(chronoArrowStasisTicks, 1, 1200);
        recallRodCooldownTicks = Math.clamp(recallRodCooldownTicks, 0, 600);
        chronoRuneCooldownTicks = Math.clamp(chronoRuneCooldownTicks, 0, 1200);
        chronoRuneFluxCostStasis = sanitizeNonNeg(chronoRuneFluxCostStasis, 120.0);
        chronoRuneFluxCostDilation = sanitizeNonNeg(chronoRuneFluxCostDilation, 80.0);
        fluxRelayRange = Math.clamp(fluxRelayRange, 4, 64);
        riftCheckIntervalTicks = Math.clamp(riftCheckIntervalTicks, 200, 72000);
        riftDurationTicks = Math.clamp(riftDurationTicks, 200, 12000);
        maxRiftsPerDimension = Math.clamp(maxRiftsPerDimension, 0, 8);
    }

    private static double sanitizeNonNeg(double value, double fallback) {
        return Double.isFinite(value) && value >= 0.0 ? value : fallback;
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
        INSTANCE.sanitize();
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
