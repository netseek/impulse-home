package com.havalh6.viewer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RecordingAgeTest {
    private static final long DAY = 24L * 3600_000L;
    private static final long NOW = 1_797_000_000_000L;

    @Test
    public void aClipPastTheDaysGoes() {
        assertTrue(CameraRecorder.tooOld(NOW - 8 * DAY, NOW, 7));
        assertFalse(CameraRecorder.tooOld(NOW - 6 * DAY, NOW, 7));
    }

    @Test
    public void withNoLimitNoClipIsTooOld() {
        assertFalse(CameraRecorder.tooOld(NOW - 3650 * DAY, NOW, 0));
        assertFalse(CameraRecorder.tooOld(0, NOW, 0));
    }

    @Test
    public void semLimiteIsOneOfTheChoices() {
        boolean found = false;
        for (int d : CameraRecorder.DAY_CHOICES) found |= d == 0;
        assertTrue(found);
    }

    @Test
    public void fourAndEightGbAreKeptAndOldLargerLimitsStayUnlimited() {
        assertEquals(4096, CameraRecorder.savedMb(4096));
        assertEquals(8192, CameraRecorder.savedMb(8192));
        assertEquals(1024, CameraRecorder.savedMb(1024));
        // 5, 10 and 20 GB were choices once: nobody's clips go because they no longer are.
        for (int gb : new int[] {5, 10, 20}) assertEquals(0, CameraRecorder.savedMb(gb * 1024));
        assertEquals(2048, CameraRecorder.savedMb(700));
    }
}
