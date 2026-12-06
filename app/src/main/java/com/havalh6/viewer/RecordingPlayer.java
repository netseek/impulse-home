package com.havalh6.viewer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Plays one recording: its one-minute files in order behind a single timeline. Native, not a page
 * video element: this WebView paints video on a hole-punched overlay that the page would cover.
 * Main thread only.
 *
 * <p>With telemetry the screen is split: video on the left, and on the right a hole in this view
 * where the PAGE draws the telemetry panel and the map ({@link Host#onPanel}). Nothing here takes
 * a touch in that hole, so it reaches the WebView underneath. The scrubber is the recording's
 * speed profile with its hard stops and turn signals marked.
 */
final class RecordingPlayer extends FrameLayout implements TextureView.SurfaceTextureListener {
    private static final String TAG = "H6Play";
    private static final float[] SPEEDS = {1f, 2f, 4f}; // 8x was too much for the decoder and the eye
    /** Share of the width the telemetry panel takes. */
    private static final float PANEL_SHARE = 0.42f;
    private static final long SEEK_STEP_MS = 10_000;
    private static final long DOUBLE_TAP_MS = 300;
    /** After a double-tap, each tap on the same side within this adds another step. */
    private static final long STREAK_MS = 900;
    private static final String PREFS = "recording_player";

    /** What the activity does with the panel and the position: the page draws the panel. */
    interface Host {
        /** Rect in this view's px, which is the root's. {@code shown} false: no panel now. */
        void onPanel(boolean shown, int left, int top, int width, int height);

        void onPosition(long ms, boolean playing, float speed);

        /**
         * The lowest y (this view's px) the panel may reach: native views drawn above the page
         * (the quick-card rail) would show through the hole below it. 0: no limit.
         */
        int panelBottomLimit();
    }

    private final List<File> files;
    private final long[] starts;
    private final long[] lengths;
    private final long[] offsets;
    private final long total;
    private final Runnable onClose;
    private final Host host;
    private final int topInset;
    private final int bottomInset;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final FrameLayout videoBox;
    private final TextureView video;
    private final TextView ripple;
    private final View topStrip;
    /** Under the panel's hole, down to the controls: black, as the rest of the player. */
    private final View panelFoot;
    private final LinearLayout row;
    private final TextView play;
    private final TextView speed;
    private final TextView data;
    private final TextView clock;
    private final Scrubber bar;

    private Surface surface;
    private MediaPlayer player;
    private boolean prepared;
    private int index;
    private long pendingSeekMs;
    private boolean wantPlay = true;
    private boolean ended;
    private int speedIdx;
    private boolean closed;
    private boolean hasTelemetry;
    private boolean panelWanted;
    private String lastPanel = "";
    private String lastPos = "";

    // Taps on the video: single = play/pause, double on a side = seek, more taps = more seek.
    private Runnable pendingTap;
    private long lastTapAt;
    private int lastTapSide;
    private int streakSide;
    private long streakAt;
    private long streakBase;
    private int streakSteps;
    private float downX, downY;
    private long downAt;

    RecordingPlayer(Context c, List<File> files, long[] starts, long[] lengths,
                    int topInset, int bottomInset, Host host, Runnable onClose) {
        super(c);
        this.files = files;
        this.starts = starts;
        this.lengths = lengths;
        this.onClose = onClose;
        this.host = host;
        this.topInset = topInset;
        this.bottomInset = bottomInset;
        offsets = new long[lengths.length];
        long sum = 0;
        for (int i = 0; i < lengths.length; i++) {
            offsets[i] = sum;
            sum += lengths[i];
        }
        total = Math.max(1, sum);
        panelWanted = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("panel", true);

        // NOT clickable: the panel's hole must pass touches to the page. Each part below takes its own.
        setClickable(false);

        topStrip = new View(c);
        topStrip.setBackgroundColor(Color.BLACK);
        topStrip.setClickable(true);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                Math.max(0, topInset));
        addView(topStrip, tp);

        videoBox = new FrameLayout(c);
        videoBox.setBackgroundColor(Color.BLACK);
        video = new TextureView(c);
        video.setSurfaceTextureListener(this);
        videoBox.addView(video, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        ripple = new TextView(c);
        ripple.setTextColor(Color.WHITE);
        ripple.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
        ripple.setGravity(Gravity.CENTER);
        GradientDrawable rb = new GradientDrawable();
        rb.setShape(GradientDrawable.OVAL);
        rb.setColor(0x40FFFFFF);
        ripple.setBackground(rb);
        ripple.setAlpha(0f);
        ripple.setClickable(false);
        videoBox.addView(ripple, new FrameLayout.LayoutParams(dp(150), dp(150)));
        videoBox.setOnTouchListener((v, e) -> onVideoTouch(e));
        addView(videoBox, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0));
        panelFoot = new View(c);
        panelFoot.setBackgroundColor(Color.BLACK);
        panelFoot.setClickable(true);
        panelFoot.setVisibility(GONE);
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(0, 0);
        fp.gravity = Gravity.TOP | Gravity.START;
        addView(panelFoot, fp);

        row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), 0, dp(20), 0);
        row.setBackgroundColor(0xFF10161D);
        row.setClickable(true);
        TextView close = button("Fechar", "Fechar a gravação");
        close.setOnClickListener(v -> close());
        play = button("❚❚", "Pausar");
        play.setOnClickListener(v -> toggle());
        speed = button("1×", "Velocidade");
        speed.setOnClickListener(v -> {
            speedIdx = (speedIdx + 1) % SPEEDS.length;
            speed.setText((int) SPEEDS[speedIdx] + "×");
            applySpeed();
            pushPosition();
        });
        data = button("Dados", "Mostrar ou ocultar os dados do carro");
        data.setOnClickListener(v -> {
            panelWanted = !panelWanted;
            getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean("panel", panelWanted).apply();
            relayout();
        });
        data.setVisibility(GONE);
        clock = new TextView(c);
        clock.setTextColor(Color.WHITE);
        clock.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        clock.setGravity(Gravity.CENTER);
        bar = new Scrubber(c);
        bar.setContentDescription("Posição na gravação");
        // Every button on the left, within the driver's reach; the timeline takes the rest.
        row.addView(close, cell(dp(110)));
        row.addView(play, cell(dp(72)));
        row.addView(speed, cell(dp(72)));
        row.addView(data, cell(dp(100)));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(64), 1f);
        bp.setMargins(dp(10), 0, dp(10), 0);
        row.addView(bar, bp);
        row.addView(clock, cell(dp(270)));
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(84));
        rp.gravity = Gravity.BOTTOM;
        rp.bottomMargin = bottomInset;
        addView(row, rp);
        // Below the controls, as the player always covered it: black, and it takes the touch.
        if (bottomInset > 0) {
            View bottomStrip = new View(c);
            bottomStrip.setBackgroundColor(Color.BLACK);
            bottomStrip.setClickable(true);
            FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, bottomInset);
            sp.gravity = Gravity.BOTTOM;
            addView(bottomStrip, sp);
        }
        main.post(tick);
    }

    /** The recording's telemetry, once read (off the main thread). Null profile: there is none. */
    void setTelemetry(float[] profile, List<long[]> events) {
        if (closed) return;
        hasTelemetry = profile != null;
        bar.setTelemetry(profile, events);
        data.setVisibility(hasTelemetry ? VISIBLE : GONE);
        relayout();
    }

    private boolean panelShown() {
        return hasTelemetry && panelWanted;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        // Not in the middle of a layout pass.
        main.post(this::relayout);
    }

    /** Video beside the panel's hole, or across the whole width. Tells the host either way. */
    private void relayout() {
        if (closed) return;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        boolean shown = panelShown();
        int panelW = shown ? Math.round(w * PANEL_SHARE) : 0;
        int videoH = Math.max(0, h - topInset - dp(84) - bottomInset);
        FrameLayout.LayoutParams vp = (FrameLayout.LayoutParams) videoBox.getLayoutParams();
        if (vp.width != w - panelW || vp.height != videoH || vp.topMargin != topInset) {
            vp.width = w - panelW;
            vp.height = videoH;
            vp.topMargin = topInset;
            videoBox.setLayoutParams(vp);
        }
        styleToggle(data, shown);
        int panelH = videoH;
        int limit = shown ? host.panelBottomLimit() : 0;
        if (limit > topInset + dp(200)) panelH = Math.min(videoH, limit - topInset);
        FrameLayout.LayoutParams fp = (FrameLayout.LayoutParams) panelFoot.getLayoutParams();
        int footH = videoH - panelH;
        panelFoot.setVisibility(shown && footH > 0 ? VISIBLE : GONE);
        if (fp.width != panelW || fp.height != footH || fp.leftMargin != w - panelW
                || fp.topMargin != topInset + panelH) {
            fp.width = panelW;
            fp.height = Math.max(0, footH);
            fp.leftMargin = w - panelW;
            fp.topMargin = topInset + panelH;
            panelFoot.setLayoutParams(fp);
        }
        String key = shown + ":" + (w - panelW) + "," + topInset + "," + panelW + "," + panelH;
        if (!key.equals(lastPanel)) {
            lastPanel = key;
            host.onPanel(shown, w - panelW, topInset, panelW, panelH);
            lastPos = "";
            pushPosition();
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams cell(int w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(w, dp(60));
        lp.setMargins(dp(5), 0, dp(5), 0);
        return lp;
    }

    private TextView button(String text, String what) {
        TextView b = new TextView(getContext());
        b.setText(text);
        b.setContentDescription(what);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
        b.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x22FFFFFF);
        bg.setCornerRadius(dp(14));
        b.setBackground(bg);
        return b;
    }

    private void styleToggle(TextView b, boolean on) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(on ? 0xFFE8EDF2 : 0x22FFFFFF);
        bg.setCornerRadius(dp(14));
        b.setBackground(bg);
        b.setTextColor(on ? 0xFF0A0D11 : Color.WHITE);
    }

    // ── Taps on the video ────────────────────────────────────────────────────

    private boolean onVideoTouch(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                downAt = SystemClock.uptimeMillis();
                return true;
            case MotionEvent.ACTION_UP:
                int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop() * 2;
                if (Math.abs(e.getX() - downX) < slop && Math.abs(e.getY() - downY) < slop
                        && SystemClock.uptimeMillis() - downAt < 500) {
                    tap(e.getX());
                }
                return true;
            default:
                return true;
        }
    }

    /** One tap: -1 left third, 0 middle, 1 right third. Play/pause waits to see if a second comes. */
    private void tap(float x) {
        int w = videoBox.getWidth();
        int side = x < w / 3f ? -1 : x > w * 2 / 3f ? 1 : 0;
        long now = SystemClock.uptimeMillis();
        if (streakSide != 0 && side == streakSide && now - streakAt < STREAK_MS) {
            step();
            return;
        }
        if (pendingTap != null && now - lastTapAt < DOUBLE_TAP_MS && side == lastTapSide) {
            main.removeCallbacks(pendingTap);
            pendingTap = null;
            if (side != 0) {
                streakSide = side;
                streakSteps = 0;
                streakBase = position();
                step();
            }
            return; // a double-tap in the middle: two taps that cancel out
        }
        if (pendingTap != null) main.removeCallbacks(pendingTap);
        lastTapAt = now;
        lastTapSide = side;
        pendingTap = () -> {
            pendingTap = null;
            toggle();
        };
        main.postDelayed(pendingTap, DOUBLE_TAP_MS);
    }

    /** One more seek step in the streak's direction, from where the streak began. */
    private void step() {
        streakSteps++;
        streakAt = SystemClock.uptimeMillis();
        seekTo(streakBase + streakSide * streakSteps * SEEK_STEP_MS);
        long secs = streakSteps * SEEK_STEP_MS / 1000;
        ripple.setText(streakSide < 0 ? "«\n" + secs + " s" : "»\n" + secs + " s");
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) ripple.getLayoutParams();
        int w = videoBox.getWidth();
        lp.gravity = Gravity.CENTER_VERTICAL | Gravity.START;
        lp.leftMargin = (streakSide < 0 ? w / 6 : w * 5 / 6) - lp.width / 2;
        ripple.setLayoutParams(lp);
        ripple.animate().cancel();
        ripple.setAlpha(1f);
        ripple.setScaleX(0.9f);
        ripple.setScaleY(0.9f);
        ripple.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
        main.removeCallbacks(endStreak);
        main.postDelayed(endStreak, STREAK_MS);
    }

    private final Runnable endStreak = this::endStreak;

    private void endStreak() {
        streakSide = 0;
        ripple.animate().alpha(0f).setDuration(250).start();
    }

    // ── Playback ─────────────────────────────────────────────────────────────

    /** Opens file {@code i} at {@code atMs}. A file that cannot be read is skipped. */
    private void open(int i, long atMs) {
        releasePlayer();
        if (closed) return;
        if (i >= files.size()) {
            ended = true;
            wantPlay = false;
            showPlay();
            return;
        }
        ended = false;
        index = i;
        pendingSeekMs = atMs;
        if (surface == null) return; // onSurfaceTextureAvailable opens it
        final MediaPlayer p = new MediaPlayer();
        player = p;
        p.setOnPreparedListener(mp -> {
            if (player != mp) return;
            prepared = true;
            fit(mp.getVideoWidth(), mp.getVideoHeight());
            // A paused player shows nothing until it is asked for a frame.
            if (pendingSeekMs > 0 || !wantPlay) {
                mp.seekTo((int) Math.max(0, Math.min(pendingSeekMs, mp.getDuration() - 200)));
            }
            if (wantPlay) {
                mp.start();
                applySpeed();
            }
        });
        p.setOnCompletionListener(mp -> {
            if (player == mp) open(index + 1, 0);
        });
        p.setOnErrorListener((mp, what, extra) -> {
            Log.w(TAG, "cannot play " + files.get(index).getName() + " (" + what + "/" + extra + ")");
            main.post(() -> {
                if (player == mp) open(index + 1, 0);
            });
            return true;
        });
        try {
            p.setDataSource(files.get(i).getPath());
            p.setSurface(surface);
            p.prepareAsync();
        } catch (Exception e) {
            Log.w(TAG, "cannot open " + files.get(i).getName(), e);
            main.post(() -> {
                if (player == p) open(index + 1, 0);
            });
        }
    }

    private void releasePlayer() {
        MediaPlayer p = player;
        player = null;
        prepared = false;
        if (p != null) p.release();
    }

    /** Only on a playing player: setting the speed on a paused one starts it. */
    private void applySpeed() {
        MediaPlayer p = player;
        if (p == null || !prepared) return;
        try {
            if (p.isPlaying()) p.setPlaybackParams(p.getPlaybackParams().setSpeed(SPEEDS[speedIdx]));
        } catch (Exception e) {
            Log.w(TAG, "speed " + SPEEDS[speedIdx] + " not supported", e);
        }
    }

    private void toggle() {
        wantPlay = !wantPlay;
        showPlay();
        if (wantPlay && ended) {
            open(0, 0);
        } else if (player != null && prepared) {
            if (wantPlay) {
                player.start();
                applySpeed();
            } else {
                player.pause();
            }
        }
        pushPosition();
    }

    private void showPlay() {
        play.setText(wantPlay ? "❚❚" : "▶");
        play.setContentDescription(wantPlay ? "Pausar" : "Reproduzir");
    }

    /** Milliseconds into the whole recording. */
    private long position() {
        if (ended) return total;
        long in = player != null && prepared ? player.getCurrentPosition() : pendingSeekMs;
        return offsets[index] + Math.min(in, lengths[index]);
    }

    private int fileAt(long ms) {
        int i = 0;
        while (i + 1 < offsets.length && offsets[i + 1] <= ms) i++;
        return i;
    }

    /** Also what the page's map asks for. */
    void seekTo(long ms) {
        if (closed) return;
        long at = Math.max(0, Math.min(total - 1, ms));
        int i = fileAt(at);
        long in = at - offsets[i];
        if (i == index && player != null && prepared && !ended) {
            player.seekTo((int) Math.max(0, Math.min(in, player.getDuration() - 200)));
        } else {
            open(i, in);
        }
        bar.setPosition(at);
        showClock(at);
        pushPosition(at);
    }

    private void showClock(long at) {
        int i = fileAt(Math.min(at, total - 1));
        String when = new SimpleDateFormat("dd/MM HH:mm:ss", Locale.US).format(new Date(starts[i] + at - offsets[i]));
        clock.setText(when + "  ·  " + hms(at) + " / " + hms(total));
    }

    private static String hms(long ms) {
        long s = ms / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void pushPosition() {
        pushPosition(position());
    }

    /** Only when something moved: a paused player sends nothing. */
    private void pushPosition(long at) {
        if (!panelShown()) return;
        boolean playing = wantPlay && !ended;
        String key = at + "|" + playing + "|" + speedIdx;
        if (key.equals(lastPos)) return;
        lastPos = key;
        host.onPosition(at, playing, SPEEDS[speedIdx]);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (closed) return;
            if (!bar.dragging) {
                long at = position();
                bar.setPosition(at);
                showClock(at);
                pushPosition(at);
            }
            main.postDelayed(this, 250);
        }
    };

    /** Letterbox: the recording is 2.45:1, the space for it is not. */
    private void fit(int vw, int vh) {
        int w = video.getWidth();
        int h = video.getHeight();
        if (vw <= 0 || vh <= 0 || w <= 0 || h <= 0) return;
        float s = Math.min((float) w / vw, (float) h / vh);
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.setScale(vw * s / w, vh * s / h, w / 2f, h / 2f);
        video.setTransform(m);
    }

    void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        releasePlayer();
        host.onPanel(false, 0, 0, 0, 0);
        onClose.run();
    }

    /** Another app came in front: hold where it is. */
    void hold() {
        if (wantPlay) toggle();
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        surface = new Surface(st);
        if (!closed && !ended) open(index, pendingSeekMs);
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
        if (player != null && prepared) fit(player.getVideoWidth(), player.getVideoHeight());
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        if (player != null && prepared) pendingSeekMs = player.getCurrentPosition();
        releasePlayer();
        if (surface != null) surface.release();
        surface = null;
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture st) {}

    // ── Scrubber: the speed profile is the timeline ──────────────────────────

    private final class Scrubber extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint played = new Paint();
        private final Paint head = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private float[] profile;
        private List<long[]> events;
        private long pos;
        boolean dragging;

        Scrubber(Context c) {
            super(c);
            fill.setColor(0xFF1F3B33);
            line.setColor(0xFF5DCAA5);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(dp(2));
            line.setStrokeJoin(Paint.Join.ROUND);
            played.setColor(0x1FFFFFFF);
            head.setColor(Color.WHITE);
            head.setStrokeWidth(dp(3));
        }

        void setTelemetry(float[] p, List<long[]> e) {
            profile = p;
            events = e;
            invalidate();
        }

        void setPosition(long at) {
            if (dragging || at == pos) return;
            pos = at;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            float top = dp(14); // the marks' row
            float x = w * Math.min(1f, pos / (float) total);
            if (profile != null && profile.length > 0) {
                float max = 40f;
                for (float v : profile) max = Math.max(max, v);
                float base = h - dp(2);
                path.reset();
                path.moveTo(0, base);
                for (int i = 0; i < profile.length; i++) {
                    float v = Math.max(0f, profile[i]);
                    float px = w * (i + 0.5f) / profile.length;
                    path.lineTo(px, base - (base - top) * v / max);
                }
                path.lineTo(w, base);
                path.close();
                c.drawPath(path, fill);
                path.reset();
                for (int i = 0; i < profile.length; i++) {
                    float v = Math.max(0f, profile[i]);
                    float px = w * (i + 0.5f) / profile.length;
                    float py = base - (base - top) * v / max;
                    if (i == 0) path.moveTo(px, py);
                    else path.lineTo(px, py);
                }
                c.drawPath(path, line);
            } else {
                mark.setColor(0x558A949E);
                c.drawRect(0, h / 2 - dp(2), w, h / 2 + dp(2), mark);
            }
            c.drawRect(0, 0, x, h, played);
            if (events != null) {
                float r = dp(5);
                for (long[] e : events) {
                    float ex = w * e[0] / (float) total;
                    if (e[1] == RecordingTelemetry.EVENT_BRAKE) {
                        mark.setColor(0xFFE24B4A);
                        c.drawCircle(ex, r + dp(1), r, mark);
                    } else {
                        mark.setColor(0xFFEF9F27);
                        c.drawRect(ex - r * 0.8f, dp(2), ex + r * 0.8f, dp(2) + r * 1.6f, mark);
                    }
                }
            }
            c.drawLine(x, 0, x, h, head);
            c.drawCircle(x, h - dp(2), dp(6), head);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float w = Math.max(1, getWidth());
            long at = (long) (total * Math.max(0f, Math.min(1f, e.getX() / w)));
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    dragging = true;
                    // fall through
                case MotionEvent.ACTION_MOVE:
                    pos = Math.min(at, total - 1);
                    showClock(pos);
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    dragging = false;
                    seekTo(at);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    return true;
                default:
                    return true;
            }
        }
    }
}
