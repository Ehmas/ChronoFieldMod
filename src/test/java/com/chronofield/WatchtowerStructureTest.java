package com.chronofield;

import com.chronofield.core.ChronoField;
import com.chronofield.core.TimeMode;
import com.chronofield.feature.TemporalRiftSpawner;
import com.chronofield.worldgen.WatchtowerStructure;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class WatchtowerStructureTest {

    @Test
    void structurePoweredFieldCostsNoFluxBuildsNoStressAndPersists() {
        ChronoField field = ChronoField.createSphere("anchor_0_70_0", 1L, new Vec3(0.5, 70.5, 0.5), 12.0, TimeMode.STASIS, 0.0);
        field.setCreativeMode(false);
        field.setStructurePowered(true);

        assertTrue(field.isStructurePowered());
        assertEquals(0.0, field.computeFluxCostPerTick(), 1e-9, "Structure-powered Stasis must not consume flux");

        for (int i = 0; i < 400; i++) {
            field.advanceTickAccumulator();
        }
        assertEquals(0.0, field.getTemporalStress(), 1e-9, "Structure-powered Stasis must not accumulate stress");
        assertEquals(0.0, TemporalRiftSpawner.riftChance(field), 1e-9, "Untouched structure tower must not open Rifts or attract Chronophages");

        CompoundTag saved = field.saveToTag();
        ChronoField loaded = ChronoField.loadFromTag(saved);
        assertTrue(loaded.isStructurePowered(), "StructurePowered flag must survive NBT round-trip");
        assertEquals(0.0, loaded.computeFluxCostPerTick(), 1e-9);

        // Clearing structurePowered converts it into a normal survival Stasis field
        loaded.setStructurePowered(false);
        assertTrue(loaded.computeFluxCostPerTick() > 0.0, "Reconfigured anchor must resume requiring flux");
    }

    @Test
    void dryFlatFootprintRejectsWaterFluidsAndSteepCliffs() {
        // Valid flat meadow
        assertTrue(WatchtowerStructure.isDryFlatFootprint(
                new int[]{68, 67, 68, 69, 68},
                new int[]{68, 67, 68, 69, 68},
                new boolean[]{false, false, false, false, false},
                4
        ));

        // Valid gentle slope (maxY - minY == 4)
        assertTrue(WatchtowerStructure.isDryFlatFootprint(
                new int[]{66, 68, 70, 67, 69},
                new int[]{66, 68, 70, 67, 69},
                new boolean[]{false, false, false, false, false},
                4
        ));

        // Reject ocean / lake where surfaceY != oceanFloorY
        assertFalse(WatchtowerStructure.isDryFlatFootprint(
                new int[]{63, 63, 63, 63, 63},
                new int[]{63, 55, 63, 63, 63},
                new boolean[]{false, false, false, false, false},
                4
        ));

        // Reject lava / fluid block
        assertFalse(WatchtowerStructure.isDryFlatFootprint(
                new int[]{64, 64, 64, 64, 64},
                new int[]{64, 64, 64, 64, 64},
                new boolean[]{false, false, true, false, false},
                4
        ));

        // Reject steep cliff (slope 5 > 4)
        assertFalse(WatchtowerStructure.isDryFlatFootprint(
                new int[]{65, 65, 70, 66, 68},
                new int[]{65, 65, 70, 66, 68},
                new boolean[]{false, false, false, false, false},
                4
        ));

        // Reject empty input
        assertFalse(WatchtowerStructure.isDryFlatFootprint(new int[0], new int[0], new boolean[0], 4));
    }

    @Test
    void dryColumnHandlesNullSolidSentinelInMc264() {
        // Dry solid column (NoiseColumn.SOLID is null in MC 26.4 -> must NOT throw NPE!)
        NoiseColumn dry = new NoiseColumn(0, 128);
        dry.setSolid(64);
        assertNull(dry.getBlock(64), "Expected MC 26.4 NoiseColumn.SOLID sentinel to be null");
        assertTrue(WatchtowerStructure.isDryColumn(dry, 0, 128));

        // Submerged column with fluid above solid ground -> rejected
        NoiseColumn water = new NoiseColumn(0, 128);
        water.setSolid(55);
        water.setFluid(62, Blocks.WATER.defaultBlockState());
        assertFalse(WatchtowerStructure.isDryColumn(water, 0, 128));

        // Empty void column -> rejected
        NoiseColumn empty = new NoiseColumn(0, 128);
        assertFalse(WatchtowerStructure.isDryColumn(empty, 0, 128));

        // Solid block right at top ceiling (no air above inside world height) -> rejected
        NoiseColumn ceiling = new NoiseColumn(0, 128);
        ceiling.setSolid(127);
        assertFalse(WatchtowerStructure.isDryColumn(ceiling, 0, 128));
    }

    @Test
    void bundledStructureNbtsAndWorldgenResourcesExistAndAreValid() throws Exception {
        for (String name : new String[]{"watchtower_ruined.nbt", "watchtower_frozen.nbt"}) {
            String path = "/data/chronofield/structure/" + name;
            try (InputStream in = WatchtowerStructureTest.class.getResourceAsStream(path)) {
                assertNotNull(in, "Missing structure resource: " + path);
                CompoundTag root = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
                assertEquals(5136, root.getIntOr("DataVersion", -1));
                assertEquals(3, root.getListOrEmpty("size").size());
                assertFalse(root.getListOrEmpty("palette").isEmpty());
                assertFalse(root.getListOrEmpty("blocks").isEmpty());
            }
        }

        String pool = readResource("/data/chronofield/worldgen/template_pool/watchtower.json");
        assertTrue(pool.contains("\"chronofield:watchtower_ruined\"") && pool.contains("\"weight\": 9"));
        assertTrue(pool.contains("\"chronofield:watchtower_frozen\"") && pool.contains("\"weight\": 1"));

        String structure = readResource("/data/chronofield/worldgen/structure/watchtower.json");
        assertTrue(structure.contains("\"type\": \"chronofield:watchtower\""));

        String set = readResource("/data/chronofield/worldgen/structure_set/watchtower.json");
        assertTrue(set.contains("\"spacing\": 34") && set.contains("\"separation\": 16"));

        String biomes = readResource("/data/chronofield/tags/worldgen/biome/has_structure/watchtower.json");
        assertFalse(biomes.contains("ocean") || biomes.contains("river") || biomes.contains("swamp"),
                "Watchtower biome tag must exclude water biomes");

        assertTrue(readResource("/data/chronofield/loot_table/chests/watchtower_ruined.json").contains("rotten_flesh"));
        assertTrue(readResource("/data/chronofield/loot_table/chests/watchtower_frozen.json").contains("chronofield:chrono_arrow"));
    }

    private static String readResource(String path) throws Exception {
        try (InputStream in = WatchtowerStructureTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "Missing resource: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
