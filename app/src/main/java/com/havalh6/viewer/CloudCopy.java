package com.havalh6.viewer;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Copies trips to the driver's own Google Drive or Dropbox (CloudStore): every one with video that
 * ends after the account was connected, and earlier ones when the driver sends them. No video goes
 * through a server of ours, and the video in the car stays.
 *
 * <p>Sends only in P, only when the camera is not recording, and only over the network the driver
 * allows ({@link #netMode}): any joined Wi-Fi unless it is metered (a phone's hotspot usually is),
 * one chosen Wi-Fi, or whatever there is, the car's mobile data included.
 * Anything in the way just holds the queue; an upload goes on where it stopped, after a restart too.
 *
 * <p>The refresh token and the queue stay in this app's private storage. The page gets only what it
 * shows ({@link #putState}).
 */
final class CloudCopy {
    private static final String TAG = "H6Cloud";
    private static final String FOLDER = "Impulse";
    private static final long TICK_S = 5;
    private static final long LOGIN_POLL_S = 2;
    private static final long AUTO_MS = 60_000;
    private static final long RETRY_MIN_MS = 30_000;
    private static final long RETRY_MAX_MS = 10 * 60_000;
    private static final int SENT_KEPT = 300;
    private static final long SPACE_MS = 60_000;
    /** {@link #netMode}. */
    private static final String NET_ANY = "any";
    private static final String NET_WIFI = "wifi";
    private static final String NET_ONE = "one";
    /** {@link #fullMode}: when the account is full, stop (the default) or delete the oldest trips sent. */
    private static final String FULL_STOP = "stop";
    private static final String FULL_PRUNE = "prune";
    /** In {@link #sent}: a trip whose video was deleted there to make room. Not sent again unasked. */
    static final String PRUNED = "-";
    /** Right after making room, the account may still count the old files: not a reason to delete more. */
    private static final long PRUNE_SETTLE_MS = 10 * 60_000;

    /** Days and GB: how often what is there is checked against them, with nothing to send. */
    private static final long LIMITS_MS = 6 * 3600_000L;
    /** After the driver changes a limit: time to change it back before anything is deleted for good. */
    private static final long LIMITS_SETTLE_MS = 60_000;
    /** In {@link #ended}: a trip the driver's own limits keep out of the cloud. */
    private static final String OVER = "over";

    /** The driver's own limits stop this trip: it does not go at all, or (hold) waits for room as with a full account. */
    private static final class Limited extends IOException {
        final boolean hold;

        Limited(boolean hold) {
            super(hold ? "size limit reached" : "outside the limits");
            this.hold = hold;
        }
    }

    private static CloudCopy instance;

    private final Context app;
    private final SharedPreferences prefs;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "h6-cloud");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });

    /** Guarded by this: the trips to send, in order, and the ids of those already sent. */
    private final List<CloudUpload.Job> queue = new ArrayList<>();
    private JSONObject sent = new JSONObject();
    /**
     * Guarded by this: what went to the other accounts connected before, so switching back sends nothing
     * twice and switching away can say what is there already. {hash of the account: {"p": provider,
     * "t": its sent}}; the accounts themselves are not kept.
     */
    private JSONObject others = new JSONObject();
    /** Guarded by this: {@link #elsewhere} of {@link #others}, made when they change, not every state read. */
    private JSONObject elsewhereNow = new JSONObject();
    /** How this session's trips ended, for the page: "sent", or "gone" when the video is no longer in the car. Earlier ones: {@link #sent}. */
    private JSONObject ended = new JSONObject();

    private volatile String refresh;
    /** "gdrive" or "dropbox": whose {@link #refresh} is, or who is being signed in to. */
    private volatile String provider;
    private volatile String account;
    /** Signed in with Google's short code: its client renews the access, and no other can. */
    private volatile boolean byCode;
    /** When the account was connected: trips that end after this are sent unasked. */
    private volatile long autoFrom;
    /** Which network uploads may use; {@link #netName} is the Wi-Fi of NET_ONE. */
    private volatile String netMode;
    private volatile String netName;
    /** FULL_STOP or FULL_PRUNE. */
    private volatile String fullMode;
    /** The driver's limits for our videos there, as the recorder's in the car: days and MB; 0 is Sem limite. */
    private volatile int maxDays;
    private volatile int maxMb;
    /** "full" is the size limit's, not the account's. */
    private volatile boolean fullByLimit;
    /** Nothing is sent or deleted before this (elapsedRealtime): LIMITS_SETTLE_MS after a change. */
    private volatile long limitsFrom;
    private volatile boolean limitsDue = true;
    /** The account's bytes, as last read; total 0: no limit. {@link #spaceKnown} until then. */
    private volatile long spaceUsed;
    private volatile long spaceTotal;
    private volatile boolean spaceKnown;
    /** "pick" or "login" while the driver is connecting; "" otherwise. */
    private volatile String login = "";
    /** The sign-in under way: a CloudLogin or a DriveClient.Device. */
    private volatile Object code;
    /** The short code to type, if the phone's page asks for it. */
    private volatile String codeText = "";
    private volatile String codeQr = "";
    /** The sign-in is on the car's own screen ({@link CloudWebLogin}): no QR code. */
    private volatile boolean onScreen;
    private volatile int codeQrSize;
    private volatile String error = "";
    /** What holds a non-empty queue: "nowifi", "expired", "full", "recording", "driving" or "". */
    private volatile String held = "";
    private volatile long sendingTrip;
    private volatile long done;
    private volatile long total;
    /** Signing out or giving up the queue ends an upload under way. */
    private volatile int era;
    /** So does another choice of network, but what finished by then still counts as sent. */
    private volatile int way;

    // Worker thread only.
    private String access;
    private long accessUntil;
    private long codeUntil;
    private long nextAutoAt;
    private long nextTryAt;
    private long spaceAt = -SPACE_MS;
    private long retryMs = RETRY_MIN_MS;
    private long prunedAt = -PRUNE_SETTLE_MS;
    private long limitsAt;
    /** The trip viewer beside the videos (CloudSite) is behind: built once the queue is empty. */
    private volatile boolean siteDue;
    /** Trips saved since this process started: one saved while the viewer is being sent makes it due again. */
    private int tripsSaved;
    /** When the trips were last sent whole (0: never), and what the next time waits for ("" : nothing). */
    private volatile long historyAt;
    private volatile String siteWait = "";

    static synchronized CloudCopy get(Context c) {
        if (instance == null) instance = new CloudCopy(c.getApplicationContext());
        return instance;
    }

    private CloudCopy(Context app) {
        this.app = app;
        prefs = app.getSharedPreferences("h6_cloud", Context.MODE_PRIVATE);
        refresh = prefs.getString("refresh", null);
        provider = prefs.getString("provider", "gdrive");
        account = prefs.getString("account", "");
        autoFrom = prefs.getLong("autoFrom", 0);
        byCode = prefs.getBoolean("byCode", false);
        if (prefs.contains("wifiMode")) adopt();
        netMode = prefs.getString("netMode", NET_WIFI);
        netName = prefs.getString("netName", "");
        fullMode = FULL_PRUNE.equals(prefs.getString("fullMode", FULL_STOP)) ? FULL_PRUNE : FULL_STOP;
        maxDays = CameraRecorder.pick(prefs.getInt("maxDays", 0), CameraRecorder.DAY_CHOICES, 0);
        maxMb = CameraRecorder.pick(prefs.getInt("maxMb", 0), CameraRecorder.MB_CHOICES, 0);
        spaceKnown = prefs.contains("spaceUsed");
        spaceUsed = prefs.getLong("spaceUsed", 0);
        spaceTotal = prefs.getLong("spaceTotal", 0);
        // Connected before the viewer went to the cloud: its trips get it once. An app installed or
        // updated since the last run may bring another page.
        siteDue = prefs.getBoolean("siteDue", refresh != null && !prefs.contains("site"))
                || refresh != null && prefs.getLong("siteFor", 0) != installedAt();
        historyAt = prefs.getLong("siteAt", 0);
        // Connected when sending every new trip was still a choice.
        if (refresh != null && autoFrom == 0) setAuto();
        try {
            sent = new JSONObject(prefs.getString("sent", "{}"));
            others = new JSONObject(prefs.getString("sentOthers", "{}"));
            elsewhereNow = elsewhere(others);
            JSONArray a = new JSONArray(prefs.getString("queue", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                CloudUpload.Job j = new CloudUpload.Job(o.getLong("trip"), o.getLong("at"));
                j.part = o.optInt("part");
                j.session = o.isNull("session") ? null : o.optString("session", null);
                j.signature = o.optLong("signature");
                queue.add(j);
            }
        } catch (JSONException e) {
            Log.w(TAG, "stored queue unreadable");
        }
        worker.scheduleWithFixedDelay(this::tick, TICK_S, TICK_S, TimeUnit.SECONDS);
    }

    /**
     * An account connected by the clip-by-clip copy that came before this one (be426ce): Google's
     * goes on, with every new trip sent as it did. Dropbox's lacks permissions this needs: sign in again.
     * Its choice of network stays in both cases.
     */
    private void adopt() {
        String mode = prefs.getString("wifiMode", "");
        String one = prefs.getString("wifiId", "");
        if ("always".equals(mode)) prefs.edit().putString("netMode", NET_ANY).apply();
        else if ("network".equals(mode) && one.startsWith("ssid:")) {
            prefs.edit().putString("netMode", NET_ONE).putString("netName", bare(one.substring(5))).apply();
        }
        SharedPreferences.Editor e = prefs.edit().remove("wifiMode").remove("wifiId").remove("access").remove("accessUntil");
        if ("gdrive".equals(provider) && refresh != null && !refresh.isEmpty()) {
            byCode = true;
            autoFrom = System.currentTimeMillis();
            e.putBoolean("byCode", true).putLong("autoFrom", autoFrom);
        } else {
            refresh = null;
            provider = "gdrive";
            account = "";
            e.remove("refresh").remove("provider").remove("account").remove("folder");
        }
        e.apply();
    }

    // ── the page ────────────────────────────────────────────────────────────

    /** The recorder's state carries these. Read every 500 ms: memory only. */
    void putState(JSONObject o) throws JSONException {
        String phase = phase();
        o.put("cloudGoogleCan", can("gdrive")).put("cloudDropboxCan", can("dropbox"));
        o.put("cloud", phase).put("cloudError", error).put("cloudNet", netMode).put("cloudNetName", netName);
        o.put("cloudFullMode", fullMode).put("cloudPruned", prefs.getInt("pruned", 0));
        o.put("cloudMaxDays", maxDays).put("cloudMaxMb", maxMb).put("cloudFullBy", fullByLimit ? "limit" : "account");
        if (refresh != null || !login.isEmpty()) o.put("cloudProvider", provider);
        if (refresh != null) {
            o.put("cloudOn", true).put("cloudAccount", account).put("cloudSince", autoFrom);
            o.put("cloudHistoryAt", historyAt).put("cloudHistoryDue", siteDue).put("cloudHistoryWait", siteDue ? siteWait : "");
            if (spaceKnown) o.put("cloudUsed", spaceUsed).put("cloudSpace", spaceTotal);
        }
        if ("login".equals(phase)) o.put("cloudQr", codeQr).put("cloudQrSize", codeQrSize).put("cloudCode", codeText).put("cloudOnScreen", onScreen);
        if ("sending".equals(phase)) o.put("cloudDone", done).put("cloudTotal", total);
        if ("ready".equals(phase)) o.put("cloudWait", held);
        JSONObject trips;
        synchronized (this) {
            trips = new JSONObject();
            // Kept after Desconectar (disconnect), but nothing is "sent" without an account.
            int n = 0;
            if (refresh != null) {
                for (java.util.Iterator<String> it = sent.keys(); it.hasNext(); ) {
                    String k = it.next();
                    boolean gone = PRUNED.equals(sent.optString(k));
                    trips.put(k, gone ? "pruned" : "sent");
                    if (!gone) n++;
                }
            }
            o.put("cloudSent", n);
            for (java.util.Iterator<String> it = ended.keys(); it.hasNext(); ) {
                String k = it.next();
                trips.put(k, ended.getString(k));
            }
            o.put("cloudPending", queue.size());
            // What an earlier account has already: the old-trips offer leaves those out unless asked.
            if (refresh != null && elsewhereNow.length() > 0) o.put("cloudElsewhere", elsewhereNow);
            for (CloudUpload.Job j : queue) trips.put(Long.toString(j.trip), j.trip == sendingTrip ? "sending" : "queued");
        }
        o.put("cloudTrips", trips);
    }

    private String phase() {
        if (!login.isEmpty()) return login;
        if (refresh == null) return "off";
        if ("expired".equals(held) || "full".equals(held)) return held;
        if (sendingTrip != 0) return "sending";
        if (pending() && "nowifi".equals(held)) return held;
        return "ready";
    }

    private synchronized boolean pending() {
        return !queue.isEmpty();
    }

    /** A button of the page's cloud panel. */
    void act(String action) {
        if (action == null) return;
        if (action.startsWith("net:")) {
            allow(NET_ONE, action.substring(4));
            return;
        }
        if (action.startsWith("days:") || action.startsWith("mb:")) {
            limit(action.startsWith("days:"), action.substring(action.indexOf(':') + 1));
            return;
        }
        switch (action) {
            case "connect":
                error = "";
                if (refresh == null) {
                    login = "pick";
                } else {
                    // Connected already: a tap tries again.
                    if ("full".equals(held)) held = "";
                    soon();
                }
                break;
            case "google":
                startLogin("gdrive");
                break;
            case "dropbox":
                startLogin("dropbox");
                break;
            case "net-any":
                allow(NET_ANY, netName);
                break;
            case "net-wifi":
                allow(NET_WIFI, netName);
                break;
            case "full-stop":
            case "full-prune":
                fullMode = "full-prune".equals(action) ? FULL_PRUNE : FULL_STOP;
                prefs.edit().putString("fullMode", fullMode).apply();
                if (maxDays > 0 || maxMb > 0) {
                    limitsChanged();
                    break;
                }
                // Held for want of room: deleting may now make it.
                if (FULL_PRUNE.equals(fullMode) && "full".equals(held)) {
                    held = "";
                    soon();
                }
                break;
            case "space":
                worker.execute(() -> readSpace(false));
                break;
            case "cancel":
                login = "";
                code = null;
                error = "";
                // Back to the account that was there, if signing in again was given up.
                provider = prefs.getString("provider", "gdrive");
                byCode = prefs.getBoolean("byCode", false);
                break;
            case "disconnect":
                disconnect();
                break;
            default:
        }
    }

    /**
     * Queues the chosen trips: {"state": "queued", "trips": [...]}, "none" when none was given (no
     * video), "off" when no account is connected.
     */
    String send(List<Long> starts) {
        if (starts.isEmpty()) return "{\"state\":\"none\"}";
        if (refresh == null) return "{\"state\":\"off\"}";
        add(starts);
        soon();
        return "{\"state\":\"queued\",\"trips\":" + new JSONArray(starts) + "}";
    }

    private void add(List<Long> starts) {
        synchronized (this) {
            for (long start : starts) {
                boolean there = false;
                for (CloudUpload.Job j : queue) there |= j.trip == start;
                ended.remove(Long.toString(start));
                if (!there) queue.add(new CloudUpload.Job(start, System.currentTimeMillis()));
            }
            saveQueue();
        }
    }

    private void setAuto() {
        autoFrom = System.currentTimeMillis();
        prefs.edit().putLong("autoFrom", autoFrom).apply();
    }

    private void allow(String mode, String name) {
        netMode = mode;
        netName = name;
        prefs.edit().putString("netMode", mode).putString("netName", name).apply();
        // An upload on a network that may no longer be used stops; it goes on from there on the next.
        way++;
        soon();
    }

    private void limit(boolean days, String value) {
        int v;
        try {
            v = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return;
        }
        if (days) maxDays = CameraRecorder.pick(v, CameraRecorder.DAY_CHOICES, maxDays);
        else maxMb = CameraRecorder.pick(v, CameraRecorder.MB_CHOICES, maxMb);
        prefs.edit().putInt("maxDays", maxDays).putInt("maxMb", maxMb).apply();
        limitsChanged();
    }

    /** New limits are tried on every trip again, a minute from now. */
    private void limitsChanged() {
        limitsFrom = SystemClock.elapsedRealtime() + LIMITS_SETTLE_MS;
        limitsDue = true;
        synchronized (this) {
            List<String> over = new ArrayList<>();
            for (java.util.Iterator<String> it = ended.keys(); it.hasNext(); ) {
                String k = it.next();
                if (OVER.equals(ended.optString(k))) over.add(k);
            }
            for (String k : over) ended.remove(k);
        }
        if ("full".equals(held)) held = "";
    }

    private long capBytes() {
        return (long) maxMb * 1024 * 1024;
    }

    private void disconnect() {
        String old = refresh;
        CloudStore from = store();
        era++;
        refresh = null;
        login = "";
        code = null;
        error = "";
        held = "";
        account = "";
        autoFrom = 0;
        spaceKnown = false;
        historyAt = 0;
        // What was sent stays known for the same account, or connecting again would send it all twice.
        // The account itself does not: only a hash of it.
        String of = prefs.getString("sentOf", null);
        synchronized (this) {
            queue.clear();
            ended = new JSONObject();
            prefs.edit().clear().putString("sent", sent.toString()).putString("sentOf", of)
                    .putString("sentBy", provider).putString("sentOthers", others.toString()).putString("site", prefs.getString("site", "{}"))
                    .putString("netMode", netMode).putString("netName", netName).putString("fullMode", fullMode)
                    .putInt("maxDays", maxDays).putInt("maxMb", maxMb).putStringSet("starred", starredKept()).apply();
        }
        worker.execute(() -> {
            access = null;
            if (old == null) return;
            try {
                from.revoke(CloudCopy::anyNetwork, old);
            } catch (IOException e) {
                Log.w(TAG, "revoke: " + e.getMessage());
            }
        });
    }

    private CloudStore store() {
        if ("dropbox".equals(provider)) return new DropboxClient(BuildConfig.DROPBOX_APP_KEY, BuildConfig.DROPBOX_APP_SECRET);
        return byCode ? tvDrive() : new DriveClient(BuildConfig.DRIVE_CLIENT_ID, BuildConfig.DRIVE_CLIENT_SECRET);
    }

    private static DriveClient tvDrive() {
        return new DriveClient(BuildConfig.DRIVE_TV_CLIENT_ID, BuildConfig.DRIVE_TV_CLIENT_SECRET);
    }

    // ── the worker ──────────────────────────────────────────────────────────

    private void soon() {
        worker.execute(() -> {
            nextTryAt = 0;
            tick();
        });
    }

    private void tick() {
        try {
            if (!login.isEmpty()) return;
            if (refresh != null) addNew();
            if (refresh != null && SystemClock.elapsedRealtime() < limitsFrom) return;
            if (refresh != null) limitsWork();
            if (refresh != null && pending()) work();
            else {
                if (!"expired".equals(held) && !"full".equals(held)) held = "";
                if (refresh != null && siteDue && held.isEmpty()) siteWork();
            }
            // The size limit holds videos, not the trips' figures: those still go.
            if (refresh != null && siteDue && "full".equals(held) && fullByLimit) siteWork();
        } catch (RuntimeException e) {
            // A periodic task that throws is never run again.
            Log.w(TAG, "tick", e);
            later();
        }
    }

    /** This build has the keys to sign in there (local.properties; see trips-and-recordings.md, step 11). */
    private static boolean can(String who) {
        if (!("dropbox".equals(who) ? BuildConfig.DROPBOX_APP_KEY : BuildConfig.DRIVE_TV_CLIENT_ID).isEmpty()) return true;
        return !BuildConfig.CLOUD_RELAY_URL.isEmpty()
                && !("dropbox".equals(who) ? BuildConfig.DROPBOX_APP_KEY : BuildConfig.DRIVE_CLIENT_ID).isEmpty();
    }

    private void startLogin(String who) {
        provider = who;
        error = "";
        login = "pick";
        code = null;
        codeQr = "";
        codeText = "";
        onScreen = false;
        byCode = false;
        if (!BuildConfig.CLOUD_RELAY_URL.isEmpty() && !store().id.isEmpty()) {
            CloudLogin l = new CloudLogin(BuildConfig.CLOUD_RELAY_URL, who);
            show(l, l.url, CloudLogin.TTL_MS);
            login = "login";
            worker.schedule(() -> pollLogin(l), LOGIN_POLL_S, TimeUnit.SECONDS);
        } else if ("gdrive".equals(who) && !BuildConfig.DRIVE_TV_CLIENT_ID.isEmpty()) {
            byCode = true;
            login = "login";
            Object mine = new Object();
            code = mine;
            worker.execute(() -> startDevice(mine));
        } else if ("dropbox".equals(who) && !BuildConfig.DROPBOX_APP_KEY.isEmpty()) {
            startOnScreen();
        } else {
            error = "nokey-" + who;
        }
    }

    private void show(Object l, String url, long ms) {
        io.nayuki.qrcodegen.QrCode qr = io.nayuki.qrcodegen.QrCode.encodeText(url, io.nayuki.qrcodegen.QrCode.Ecc.LOW);
        codeQr = TripExport.qrSvgPath(qr);
        codeQrSize = qr.size + 8;
        codeUntil = SystemClock.elapsedRealtime() + ms;
        code = l;
    }

    /** Dropbox without the sign-in page: its own sign-in, on the car's screen (MainActivity opens it). */
    private void startOnScreen() {
        CloudWebLogin w = new CloudWebLogin(BuildConfig.DROPBOX_APP_KEY);
        code = w;
        onScreen = true;
        login = "login";
    }

    /** The sign-in the car's screen has to show; null when none waits. */
    CloudWebLogin onScreenLogin() {
        Object l = code;
        return l instanceof CloudWebLogin && current(l) ? (CloudWebLogin) l : null;
    }

    /**
     * What came back to the car's screen: the code, or "" when the driver said no there. Exchanged on
     * the worker; a code that is not taken sends the driver back to pick a service.
     */
    void onScreenAnswer(CloudWebLogin w, String c) {
        worker.execute(() -> {
            if (!current(w)) return;
            if (c.isEmpty()) {
                fail("denied", null);
                return;
            }
            try {
                signedIn(w, store().exchangeOwn(CloudCopy::anyNetwork, w.verifier, CloudWebLogin.REDIRECT, c));
            } catch (IOException e) {
                fail(e instanceof CloudStore.Refused ? "rejected" : "network", e);
            }
        });
    }

    /** The driver closed the car's sign-in without finishing it. */
    void onScreenClosed(CloudWebLogin w) {
        if (current(w)) act("cancel");
    }

    private void startDevice(Object mine) {
        if (!current(mine)) return;
        try {
            DriveClient.Device d = tvDrive().startDevice(CloudCopy::anyNetwork);
            if (!current(mine)) return;
            codeText = d.userCode;
            show(d, d.url, d.expiresInS * 1000);
            worker.schedule(() -> pollDevice(d), d.intervalS, TimeUnit.SECONDS);
        } catch (IOException e) {
            if (current(mine)) fail(e instanceof CloudStore.Refused ? "rejected" : "network", e);
        }
    }

    private void pollDevice(DriveClient.Device d) {
        if (!current(d)) return;
        if (SystemClock.elapsedRealtime() > codeUntil) {
            fail("expired", null);
            return;
        }
        try {
            signedIn(d, tvDrive().finishDevice(CloudCopy::anyNetwork, d.code));
            return;
        } catch (CloudStore.Refused e) {
            error = "";
            if ("slow_down".equals(e.reason)) {
                d.intervalS += 5;
            } else if (!"authorization_pending".equals(e.reason) && e.code < 500) {
                fail("access_denied".equals(e.reason) ? "denied" : "expired_token".equals(e.reason) ? "expired" : "rejected", e);
                return;
            }
        } catch (IOException e) {
            if (current(d)) error = "network";
        }
        worker.schedule(() -> pollDevice(d), d.intervalS, TimeUnit.SECONDS);
    }

    private boolean current(Object l) {
        return code == l && "login".equals(login);
    }

    private void pollLogin(CloudLogin l) {
        if (!current(l)) return;
        if (SystemClock.elapsedRealtime() > codeUntil) {
            fail("expired", null);
            return;
        }
        try {
            String c = l.take(CloudCopy::anyNetwork);
            if (!current(l)) return;
            error = "";
            if (c != null) {
                connected(l, c);
                return;
            }
        } catch (CloudStore.Refused e) {
            // 5xx: the relay's bad moment, not an answer.
            if (e.code < 500) {
                fail("denied".equals(e.reason) ? "denied" : "rejected", e);
                return;
            }
        } catch (IOException e) {
            if (current(l)) error = "network";
        } catch (RuntimeException e) {
            fail("rejected", null);
            return;
        }
        worker.schedule(() -> pollLogin(l), LOGIN_POLL_S, TimeUnit.SECONDS);
    }

    private void connected(CloudLogin l, String c) throws IOException {
        CloudStore.Tokens t;
        try {
            t = store().exchange(CloudCopy::anyNetwork, l, c);
        } catch (IOException e) {
            // The code is spent either way: a new QR, not more waiting.
            fail(e instanceof CloudStore.Refused ? "rejected" : "network", e);
            return;
        }
        signedIn(l, t);
    }

    private void signedIn(Object l, CloudStore.Tokens t) throws IOException {
        CloudStore s = store();
        // Cancelled while the service was answering: do not keep an access nobody asked for any more.
        if (!current(l)) {
            s.revoke(CloudCopy::anyNetwork, t.refresh);
            return;
        }
        String mail = "";
        try {
            mail = s.account(CloudCopy::anyNetwork, t.access);
        } catch (IOException e) {
            Log.w(TAG, "account: " + e.getMessage());
        }
        // Another account knows nothing of the old one's folder and files.
        String of = CloudLogin.hash(provider + " " + mail);
        String was = prefs.getString("sentOf", of);
        boolean other = !of.equals(was);
        boolean fresh = other || autoFrom == 0;
        synchronized (this) {
            if (other) {
                sent = switchAccount(others, was, prefs.getString("sentBy", prefs.getString("provider", "")), sent, of);
                elsewhereNow = elsewhere(others);
            }
            int dropped = droppedOnConnect(queue, fresh);
            if (dropped > 0) Log.w(TAG, dropped + " queued from before connecting: left to the old-trips question");
            if (other || dropped > 0) saveQueue();
        }
        SharedPreferences.Editor e = prefs.edit();
        if (other) {
            e.remove("folder").remove("site").remove("siteAt");
            historyAt = 0;
            synchronized (this) {
                e.putString("sent", sent.toString()).putString("sentOthers", others.toString());
            }
        }
        // Signing in again to the same account goes on from where it was.
        if (fresh) {
            autoFrom = System.currentTimeMillis();
            e.putLong("autoFrom", autoFrom);
        }
        e.putBoolean("byCode", byCode).putString("sentOf", of).putString("sentBy", provider).putString("refresh", t.refresh).putString("provider", provider).putString("account", mail).apply();
        account = mail;
        refresh = t.refresh;
        took(t);
        code = null;
        held = "";
        login = "";
        nextTryAt = 0;
        setSiteDue(true);
        Log.w(TAG, "connected");
        readSpace(true);
    }

    /**
     * Pure: connecting another account files {@code sent} under the one it belonged to ({@code was},
     * whose {@code provider}) and returns what the new one ({@code of}) got before, if it was ever
     * connected; an empty list otherwise.
     */
    static JSONObject switchAccount(JSONObject others, String was, String provider, JSONObject sent, String of) {
        try {
            if (was != null && !was.equals(of) && sent.length() > 0) {
                others.put(was, new JSONObject().put("p", provider == null ? "" : provider).put("t", sent));
            }
            Object back = others.remove(of);
            JSONObject t = back instanceof JSONObject ? ((JSONObject) back).optJSONObject("t") : null;
            return t == null ? new JSONObject() : t;
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    /**
     * Pure: the trips that went to another account, and where: {start: "gdrive" or "dropbox"}.
     * The latest one wins when a trip went to more than one.
     */
    static JSONObject elsewhere(JSONObject others) {
        JSONObject out = new JSONObject();
        for (java.util.Iterator<String> a = others.keys(); a.hasNext(); ) {
            JSONObject o = others.optJSONObject(a.next());
            JSONObject t = o == null ? null : o.optJSONObject("t");
            if (t == null) continue;
            for (java.util.Iterator<String> k = t.keys(); k.hasNext(); ) {
                String start = k.next();
                // Deleted there to make room: no longer there.
                if (PRUNED.equals(t.optString(start))) continue;
                try {
                    out.put(start, o.optString("p"));
                } catch (JSONException ignored) {
                }
            }
        }
        return out;
    }

    /**
     * Pure: a queue found when an account is connected anew (another account, or none before) is
     * dropped, since nobody chose it for this account: those trips wait for the page's "N viagens
     * antigas. Enviar agora?". Trips chosen in the connect dialog are queued after this. Signing in
     * again to the same account keeps its queue, which goes on where it stopped. Returns how many went.
     */
    static int droppedOnConnect(List<CloudUpload.Job> queue, boolean fresh) {
        int n = queue.size();
        if (fresh) {
            queue.clear();
            return n;
        }
        return 0;
    }

    private void fail(String why, IOException e) {
        if (!"login".equals(login)) return;
        Log.w(TAG, "login " + why + (e == null ? "" : ": " + e.getMessage()));
        code = null;
        error = why;
        login = "pick";
    }

    /** Each finished trip with video that ended since the account was connected, once. */
    private void addNew() {
        long now = SystemClock.elapsedRealtime();
        if (now < nextAutoAt || !holding().isEmpty()) return;
        nextAutoAt = now + AUTO_MS;
        List<Long> found = new ArrayList<>();
        try {
            JSONObject list = new JSONObject(CameraRecorder.get(app).listJson());
            java.util.Set<String> starred = starredIn(list);
            JSONArray trips = list.optJSONArray("trips");
            for (int i = 0; trips != null && i < trips.length(); i++) {
                JSONObject t = trips.getJSONObject(i);
                if (t.optBoolean("open") || t.getLong("end") < autoFrom || aged(t.getLong("start"), starred)) continue;
                String start = Long.toString(t.getLong("start"));
                synchronized (this) {
                    if (!sent.has(start) && !ended.has(start)) found.add(t.getLong("start"));
                }
            }
        } catch (JSONException e) {
            Log.w(TAG, "trips unreadable");
        }
        if (!found.isEmpty()) add(found);
    }

    private void took(CloudStore.Tokens t) {
        access = t.access;
        accessUntil = SystemClock.elapsedRealtime() + Math.max(60, t.expiresInS - 120) * 1000;
    }

    private void work() {
        if ("expired".equals(held) || "full".equals(held)) return;
        int path = way;
        Network allowed = allowedNetwork();
        if (allowed == null) {
            held = "nowifi";
            return;
        }
        held = holding();
        if (!held.isEmpty() || SystemClock.elapsedRealtime() < nextTryAt) return;
        CloudUpload.Job job;
        synchronized (this) {
            if (queue.isEmpty()) return;
            job = queue.get(0);
        }
        int mine = era;
        // Waited for a network past the days limit, or asked for by hand when it was already past.
        if (CameraRecorder.tooOld(job.trip, System.currentTimeMillis(), maxDays) && aged(job.trip, starredTrips())) {
            leaveOut(job, mine);
            return;
        }
        CloudStore drive = store();
        CloudStore.Net net = url -> (HttpURLConnection) allowed.openConnection(url);
        try {
            if (access == null || SystemClock.elapsedRealtime() > accessUntil) took(drive.refresh(net, refresh));
            String id = sendTrip(drive, net, job, mine, path);
            synchronized (this) {
                if (mine != era) return;
                queue.remove(job);
                if (id != null) remember(job.trip, id);
                end(job.trip, id == null ? "gone" : "sent");
                saveQueue();
            }
            if (id != null) setSiteDue(true);
            retryMs = RETRY_MIN_MS;
            Log.w(TAG, id == null ? "trip has no video left" : "trip sent");
            readSpace(true);
        } catch (CloudUpload.Paused e) {
            Log.w(TAG, "paused");
        } catch (Limited e) {
            Log.w(TAG, e.getMessage());
            if (!e.hold) leaveOut(job, mine);
            else if (mine == era) {
                fullByLimit = true;
                held = "full";
            }
        } catch (CloudStore.Refused e) {
            if (mine == era) refused(drive, net, e, job);
        } catch (IOException e) {
            Log.w(TAG, "upload: " + e.getMessage());
            // To the back: one trip on a stick that is out must not hold up the rest.
            synchronized (this) {
                if (mine == era && queue.remove(job)) {
                    queue.add(job);
                    saveQueue();
                }
            }
            later();
        } finally {
            sendingTrip = 0;
        }
    }

    /** Past the days limit; never a starred trip. */
    private boolean aged(long trip, java.util.Set<String> starred) {
        return CameraRecorder.tooOld(trip, System.currentTimeMillis(), maxDays) && !starred.contains(CloudPrune.key(trip));
    }

    /** The driver's limits keep this trip out: the queue goes on without it. */
    private void leaveOut(CloudUpload.Job job, int mine) {
        synchronized (this) {
            if (mine != era) return;
            queue.remove(job);
            end(job.trip, OVER);
            saveQueue();
        }
        soon();
    }

    /**
     * Worker thread, before a trip of {@code bytes} goes: the size limit. With APAGAR ANTIGAS the
     * older ones make room; with PARAR nothing is deleted and the queue holds. A trip that could
     * never be inside is left out, so it does not hold up the rest.
     */
    private void admit(CloudStore drive, CloudStore.Net net, String folder, long trip, long bytes, int mine) throws IOException {
        long cap = capBytes();
        if (cap <= 0) return;
        String key = CloudPrune.key(trip);
        java.util.Set<String> starred = starredTrips();
        if (starred.contains(key)) return;
        if (bytes > cap) throw new Limited(false);
        List<CloudStore.Item> files = drive.list(net, access, folder);
        if (!FULL_PRUNE.equals(fullMode)) {
            if (!CloudPrune.fits(files, starred, cap, bytes, key)) throw new Limited(true);
            return;
        }
        CloudPrune.Plan p = CloudPrune.past(files, starred, 0, cap, bytes, key, System.currentTimeMillis());
        if (!p.fits) throw new Limited(false);
        if (settled(mine)) remove(drive, net, p);
        else throw new CloudUpload.Paused();
    }

    /** Same account, and the driver has not just changed the limits or chosen PARAR: deleting may go on. */
    private boolean settled(int mine) {
        return mine == era && SystemClock.elapsedRealtime() >= limitsFrom && FULL_PRUNE.equals(fullMode);
    }

    /**
     * Worker thread. With APAGAR ANTIGAS, what is past the driver's limits goes, also when there is
     * nothing to send. Under the same rules as an upload. With PARAR nothing is ever deleted.
     */
    private void limitsWork() {
        if (!FULL_PRUNE.equals(fullMode) || maxDays <= 0 && maxMb <= 0 || "expired".equals(held)) return;
        long now = SystemClock.elapsedRealtime();
        if (!limitsDue && now - limitsAt < LIMITS_MS || now < nextTryAt || !holding().isEmpty()) return;
        Network allowed = allowedNetwork();
        if (allowed == null) return;
        int mine = era;
        CloudStore drive = store();
        CloudStore.Net net = url -> (HttpURLConnection) allowed.openConnection(url);
        try {
            if (access == null || now > accessUntil) took(drive.refresh(net, refresh));
            // Read after the provider answered over HTTPS: a clock far off would have failed there.
            CloudPrune.Plan p = CloudPrune.past(drive.list(net, access, folder(drive, net)), starredTrips(), maxDays, capBytes(), 0, null,
                    System.currentTimeMillis());
            if (!settled(mine)) return;
            remove(drive, net, p);
            limitsAt = now;
            limitsDue = false;
        } catch (CloudStore.Refused e) {
            Log.w(TAG, "limits: " + e.getMessage());
            if ("invalid_grant".equals(e.reason)) {
                access = null;
                if (mine == era) held = "expired";
                return;
            }
            if (e.code == 401) access = null;
            if (e.code == 404) prefs.edit().remove("folder").apply();
            later();
        } catch (IOException e) {
            Log.w(TAG, "limits: " + e.getMessage());
            later();
        }
    }

    /** Worker thread. Deletes a plan's files there and remembers their trips as gone. */
    private void remove(CloudStore drive, CloudStore.Net net, CloudPrune.Plan p) throws IOException {
        if (p.ids.isEmpty()) return;
        for (String id : p.ids) drive.delete(net, access, id);
        synchronized (this) {
            pruned(p.trips);
        }
        prefs.edit().putInt("pruned", prefs.getInt("pruned", 0) + p.trips.size()).apply();
        Log.w(TAG, "made room: " + p.trips.size() + " trips deleted there");
        prunedAt = SystemClock.elapsedRealtime();
        setSiteDue(true); // their data files go, and viagens.js forgets their video
        readSpace(true);
    }

    private void refused(CloudStore drive, CloudStore.Net net, CloudStore.Refused e, CloudUpload.Job job) {
        Log.w(TAG, "upload: " + e.getMessage());
        if ("invalid_grant".equals(e.reason)) {
            access = null;
            held = "expired";
        } else if (drive.isFull(e)) {
            if (!(FULL_PRUNE.equals(fullMode) && madeRoom(drive, net, job))) {
                fullByLimit = false;
                held = "full";
            }
        } else {
            if (e.code == 401) access = null;
            // Our folder may have been deleted, or the upload forgotten: both are made again.
            if (e.code == 404 || e.code == 409 || e.code == 410) {
                prefs.edit().remove("folder").apply();
                job.session = null;
                synchronized (this) {
                    saveQueue();
                }
            }
            later();
        }
    }

    /**
     * Worker thread. Deletes the oldest trips sent until {@code job} fits (CloudPrune); true when the
     * upload should try again, false when nothing could be done and the queue should hold "full".
     */
    private boolean madeRoom(CloudStore drive, CloudStore.Net net, CloudUpload.Job job) {
        try {
            long[] space = drive.space(net, access);
            long need = CloudPrune.need(total, space[0], space[1]);
            if (need < 0) return false;
            if (need == 0) {
                // It fits by the account's own count: just made room, and it has not caught up yet.
                if (SystemClock.elapsedRealtime() - prunedAt >= PRUNE_SETTLE_MS) return false;
                later();
                return true;
            }
            String folder = folder(drive, net);
            java.util.Set<String> keep = starredTrips();
            keep.add(CloudPrune.key(job.trip));
            CloudPrune.Plan p = CloudPrune.plan(drive.list(net, access, folder), keep, need);
            if (p.ids.isEmpty()) {
                Log.w(TAG, "full, and no trip can go to make room");
                return false;
            }
            remove(drive, net, p);
            soon(); // the trip again, now
            return true;
        } catch (IOException e) {
            Log.w(TAG, "making room: " + e.getMessage());
            return false;
        }
    }

    /** Starred (Salvas) trips, by CloudPrune.key: never deleted to make room. */
    private java.util.Set<String> starredTrips() {
        try {
            return starredIn(new JSONObject(CameraRecorder.get(app).listJson()));
        } catch (JSONException e) {
            Log.w(TAG, "recordings unreadable");
            return starredKept();
        }
    }

    private java.util.Set<String> starredKept() {
        return new java.util.HashSet<>(prefs.getStringSet("starred", java.util.Collections.emptySet()));
    }

    /** With a USB stick out its starred trips are not in the list: the ones seen before still count. */
    private java.util.Set<String> starredIn(JSONObject list) throws JSONException {
        java.util.Set<String> out = new java.util.HashSet<>(), before = starredKept();
        JSONArray recs = list.optJSONArray("recordings");
        for (int i = 0; recs != null && i < recs.length(); i++) {
            JSONObject r = recs.getJSONObject(i);
            if (r.optBoolean("kept") && r.has("trip")) out.add(CloudPrune.key(r.getLong("trip")));
        }
        if (!CameraRecorder.get(app).allDisks()) out.addAll(before);
        if (!out.equals(before)) prefs.edit().putStringSet("starred", new java.util.HashSet<>(out)).apply();
        return out;
    }

    /** Worker thread. The account's room, for the page: a few bytes, so over any network. */
    private void readSpace(boolean now) {
        if (refresh == null || !now && SystemClock.elapsedRealtime() - spaceAt < SPACE_MS) return;
        spaceAt = SystemClock.elapsedRealtime();
        int mine = era;
        try {
            CloudStore s = store();
            if (access == null || SystemClock.elapsedRealtime() > accessUntil) took(s.refresh(CloudCopy::anyNetwork, refresh));
            long[] space = s.space(CloudCopy::anyNetwork, access);
            if (mine != era) return;
            spaceUsed = space[0];
            spaceTotal = space[1];
            spaceKnown = true;
            prefs.edit().putLong("spaceUsed", spaceUsed).putLong("spaceTotal", spaceTotal).apply();
        } catch (CloudStore.Refused e) {
            if (e.code == 401) access = null;
            if (mine == era && "invalid_grant".equals(e.reason)) {
                access = null;
                held = "expired";
            }
            Log.w(TAG, "space: " + e.getMessage());
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "space: " + e.getMessage());
        }
    }

    private void later() {
        nextTryAt = SystemClock.elapsedRealtime() + retryMs;
        retryMs = Math.min(RETRY_MAX_MS, retryMs * 2);
    }

    /** The trip's last file in the Drive; null when its video is gone from the car. */
    private String sendTrip(CloudStore drive, CloudStore.Net net, CloudUpload.Job job, int mine, int path) throws IOException {
        String before;
        synchronized (this) {
            before = sent.optString(Long.toString(job.trip), "");
        }
        // Asked for again: only if the driver deleted it there.
        if (!before.isEmpty() && !PRUNED.equals(before) && job.session == null && job.part == 0 && drive.exists(net, access, before)) return before;
        TripExportSite.Trip trip = TripRecorder.get(app).tripVideo(job.trip, job.askedAt);
        if (trip == null) return null;
        List<TripExportSite.Video> videos = TripExportSite.videosOf(trip);
        if (videos.isEmpty()) return null;
        String folder = folder(drive, net);
        done = 0;
        long sum = 0;
        for (TripExportSite.Video v : videos) sum += v.length();
        total = sum;
        admit(drive, net, folder, job.trip, sum, mine);
        sendingTrip = job.trip;
        return CloudUpload.send(drive, net, access, folder, videos, job, new CloudUpload.Host() {
            @Override
            public boolean go() {
                return mine == era && path == way && holding().isEmpty();
            }

            @Override
            public void progress(long at, long of) {
                done = at;
                total = of;
            }

            @Override
            public void save() {
                synchronized (CloudCopy.this) {
                    if (mine == era) saveQueue();
                }
            }
        });
    }

    /** Our folder there: found or made once, then kept. */
    private String folder(CloudStore drive, CloudStore.Net net) throws IOException {
        String folder = prefs.getString("folder", null);
        if (folder == null) {
            folder = drive.folder(net, access, FOLDER);
            prefs.edit().putString("folder", folder).apply();
        }
        return folder;
    }

    /** When this app was installed or last updated: a new build may carry another viewer page. */
    private long installedAt() {
        try {
            return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).lastUpdateTime;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    /**
     * Any thread. A trip was saved, with video or without: an account that is connected gets the trips
     * again (owner, 2026-12-18), when the network and the parked car allow it, as a video would.
     */
    void tripSaved() {
        if (refresh == null) return;
        synchronized (this) {
            tripsSaved++;
            setSiteDue(true);
        }
    }

    /** Pure: after a run, another is due when a trip was saved meanwhile, or data files are left and this run made some. */
    static boolean stillDue(int savedBefore, int savedNow, int left, boolean progressed) {
        return savedNow != savedBefore || left > 0 && progressed;
    }

    private void setSiteDue(boolean due) {
        siteDue = due;
        prefs.edit().putBoolean("siteDue", due).apply();
    }

    /**
     * Worker thread, the queue empty: the trip viewer beside the videos (CloudSite). Under the same
     * rules as an upload (the network allowed, not while driving or recording); a few MB.
     */
    private void siteWork() {
        Network allowed = allowedNetwork();
        siteWait = allowed == null ? "nowifi" : holding();
        if (!siteWait.isEmpty() || SystemClock.elapsedRealtime() < nextTryAt) return;
        int mine = era;
        int before;
        synchronized (this) {
            before = tripsSaved;
        }
        CloudStore drive = store();
        CloudStore.Net net = url -> (HttpURLConnection) allowed.openConnection(url);
        List<Long> owed = new ArrayList<>();
        synchronized (this) {
            for (java.util.Iterator<String> it = sent.keys(); it.hasNext(); ) {
                String k = it.next();
                if (!PRUNED.equals(sent.optString(k))) owed.add(Long.parseLong(k));
            }
        }
        java.util.Collections.sort(owed, java.util.Collections.reverseOrder());
        try {
            if (access == null || SystemClock.elapsedRealtime() > accessUntil) took(drive.refresh(net, refresh));
            long t0 = SystemClock.elapsedRealtime();
            java.util.Map<Long, Boolean> state = siteState();
            java.util.Map<Long, Boolean> now = CloudSite.update(drive, net, access, folder(drive, net), UsbTripSite.asset(app),
                    json -> TripRecorder.get(app).exportAll(json), this::tripData, state, owed, new File(app.getCacheDir(), "cloud-" + CloudSite.DATA));
            if (mine != era) return;
            JSONObject o = new JSONObject();
            for (java.util.Map.Entry<Long, Boolean> e : now.entrySet()) {
                if (owed.contains(e.getKey())) o.put(Long.toString(e.getKey()), e.getValue());
            }
            historyAt = System.currentTimeMillis();
            prefs.edit().putString("site", o.toString()).putLong("siteFor", installedAt()).putLong("siteAt", historyAt).apply();
            // More trips than one run makes: the next tick goes on.
            int left = 0;
            for (long start : owed) if (!now.containsKey(start)) left++;
            synchronized (this) {
                setSiteDue(stillDue(before, tripsSaved, left, now.size() > state.size()));
            }
            Log.w(TAG, "viewer sent: " + o.length() + " trips, " + (SystemClock.elapsedRealtime() - t0) + " ms");
        } catch (CloudStore.Refused e) {
            Log.w(TAG, "viewer: " + e.getMessage());
            if ("invalid_grant".equals(e.reason)) {
                access = null;
                held = "expired";
            } else if (drive.isFull(e)) {
                fullByLimit = false;
                held = "full";
            } else {
                if (e.code == 401) access = null;
                if (e.code == 404) prefs.edit().remove("folder").apply();
                later();
            }
        } catch (IOException | JSONException e) {
            Log.w(TAG, "viewer: " + e.getMessage());
            later();
        }
    }

    private java.util.Map<Long, Boolean> siteState() {
        java.util.Map<Long, Boolean> out = new java.util.TreeMap<>();
        try {
            JSONObject o = new JSONObject(prefs.getString("site", "{}"));
            for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                out.put(Long.parseLong(k), o.getBoolean(k));
            }
        } catch (JSONException | NumberFormatException e) {
            Log.w(TAG, "viewer state unreadable");
        }
        return out;
    }

    /** A sent trip's video data for the viewer, laid out as it was sent; null when its clips are gone from the car. */
    private String tripData(long start) throws IOException {
        TripExportSite.Trip t = TripRecorder.get(app).tripVideo(start, System.currentTimeMillis());
        if (t == null) return null;
        // The trip's own data stays out of the layout: the viewer has it from viagens.js.
        List<TripExportSite.Video> videos = TripExportSite.videosOf(new TripExportSite.Trip(t.startMs, t.clips, null));
        return videos.isEmpty() ? null : CloudSite.dataJson(start, videos);
    }

    /** "driving", "recording" or "": the camera and the drive come first. */
    private String holding() {
        if (!TripRecorder.inPark()) return "driving";
        return CameraRecorder.get(app).recording() ? "recording" : "";
    }

    // ── networks ────────────────────────────────────────────────────────────

    /** Signing in is a few hundred bytes: whatever network the unit has. */
    private static HttpURLConnection anyNetwork(java.net.URL url) throws IOException {
        return (HttpURLConnection) url.openConnection();
    }

    /** The network an upload may use now (netMode); null when there is none. */
    private Network allowedNetwork() {
        ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        // A Wi-Fi chosen by name may be a phone's hotspot: the driver knows what it costs.
        boolean one = NET_ONE.equals(netMode);
        if (one && !netName.equals(joinedName())) return null;
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && (one || c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))) return n;
        }
        if (!NET_ANY.equals(netMode)) return null;
        Network n = cm.getActiveNetwork();
        NetworkCapabilities c = n == null ? null : cm.getNetworkCapabilities(n);
        return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ? n : null;
    }

    private WifiManager wifi() {
        return (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
    }

    private static String bare(String ssid) {
        if (ssid == null || "<unknown ssid>".equals(ssid)) return "";
        return ssid.length() >= 2 && ssid.startsWith("\"") && ssid.endsWith("\"") ? ssid.substring(1, ssid.length() - 1) : ssid;
    }

    /** The joined Wi-Fi's name; "" when there is none. Android hides it while location is off, but not which saved one it is. */
    private String joinedName() {
        try {
            WifiInfo info = wifi().getConnectionInfo();
            if (info == null || info.getNetworkId() < 0 && info.getIpAddress() == 0) return "";
            String name = bare(info.getSSID());
            if (!name.isEmpty()) return name;
            for (WifiConfiguration c : wifi().getConfiguredNetworks()) if (c.networkId == info.getNetworkId()) return bare(c.SSID);
        } catch (RuntimeException e) {
            Log.w(TAG, "wifi name: " + e.getClass().getSimpleName());
        }
        return "";
    }

    /** The unit's saved Wi-Fis, by name, the joined one first: {"joined": "", "names": []}. No passwords: Android gives none. */
    String networksJson() {
        java.util.TreeSet<String> saved = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        String joined = joinedName();
        try {
            List<WifiConfiguration> all = wifi().getConfiguredNetworks();
            if (all != null) for (WifiConfiguration c : all) saved.add(bare(c.SSID));
        } catch (RuntimeException e) {
            Log.w(TAG, "saved wifis: " + e.getClass().getSimpleName());
        }
        saved.remove("");
        saved.remove(joined);
        JSONArray names = new JSONArray();
        if (!joined.isEmpty()) names.put(joined);
        for (String n : saved) names.put(n);
        try {
            return new JSONObject().put("joined", joined).put("names", names).toString();
        } catch (JSONException e) {
            return "{}";
        }
    }

    // ── storage (guarded by this) ───────────────────────────────────────────

    private void end(long trip, String how) {
        try {
            ended.put(Long.toString(trip), how);
        } catch (JSONException ignored) {
        }
    }

    /** Marks the trips deleted there ({@link CloudPrune#key}s) in {@link #sent}. */
    private void pruned(List<String> keys) {
        markPruned(sent, new java.util.HashSet<>(keys));
        prefs.edit().putString("sent", sent.toString()).apply();
    }

    /** Pure: the sent trips whose key is in {@code keys} become {@link #PRUNED}; returns how many. */
    static int markPruned(JSONObject sent, java.util.Set<String> keys) {
        int n = 0;
        List<String> all = new ArrayList<>();
        for (java.util.Iterator<String> it = sent.keys(); it.hasNext(); ) all.add(it.next());
        for (String k : all) {
            try {
                if (keys.contains(CloudPrune.key(Long.parseLong(k)))) {
                    sent.put(k, PRUNED);
                    n++;
                }
            } catch (NumberFormatException | JSONException ignored) {
            }
        }
        return n;
    }

    private void remember(long trip, String id) {
        try {
            sent.put(Long.toString(trip), id);
            while (sent.length() > SENT_KEPT) {
                // Keys are start times: the smallest is the oldest trip.
                String oldest = null;
                for (java.util.Iterator<String> it = sent.keys(); it.hasNext(); ) {
                    String k = it.next();
                    if (oldest == null || k.compareTo(oldest) < 0) oldest = k;
                }
                sent.remove(oldest);
            }
            prefs.edit().putString("sent", sent.toString()).apply();
        } catch (JSONException ignored) {
        }
    }

    private void saveQueue() {
        JSONArray a = new JSONArray();
        try {
            for (CloudUpload.Job j : queue) {
                a.put(new JSONObject().put("trip", j.trip).put("at", j.askedAt).put("part", j.part)
                        .put("session", j.session == null ? JSONObject.NULL : j.session).put("signature", j.signature));
            }
        } catch (JSONException ignored) {
        }
        prefs.edit().putString("queue", a.toString()).apply();
    }
}
