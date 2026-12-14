package com.chronofield;

import com.chronofield.block.ChronoRecorderBlockEntity;
import com.chronofield.block.TemporalSensorBlockEntity;
import com.chronofield.core.TimeMode;
import com.chronofield.item.AgingWandItem;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.AnvilBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Plain logic behind the Temporal Sensor, the Chrono Recorder's tape and the Aging Wand. */
class TimeToolsTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void sensorSignalGrowsWithTheSpeedOfTime() {
        assertEquals(15, TemporalSensorBlockEntity.signalFor(TimeMode.STASIS, 0.0));
        assertEquals(14, TemporalSensorBlockEntity.signalFor(TimeMode.REWIND, -1.0));
        assertEquals(13, TemporalSensorBlockEntity.signalFor(TimeMode.LOOP, 1.0));
        assertEquals(15, TemporalSensorBlockEntity.signalFor(TimeMode.DILATION, 0.0));
        assertEquals(1, TemporalSensorBlockEntity.signalFor(TimeMode.DILATION, 0.05));
        assertEquals(3, TemporalSensorBlockEntity.signalFor(TimeMode.DILATION, 1.0));
        assertEquals(6, TemporalSensorBlockEntity.signalFor(TimeMode.DILATION, 2.0));
        assertEquals(11, TemporalSensorBlockEntity.signalFor(TimeMode.DILATION, 4.0));
        assertEquals(11, TemporalSensorBlockEntity.signalFor(TimeMode.DILATION, 100.0));
        int last = 0;
        for (double scale = 0.05; scale <= 4.0; scale += 0.05) {
            int signal = TemporalSensorBlockEntity.signalFor(TimeMode.DILATION, scale);
            assertTrue(signal >= last, "signal fell at " + scale);
            assertTrue(signal >= 1 && signal <= 11, "Dilation must stay below Loop, Rewind and Stasis");
            last = signal;
        }
    }

    @Test
    void recorderTapeSurvivesSaving() {
        byte[] tape = new byte[ChronoRecorderBlockEntity.MAX_TICKS];
        for (int i = 0; i < tape.length; i++) tape[i] = (byte) (i * 7 % 16);
        String text = ChronoRecorderBlockEntity.encode(tape, 500);
        assertEquals(500, text.length());
        assertArrayEquals(java.util.Arrays.copyOf(tape, 500), ChronoRecorderBlockEntity.decode(text, 500));
    }

    @Test
    void recorderTapeShrugsOffEditedSaves() {
        assertArrayEquals(new byte[]{1, 0, 15}, ChronoRecorderBlockEntity.decode("1zf", 3));
        assertEquals(2, ChronoRecorderBlockEntity.decode("ab", 99).length, "length beyond the text");
        assertEquals(ChronoRecorderBlockEntity.MAX_TICKS,
                ChronoRecorderBlockEntity.decode("f".repeat(5000), 5000).length, "a tape longer than a minute");
        assertEquals(0, ChronoRecorderBlockEntity.decode("", 10).length);
    }

    @Test
    void wandTurnsBlocksBackOneStep() {
        assertEquals(Blocks.STONE_BRICKS, AgingWandItem.younger(Blocks.CRACKED_STONE_BRICKS.defaultBlockState()).getBlock());
        assertEquals(Blocks.COBBLESTONE, AgingWandItem.younger(Blocks.MOSSY_COBBLESTONE.defaultBlockState()).getBlock());
        var anvil = AgingWandItem.younger(Blocks.CHIPPED_ANVIL.defaultBlockState().setValue(AnvilBlock.FACING, Direction.WEST));
        assertEquals(Blocks.ANVIL, anvil.getBlock());
        assertEquals(Direction.WEST, anvil.getValue(AnvilBlock.FACING), "an anvil keeps its facing");
        assertEquals(Blocks.COPPER_BLOCK.weathering().unaffected(),
                AgingWandItem.younger(Blocks.COPPER_BLOCK.weathering().exposed().defaultBlockState()).getBlock());
        assertEquals(2, AgingWandItem.younger(Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 3)).getValue(CropBlock.AGE));
        assertNull(AgingWandItem.younger(Blocks.WHEAT.defaultBlockState()), "a seedling cannot get younger");
        assertNull(AgingWandItem.younger(Blocks.STONE.defaultBlockState()));
        assertNull(AgingWandItem.younger(Blocks.ANVIL.defaultBlockState()));
    }
}
