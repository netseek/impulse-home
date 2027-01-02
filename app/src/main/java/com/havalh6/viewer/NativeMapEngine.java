package com.havalh6.viewer;

import android.content.Context;
import android.view.View;

import br.com.redesurftank.havalshisuku.streams.StreamProtocol;

/**
 * What draws the MAPA card while Android Auto is not guiding. The card owns the engine: it makes
 * one when the idle map is first needed and releases it when the stream goes live or the card
 * leaves the window. All calls are on the main thread. {@link NativePanelStream#mapEngine} chooses it.
 */
interface NativeMapEngine {
    interface Factory {
        NativeMapEngine create(Context context);
    }

    /** 1.0.3's rule: with a hub that offers the map, whenever its stream is not live. Never in the demo. */
    static boolean wanted(boolean hubReady, int state, boolean demo, boolean enabled) {
        return hubReady && enabled && !demo && state != StreamProtocol.STATE_LIVE;
    }

    /** The same View for the engine's whole life. It gets no touches: a tap opens the navigation. */
    View view();

    /**
     * The car's position. {@code bearing} in degrees, NaN when unknown. Called about every two
     * seconds while the card is on screen, also when the car has not moved.
     */
    void setPosition(double lat, double lon, float bearing);

    /** False while the card is off screen or covered by a fullscreen app: no drawing, no downloads. */
    void setActive(boolean on);

    /** The last call: free everything. */
    void release();
}
