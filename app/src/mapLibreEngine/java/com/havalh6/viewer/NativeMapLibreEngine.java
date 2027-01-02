package com.havalh6.viewer;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import org.maplibre.android.MapLibre;
import org.maplibre.android.camera.CameraPosition;
import org.maplibre.android.camera.CameraUpdateFactory;
import org.maplibre.android.geometry.LatLng;
import org.maplibre.android.maps.MapLibreMap;
import org.maplibre.android.maps.MapLibreMapOptions;
import org.maplibre.android.maps.MapView;

/** Optional, non-interactive idle map. The owner supplies fixes on the main thread. */
@androidx.annotation.Keep // The standalone build checks the engine before MAPA binds its factory.
final class NativeMapLibreEngine extends FrameLayout implements NativeMapEngine {
    private final float[] distance = new float[1];
    private final ImageView marker;
    private final GradientDrawable dot = new GradientDrawable();
    private MapView surface;
    private MapLibreMap map;
    private double latitude = Double.NaN;
    private double longitude;
    private float bearing = Float.NaN;
    private boolean active = true;
    private boolean running;
    private boolean styleRequested;
    private boolean released;

    NativeMapLibreEngine(Context context) {
        super(context);
        setBackgroundColor(0xff0d1117);
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(0xff2563eb);
        dot.setStroke(dp(3), 0xffffffff);
        dot.setSize(dp(20), dp(20));
        marker = new ImageView(context);
        marker.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        addView(marker, new LayoutParams(dp(42), dp(42), Gravity.CENTER));

        // The card handles taps, so credit must be readable without opening a dialog.
        TextView credit = new TextView(context);
        credit.setText(R.string.map_engine_credit);
        credit.setTextColor(0xffc7d3df);
        credit.setTextSize(10);
        credit.setTypeface(NativeFonts.regular());
        credit.setBackgroundColor(0xbb0d1117);
        credit.setPadding(dp(6), dp(2), dp(14), dp(4));
        addView(credit, new LayoutParams(-2, -2, Gravity.END | Gravity.BOTTOM));
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override public View view() { return this; }

    @Override public boolean dispatchTouchEvent(MotionEvent event) { return false; }

    @Override public void setPosition(double lat, double lon, float degrees) {
        if (released || !(Math.abs(lat) <= TripMapMath.MAX_LAT && Math.abs(lon) <= 180)) return;
        boolean first = Double.isNaN(latitude);
        boolean directed = Float.isFinite(degrees);
        boolean changeMarker = first || directed != Float.isFinite(bearing);
        if (!first) {
            Location.distanceBetween(latitude, longitude, lat, lon, distance);
            // Compare against the last accepted fix so small movements accumulate.
            if (!changeMarker && distance[0] < 2) return;
        }
        latitude = lat;
        longitude = lon;
        bearing = directed ? degrees : Float.NaN;
        if (changeMarker) {
            if (directed) marker.setImageResource(R.drawable.map_engine_position);
            else marker.setImageDrawable(dot);
        }
        if (!running) sync();
        else if (map != null) center(distance[0] < 200);
    }

    @Override public void setActive(boolean on) {
        if (released || active == on) return;
        active = on;
        setVisibility(on ? VISIBLE : INVISIBLE);
        sync();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        sync();
    }

    @Override protected void onDetachedFromWindow() {
        stop();
        super.onDetachedFromWindow();
    }

    private void sync() {
        if (released || !active || !isAttachedToWindow() || Double.isNaN(latitude)) {
            stop();
            return;
        }
        if (running) return;
        if (surface == null) {
            MapLibre.getInstance(getContext());
            surface = new MapView(getContext(), MapLibreMapOptions.createFromAttributes(getContext())
                    .textureMode(true).foregroundLoadColor(0xff0d1117).camera(camera())
                    .compassEnabled(false).attributionEnabled(false).logoEnabled(false));
            surface.onCreate(null);
            addView(surface, 0, new LayoutParams(-1, -1));
            surface.getMapAsync(ready -> {
                if (released) return;
                map = ready;
                map.setPrefetchZoomDelta(0);
                map.getUiSettings().setAllGesturesEnabled(false);
                if (running) center(false);
            });
        }
        surface.onStart();
        surface.onResume();
        running = true;
        if (map != null) center(false);
    }

    private CameraPosition camera() {
        return new CameraPosition.Builder().target(new LatLng(latitude, longitude))
                .zoom(16.3).tilt(52).bearing(Float.isFinite(bearing) ? bearing : 0).build();
    }

    private void center(boolean animate) {
        assert running && !released && map != null;
        if (animate) map.easeCamera(CameraUpdateFactory.newCameraPosition(camera()), 600, false);
        else map.moveCamera(CameraUpdateFactory.newCameraPosition(camera()));
        if (!styleRequested) {
            styleRequested = true;
            map.setStyle("asset://impulse-night.json");
        }
    }

    private void stop() {
        if (!running) return;
        running = false;
        if (map != null) map.cancelTransitions();
        surface.onPause();
        surface.onStop();
    }

    @Override public void release() {
        if (released) return;
        released = true;
        stop();
        if (surface != null) surface.onDestroy();
        removeAllViews();
        surface = null;
        map = null;
    }
}
