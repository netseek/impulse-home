package com.havalh6.viewer;

import org.junit.Test;

import br.com.redesurftank.havalshisuku.streams.StreamProtocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NativeMapEngineTest {
    @Test public void theIdleMapShowsOnlyWithAHubWhoseMapIsNotLive() {
        assertTrue(NativeMapEngine.wanted(true, StreamProtocol.STATE_UNAVAILABLE, false, true));
        assertTrue(NativeMapEngine.wanted(true, StreamProtocol.STATE_AVAILABLE, false, true));
        assertFalse(NativeMapEngine.wanted(true, StreamProtocol.STATE_LIVE, false, true));
        assertFalse("no hub", NativeMapEngine.wanted(false, StreamProtocol.STATE_UNAVAILABLE, false, true));
        assertFalse("demo", NativeMapEngine.wanted(true, StreamProtocol.STATE_UNAVAILABLE, true, true));
        assertFalse("switched off", NativeMapEngine.wanted(true, StreamProtocol.STATE_UNAVAILABLE, false, false));
    }

    @Test public void onePositionIsAMapCentredOnTheCarAtStreetZoom() {
        NativeRouteMapData data = new NativeRouteMapData(NativeRouteMapEngine.at(.01, .02));
        NativeRouteMapData.Camera camera = data.fit(520, 300, 32, true);
        assertEquals(1, data.route.size());
        assertTrue(data.marks.isEmpty());
        assertEquals(16, camera.zoom);
        assertEquals(TripMapMath.worldX(.02, 16), camera.x, .01);
        assertEquals(TripMapMath.worldY(.01, 16), camera.y, .01);
    }

    @Test public void theMapIsRedrawnOnlyAfterTwoMetres() {
        assertTrue("first fix", NativeRouteMapEngine.moved(Double.NaN, Double.NaN, .01, .02));
        assertFalse(NativeRouteMapEngine.moved(.01, .02, .01, .02));
        assertFalse(NativeRouteMapEngine.moved(.01, .02, .01001, .02));
        assertTrue(NativeRouteMapEngine.moved(.01, .02, .01002, .02));
        assertTrue(NativeRouteMapEngine.moved(.01, .02, .01, .02002));
    }
}
