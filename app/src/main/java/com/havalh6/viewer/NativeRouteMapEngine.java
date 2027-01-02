package com.havalh6.viewer;

import android.content.Context;
import android.os.SystemClock;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The default engine: the flat {@link NativeRouteMap}, north up, centred on the car. */
final class NativeRouteMapEngine implements NativeMapEngine {
    private static final double MOVED_M = 2;
    /** Parked, the map is still given its position again: that retries the tiles that failed. */
    private static final long REPEAT_MS = 60_000L;
    private final NativeRouteMap map;
    private double lat = Double.NaN;
    private double lon = Double.NaN;
    private long drawnAt;
    private boolean active = true;

    NativeRouteMapEngine(Context context) {
        map = new NativeRouteMap(context, null, null, false);
        map.setLegendShown(false);
        map.setLive(true);
    }

    @Override public View view() { return map; }

    @Override public void setPosition(double lat, double lon, float bearing) {
        long now = SystemClock.elapsedRealtime();
        if (!active || !moved(this.lat, this.lon, lat, lon) && now - drawnAt < REPEAT_MS) return;
        this.lat = lat;
        this.lon = lon;
        drawnAt = now;
        map.setTrip(at(lat, lon), null, false);
    }

    @Override public void setActive(boolean on) {
        active = on;
        // NativeRouteMap asks for tiles only when its camera moves, so a still map downloads nothing.
        map.setVisibility(on ? View.VISIBLE : View.INVISIBLE);
    }

    @Override public void release() { active = false; }

    /** A trip of one point, which the live map centres at its closest zoom. */
    static JSONObject at(double lat, double lon) {
        try {
            return new JSONObject().put("points",
                    new JSONArray().put(new JSONArray().put(0).put(lat).put(lon)));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    static boolean moved(double fromLat, double fromLon, double lat, double lon) {
        if (Double.isNaN(fromLat) || Double.isNaN(fromLon)) return true;
        double dy = (lat - fromLat) * 111_320;
        double dx = (lon - fromLon) * 111_320 * Math.cos(Math.toRadians(lat));
        return Math.hypot(dx, dy) >= MOVED_M;
    }
}
