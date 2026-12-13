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

    private static int watchTicks(PlayerTimeline timeline) {
        return timeline.rewindTicks(PlayerTimeline.REWIND_TICKS, PlayerTimeline.MIN_TICKS);
    }

    @Test
    void watchNeedsAtLeastOneSecondOfHistory() {
        PlayerTimeline timeline = new PlayerTimeline();
        assertEquals(0, watchTicks(timeline));
        for (int t = 0; t < PlayerTimeline.MIN_TICKS; t++) record(timeline, t);
        assertEquals(0, watchTicks(timeline));
        record(timeline, PlayerTimeline.MIN_TICKS);
        assertEquals(PlayerTimeline.MIN_TICKS, watchTicks(timeline));
        // Death Insurance takes whatever there is
        assertEquals(PlayerTimeline.MIN_TICKS, timeline.rewindTicks(PlayerTimeline.MAX_TICKS, 1));
    }

    @Test
    void watchGoesBackFiveSecondsAndInsuranceTenAfterTheBufferWraps() {
        PlayerTimeline timeline = new PlayerTimeline();
        for (int t = 0; t <= 1000; t++) record(timeline, t);
        assertEquals(PlayerTimeline.REWIND_TICKS, watchTicks(timeline));
        assertEquals(PlayerTimeline.MAX_TICKS, timeline.rewindTicks(PlayerTimeline.MAX_TICKS, 1));
        long oldest = timeline.totalRecorded() - 1 - PlayerTimeline.MAX_TICKS;
        assertEquals(1000.0 - PlayerTimeline.MAX_TICKS, timeline.x(timeline.slot(oldest)));
        timeline.clear();
        assertEquals(0, watchTicks(timeline));
    }

    @Test
    void historyBeforeARewindStaysUsable() {
        PlayerTimeline timeline = new PlayerTimeline();
        for (int t = 0; t <= 1000; t++) record(timeline, t);
        timeline.truncate(PlayerTimeline.REWIND_TICKS);
        assertEquals(PlayerTimeline.MAX_TICKS - PlayerTimeline.REWIND_TICKS, timeline.rewindTicks(PlayerTimeline.MAX_TICKS, 1));
        record(timeline, 5000);
        assertEquals(5000.0, timeline.x(timeline.slot(timeline.totalRecorded() - 1)));
        assertEquals(1000.0 - PlayerTimeline.REWIND_TICKS, timeline.x(timeline.slot(timeline.totalRecorded() - 2)));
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
