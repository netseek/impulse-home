package com.havalh6.viewer;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.StringReader;
import java.util.List;

public class RecordingTelemetryTest {
    private static final long START = 1_700_000_000_000L;

    private static String clip(long epoch, String... records) {
        StringBuilder b = new StringBuilder("H6TLM 1 " + epoch + " cam.mp4\n");
        for (String r : records) b.append(r).append('\n');
        return b.toString();
    }

    private static RecordingTelemetry two(String a, String b) throws Exception {
        RecordingTelemetry t = new RecordingTelemetry(120_000);
        t.addClip(new StringReader(a), 0, START, 60_000);
        t.addClip(new StringReader(b), 60_000, START + 60_000, 60_000);
        return t;
    }

    @Test
    public void recordsLandOnTheTimelineAtTheirClipsOffset() throws Exception {
        RecordingTelemetry t = two(
                clip(START, "#k spd car.basic.vehicle_speed", "0 spd 10", "1000 spd 20"),
                clip(START + 60_000, "#k spd car.basic.vehicle_speed", "0 spd 30", "500 spd 40"));
        RecordingTelemetry.Series s = t.series("spd");
        assertEquals(4, s.n);
        assertArrayEquals(new long[]{0, 1000, 60_000, 60_500}, java.util.Arrays.copyOf(s.t, s.n));
        assertEquals("20", s.at(59_999));
        assertEquals("30", s.at(60_000));
        assertNull(new RecordingTelemetry(1).series("spd"));
    }

    @Test
    public void theNextClipsSnapshotIsNotAChange() throws Exception {
        RecordingTelemetry t = two(
                clip(START, "0 gear 2"),
                clip(START + 60_000, "0 gear 2", "3000 gear 3"));
        RecordingTelemetry.Series s = t.series("gear");
        assertEquals(2, s.n);
        assertEquals(63_000, s.t[1]);
    }

    @Test
    public void headerEpochShiftsTheClipOnlyWhenClose() throws Exception {
        RecordingTelemetry t = new RecordingTelemetry(60_000);
        t.addClip(new StringReader(clip(START + 400, "0 spd 5")), 1000, START, 60_000);
        assertEquals(1400, t.series("spd").t[0]);
        RecordingTelemetry far = new RecordingTelemetry(60_000);
        far.addClip(new StringReader(clip(START + 3_600_000, "0 spd 5")), 1000, START, 60_000);
        assertEquals(1000, far.series("spd").t[0]);
    }

    @Test
    public void bigAndUnusedSeriesAreLeftOut() throws Exception {
        RecordingTelemetry t = new RecordingTelemetry(60_000);
        t.addClip(new StringReader(clip(START, "0 nav {\"v\":1}", "0 ax 0.3", "0 L.fuel_low 1", "0 soc 62")),
                0, START, 60_000);
        assertEquals(1, t.counts().size());
        assertEquals("62", t.series("soc").at(0));
    }

    @Test
    public void notTelemetryAddsNothing() throws Exception {
        RecordingTelemetry t = new RecordingTelemetry(60_000);
        t.addClip(new StringReader("garbage\n0 spd 5\n"), 0, START, 60_000);
        assertTrue(t.isEmpty());
    }

    @Test
    public void jsonKeepsNumbersAsNumbersAndQuotesTheRest() throws Exception {
        RecordingTelemetry t = new RecordingTelemetry(60_000);
        t.addClip(new StringReader(clip(START, "0 spd 12.5", "0 doors {0,0,\"1\"}", "10 spd 1e3")), 0, START, 60_000);
        assertEquals("{\"total\":60000,\"series\":{\"spd\":{\"t\":[0,10],\"v\":[12.5,1e3]},"
                + "\"doors\":{\"t\":[0],\"v\":[\"{0,0,\\\"1\\\"}\"]}}}", t.toJson());
    }

    @Test
    public void profileHoldsTheSpeedAcrossEmptySlices() throws Exception {
        RecordingTelemetry t = new RecordingTelemetry(4000);
        t.addClip(new StringReader(clip(START, "0 spd 10", "1500 spd 50", "1000 spd 20")), 0, START, 4000);
        // Slices [0,1000) [1000,2000) [2000,3000) [3000,4000): 50 arrives at 1500, 20 at 2500.
        assertArrayEquals(new float[]{10, 50, 50, 20}, t.speedProfile(4), 0f);
        assertArrayEquals(new float[]{-1, -1}, new RecordingTelemetry(10).speedProfile(2), 0f);
    }

    @Test
    public void aHardStopIsMarkedOnceAndAGentleOneNot() throws Exception {
        RecordingTelemetry t = new RecordingTelemetry(60_000);
        t.addClip(new StringReader(clip(START,
                "0 spd 60", "500 spd 50", "500 spd 38", "300 spd 30", "300 spd 20", // 40 lost in 1.6 s
                "10000 spd 40", "3000 spd 30", "3000 spd 20")), // 20 lost over 6 s
                0, START, 60_000);
        List<long[]> ev = t.events();
        assertEquals(1, ev.size());
        assertEquals(RecordingTelemetry.EVENT_BRAKE, ev.get(0)[1]);
        assertEquals(1000, ev.get(0)[0]); // 60 -> 38 within the window
    }

    @Test
    public void eachTurnSignalSwitchedOnIsMarked() throws Exception {
        RecordingTelemetry t = two(
                clip(START, "0 turnL 1", "2000 turnL 0", "8000 turnL 1", "3000 turnL 0", "0 turnR 0", "20000 turnR 1"),
                clip(START + 60_000, "0 turnR 1", "0 turnL 0"));
        List<long[]> ev = t.events();
        // The turnL already on at the start is not a new signal; turnR stays on into clip two.
        assertEquals(2, ev.size());
        assertArrayEquals(new long[]{10_000, RecordingTelemetry.EVENT_TURN_LEFT}, ev.get(0));
        assertArrayEquals(new long[]{33_000, RecordingTelemetry.EVENT_TURN_RIGHT}, ev.get(1));
    }
}
