package com.havalh6.viewer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

import org.junit.Test;

/** CloudPrune: which trips go when the account is full and the driver chose APAGAR ANTIGAS. */
public class CloudPruneTest {
    private static final long MB = 1L << 20;

    private static CloudStore.Item f(String id, String name, long mb) {
        return new CloudStore.Item(id, name, mb * MB);
    }

    private static final List<CloudStore.Item> FOLDER = Arrays.asList(
            f("c", "viagem-20261203-1000.mp4", 100),
            f("a1", "viagem-20261201-0800.mp4", 300),
            f("b", "viagem-20261202-0900.mp4", 400),
            f("a2", "viagem-20261201-0800-2.mp4", 200),
            f("x", "Impulse Viagens.html", 900),
            f("y", "viagem-sem-data.mp4", 900));

    @Test
    public void theOldestTripGoesWholeAndNoMore() {
        CloudPrune.Plan p = CloudPrune.plan(FOLDER, Collections.emptySet(), 450 * MB);
        assertEquals(Arrays.asList("a1", "a2"), p.ids);
        assertEquals(Arrays.asList("viagem-20261201-0800"), p.trips);
        assertEquals(500 * MB, p.bytes);
    }

    @Test
    public void moreRoomTakesTheNextOldest() {
        CloudPrune.Plan p = CloudPrune.plan(FOLDER, Collections.emptySet(), 600 * MB);
        assertEquals(Arrays.asList("viagem-20261201-0800", "viagem-20261202-0900"), p.trips);
        assertEquals(900 * MB, p.bytes);
    }

    @Test
    public void starredTripsAndOtherFilesStay() {
        CloudPrune.Plan p = CloudPrune.plan(FOLDER, new HashSet<>(Arrays.asList("viagem-20261201-0800")), 450 * MB);
        assertEquals(Arrays.asList("b", "c"), p.ids);
        assertTrue(!p.ids.contains("x") && !p.ids.contains("y"));
    }

    @Test
    public void nothingGoesWhenItCannotMakeRoom() {
        assertTrue(CloudPrune.plan(FOLDER, Collections.emptySet(), 2_000 * MB).ids.isEmpty());
        assertTrue("it fits already", CloudPrune.plan(FOLDER, Collections.emptySet(), 0).ids.isEmpty());
    }

    @Test
    public void dropboxsRenamedCopyIsPartOfItsTrip() {
        assertEquals("viagem-20261201-0800", CloudPrune.tripOf("viagem-20261201-0800 (1).mp4"));
        assertEquals("viagem-20261201-0800", CloudPrune.tripOf("viagem-20261201-0800-3.mp4"));
        assertEquals(null, CloudPrune.tripOf("viagem-20261201.mp4"));
        assertEquals(null, CloudPrune.tripOf(null));
    }

    @Test
    public void aTripInTheCarHasTheKeyOfItsFiles() {
        long start = 1_796_000_000_000L;
        assertEquals(CloudPrune.key(start), CloudPrune.tripOf(TripExport.videoName(start, 1)));
        assertEquals(CloudPrune.key(start), CloudPrune.tripOf(TripExport.videoName(start, 2)));
    }

    @Test
    public void theNeedIsTheTripAndAMarginPastWhatIsFree() {
        long gb = 1024 * MB;
        assertEquals(gb + CloudPrune.MARGIN - gb / 2, CloudPrune.need(gb, 14 * gb + gb / 2, 15 * gb));
        assertEquals("fits", 0, CloudPrune.need(gb, gb, 15 * gb));
        assertEquals("no size known", -1, CloudPrune.need(gb, gb, 0));
    }

    // ── the driver's own limits: days and GB ──

    private static final java.util.Set<String> NONE = Collections.emptySet();
    private static final long NOW = CloudPrune.timeOf("viagem-20261203-1200");
    private static final String NEW = "viagem-20261203-1100";

    @Test
    public void tripsPastTheDaysGoWhole() {
        CloudPrune.Plan p = CloudPrune.past(FOLDER, NONE, 1, 0, 0, null, NOW);
        assertEquals(Arrays.asList("a1", "a2", "b"), p.ids);
        assertTrue("Sem limite", CloudPrune.past(FOLDER, NONE, 0, 0, 0, null, NOW).ids.isEmpty());
    }

    @Test
    public void overTheSizeTheOldestGoUntilItFits() {
        assertEquals(Arrays.asList("a1", "a2"), CloudPrune.past(FOLDER, NONE, 0, 512 * MB, 0, null, NOW).ids);
        assertTrue("exactly the limit", CloudPrune.past(FOLDER, NONE, 0, 1000 * MB, 0, null, NOW).ids.isEmpty());
    }

    @Test
    public void theTripAboutToGoCountsToo() {
        CloudPrune.Plan p = CloudPrune.past(FOLDER, NONE, 0, 1024 * MB, 100 * MB, NEW, NOW);
        assertTrue(p.fits);
        assertEquals(Arrays.asList("a1", "a2"), p.ids);
    }

    @Test
    public void anOldTripSentLateNeverPushesANewerOneOut() {
        CloudPrune.Plan p = CloudPrune.past(FOLDER, NONE, 0, 1024 * MB, 100 * MB, "viagem-20261130-0900", NOW);
        assertFalse(p.fits);
        assertTrue(p.ids.isEmpty());
        // Deleting the older ones would still not be enough: they stay.
        p = CloudPrune.past(FOLDER, NONE, 0, 512 * MB, 300 * MB, "viagem-20261201-2000", NOW);
        assertFalse(p.fits);
        assertTrue(p.ids.isEmpty());
    }

    @Test
    public void starredTripsNeitherGoNorCount() {
        java.util.Set<String> star = new HashSet<>(Arrays.asList("viagem-20261201-0800"));
        assertTrue(CloudPrune.past(FOLDER, star, 0, 512 * MB, 0, null, NOW).ids.isEmpty());
        assertEquals(Arrays.asList("b"), CloudPrune.past(FOLDER, star, 1, 0, 0, null, NOW).ids);
    }

    @Test
    public void partsAlreadySentAreNotCountedTwice() {
        // The trip of 500 MB with its first part there: 400 + 100 + 500.
        assertTrue(CloudPrune.fits(FOLDER, NONE, 1000 * MB, 500 * MB, "viagem-20261201-0800"));
        assertTrue(CloudPrune.past(FOLDER, NONE, 0, 1000 * MB, 500 * MB, "viagem-20261201-0800", NOW).ids.isEmpty());
    }

    @Test
    public void withPararTheQueueWaitsForRoom() {
        assertFalse(CloudPrune.fits(FOLDER, NONE, 1024 * MB, 100 * MB, NEW));
        assertTrue(CloudPrune.fits(FOLDER, NONE, 2048 * MB, 100 * MB, NEW));
        assertTrue("Sem limite", CloudPrune.fits(FOLDER, NONE, 0, 100 * MB, NEW));
    }

    @Test
    public void aNameWithNoRealDateIsNeverOld() {
        assertEquals(-1, CloudPrune.timeOf("viagem-"));
        assertEquals(-1, CloudPrune.timeOf(null));
    }
}
