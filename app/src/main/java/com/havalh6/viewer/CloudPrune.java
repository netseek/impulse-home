package com.havalh6.viewer;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Quando encher: APAGAR ANTIGAS" (owner, 2026-12-15): when the account refuses a trip for want of
 * room, the oldest trips we sent go, whole, until the one being sent fits. Never a starred (Salvas)
 * trip, never the one being sent, never a file that is not one of ours, and nothing at all when even
 * deleting every trip allowed would not make room. CloudCopy does the calls; this decides. Pure.
 */
final class CloudPrune {
    private CloudPrune() {}

    /** Kept free beyond the trip itself, so the next one does not refuse at once. */
    static final long MARGIN = 100L << 20;

    /** Ours (TripExport.videoName): "viagem-YYYYMMDD-HHMM", a part number, and Dropbox's " (1)" when it renamed one. */
    private static final Pattern OURS = Pattern.compile("(viagem-\\d{8}-\\d{4})(?:-\\d+)?(?: \\(\\d+\\))?\\.mp4");

    static final class Plan {
        /** The files to delete, every part of each trip. */
        final List<String> ids = new ArrayList<>();
        /** Those trips, oldest first, by {@link #key}. */
        final List<String> trips = new ArrayList<>();
        long bytes;
        /** The trip being sent is inside the size limit once {@link #ids} are gone ({@link #past}). */
        boolean fits = true;
    }

    /** The trip a file of ours belongs to ("viagem-20261208-0753"); null when the file is not ours. */
    static String tripOf(String name) {
        Matcher m = name == null ? null : OURS.matcher(name);
        return m != null && m.matches() ? m.group(1) : null;
    }

    /** The same key for a trip in the car, by its start: the name its video was sent under. */
    static String key(long tripStartMs) {
        String n = TripExport.videoName(tripStartMs, 1);
        return n.substring(0, n.length() - ".mp4".length());
    }

    /**
     * Bytes to free so {@code tripBytes} fits with {@link #MARGIN} to spare: 0 when the account says it
     * fits already, -1 when it does not say how big it is (nothing to reason on: delete nothing).
     */
    static long need(long tripBytes, long used, long total) {
        if (total <= 0) return -1;
        return Math.max(0, tripBytes + MARGIN - (total - used));
    }

    /** When the trip of a {@link #key} started, to the minute; -1 when that is not a date. */
    static long timeOf(String key) {
        try {
            return new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).parse(key.substring("viagem-".length())).getTime();
        } catch (ParseException | RuntimeException e) {
            return -1;
        }
    }

    /** Ours in the folder, by trip, oldest first (keys sort as times do), past {@code keep}. */
    private static TreeMap<String, List<CloudStore.Item>> byTrip(List<CloudStore.Item> files, Set<String> keep) {
        TreeMap<String, List<CloudStore.Item>> trips = new TreeMap<>();
        for (CloudStore.Item f : files) {
            String k = tripOf(f.name);
            if (k == null || keep.contains(k)) continue;
            List<CloudStore.Item> parts = trips.get(k);
            if (parts == null) trips.put(k, parts = new ArrayList<>());
            parts.add(f);
        }
        return trips;
    }

    private static void take(Plan p, Map.Entry<String, List<CloudStore.Item>> trip) {
        p.trips.add(trip.getKey());
        for (CloudStore.Item f : trip.getValue()) p.ids.add(f.id);
        p.bytes += bytes(trip.getValue());
    }

    private static long bytes(List<CloudStore.Item> files) {
        long sum = 0;
        for (CloudStore.Item f : files) sum += Math.max(0, f.size);
        return sum;
    }

    /**
     * The driver's own limits (owner, 2026-12-18), as in the car: what goes when our videos may be at
     * most {@code days} old and take {@code cap} bytes; 0 is no limit. Starred trips ({@code keep})
     * neither go nor count. {@code incoming} bytes are about to be sent for the trip {@code key} (null:
     * none), and only trips older than it make room for it: an old trip sent late must not push a newer
     * one out. When they cannot, {@link Plan#fits} is false and nothing goes for its sake.
     */
    static Plan past(List<CloudStore.Item> files, Set<String> keep, int days, long cap, long incoming, String key, long now) {
        TreeMap<String, List<CloudStore.Item>> trips = byTrip(files, keep);
        // Its parts sent before are already in its size.
        if (key != null) trips.remove(key);
        long used = incoming;
        for (List<CloudStore.Item> parts : trips.values()) used += bytes(parts);
        Plan old = new Plan(), all = new Plan();
        for (Map.Entry<String, List<CloudStore.Item>> t : trips.entrySet()) {
            long at = timeOf(t.getKey());
            boolean aged = at >= 0 && CameraRecorder.tooOld(at, now, days);
            boolean over = cap > 0 && used > cap && (key == null || t.getKey().compareTo(key) < 0);
            if (!aged && !over) break;
            if (aged) take(old, t);
            take(all, t);
            used -= bytes(t.getValue());
        }
        if (cap <= 0 || used <= cap) return all;
        old.fits = false;
        return old;
    }

    /** PARAR: would our videos, with this trip's {@code incoming} bytes, stay within {@code cap}? Nothing is deleted. */
    static boolean fits(List<CloudStore.Item> files, Set<String> keep, long cap, long incoming, String key) {
        if (cap <= 0) return true;
        TreeMap<String, List<CloudStore.Item>> trips = byTrip(files, keep);
        trips.remove(key);
        long used = incoming;
        for (List<CloudStore.Item> parts : trips.values()) used += bytes(parts);
        return used <= cap;
    }

    /** The oldest whole trips, past {@code keep}, that free {@code need}; empty when they cannot. */
    static Plan plan(List<CloudStore.Item> files, Set<String> keep, long need) {
        Plan p = new Plan();
        if (need <= 0) return p;
        for (Map.Entry<String, List<CloudStore.Item>> t : byTrip(files, keep).entrySet()) {
            if (p.bytes >= need) break;
            take(p, t);
        }
        return p.bytes >= need ? p : new Plan();
    }
}
