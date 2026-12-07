package com.havalh6.viewer;

/**
 * Says whether the car is driving in the city or on the road, from the speed
 * pattern alone: the car publishes no road type or speed limit. A plain speed
 * threshold would read a fast avenue as a highway, so road needs a sustained
 * speed with no recent stop, and leaving it needs a sustained slowdown or a stop.
 * See docs/features/city-and-road-consumption.md.
 */
final class RoadClassifier {
    // Tunables. All provisional until measured on real drives.
    static final double ROAD_ENTER_KMH = 70;
    static final long ROAD_ENTER_MS = 30_000L;
    static final long ROAD_NO_STOP_MS = 60_000L;
    static final double ROAD_EXIT_KMH = 55;
    static final long ROAD_EXIT_MS = 20_000L;

    private boolean road;
    private long fastMs;
    private long slowMs;
    private long sinceStopMs;

    /** Forgets the pattern: a new trip, or a restart, begins in the city. */
    void reset() {
        road = false;
        fastMs = 0;
        slowMs = 0;
        sinceStopMs = 0;
    }

    /** Advances by {@code dtMs} driven at {@code kmh}; true when that stretch is road. */
    boolean advance(double kmh, long dtMs) {
        if (kmh < TripEngine.MOVING_KMH) {
            reset();
            return false;
        }
        sinceStopMs += dtMs;
        fastMs = kmh >= ROAD_ENTER_KMH ? fastMs + dtMs : 0;
        slowMs = kmh < ROAD_EXIT_KMH ? slowMs + dtMs : 0;
        if (!road && fastMs >= ROAD_ENTER_MS && sinceStopMs >= ROAD_NO_STOP_MS) road = true;
        else if (road && slowMs >= ROAD_EXIT_MS) road = false;
        return road;
    }
}
