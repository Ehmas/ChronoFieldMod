package com.chronofield;

import com.chronofield.core.ChronoField;
import com.chronofield.core.TimeMode;
import com.chronofield.watch.PlayerTimeline;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PocketWatchAndWorkerTest {

    private static void record(PlayerTimeline timeline, int tick) {
        timeline.record(tick, 64, 0, 0, 0, 20, 20, 5, 300, 0);
    }

    @Test
    void watchNeedsAtLeastOneSecondOfHistory() {
        PlayerTimeline timeline = new PlayerTimeline();
        assertEquals(0, timeline.rewindTicks());
        for (int t = 0; t < PlayerTimeline.MIN_TICKS; t++) record(timeline, t);
        assertEquals(0, timeline.rewindTicks());
        record(timeline, PlayerTimeline.MIN_TICKS);
        assertEquals(PlayerTimeline.MIN_TICKS, timeline.rewindTicks());
    }

    @Test
    void watchGoesBackExactlyFiveSecondsAfterTheBufferWraps() {
        PlayerTimeline timeline = new PlayerTimeline();
        for (int t = 0; t <= 1000; t++) record(timeline, t);
        assertEquals(PlayerTimeline.REWIND_TICKS, timeline.rewindTicks());
        long target = timeline.totalRecorded() - 1 - timeline.rewindTicks();
        assertEquals(1000.0 - PlayerTimeline.REWIND_TICKS, timeline.x(timeline.slot(target)));
        timeline.clear();
        assertEquals(0, timeline.rewindTicks());
    }

    @Test
    void ghostWorkerSettingSurvivesSaveAndLoad() {
        ChronoField field = ChronoField.createSphere("workers", 1, new Vec3(0, 64, 0), 5.0, TimeMode.LOOP, 1.0);
        assertFalse(ChronoField.loadFromTag(field.saveToTag()).getLoopRecorder().isWorkerMode());
        field.getLoopRecorder().setWorkerMode(true, null);
        assertTrue(ChronoField.loadFromTag(field.saveToTag()).getLoopRecorder().isWorkerMode());
        assertFalse(field.getLoopRecorder().isEphemeralActive());
    }
}
