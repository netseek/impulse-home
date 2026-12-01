package com.havalh6.viewer;

import android.content.Context;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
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
 */
final class RecordingPlayer extends FrameLayout implements TextureView.SurfaceTextureListener {
    private static final String TAG = "H6Play";
    private static final float[] SPEEDS = {1f, 2f, 4f};

    private final List<File> files;
    private final long[] starts;
    private final long[] lengths;
    private final long[] offsets;
    private final long total;
    private final Runnable onClose;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TextureView video;
    private final TextView play;
    private final TextView speed;
    private final TextView clock;
    private final SeekBar bar;

    private Surface surface;
    private MediaPlayer player;
    private boolean prepared;
    private int index;
    private long pendingSeekMs;
    private boolean wantPlay = true;
    private boolean ended;
    private boolean dragging;
    private int speedIdx;
    private boolean closed;

    RecordingPlayer(Context c, List<File> files, long[] starts, long[] lengths,
                    int topInset, int bottomInset, Runnable onClose) {
        super(c);
        this.files = files;
        this.starts = starts;
        this.lengths = lengths;
        this.onClose = onClose;
        offsets = new long[lengths.length];
        long sum = 0;
        for (int i = 0; i < lengths.length; i++) {
            offsets[i] = sum;
            sum += lengths[i];
        }
        total = Math.max(1, sum);

        setBackgroundColor(Color.BLACK);
        setClickable(true); // nothing under this may take a touch

        video = new TextureView(c);
        video.setSurfaceTextureListener(this);
        video.setOnClickListener(v -> toggle());
        FrameLayout.LayoutParams vp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        vp.topMargin = topInset;
        vp.bottomMargin = dp(84) + bottomInset;
        addView(video, vp);

        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), 0, dp(20), 0);
        row.setBackgroundColor(0xFF10161D);
        play = button("❚❚", "Pausar");
        play.setOnClickListener(v -> toggle());
        TextView back = button("−10 s", "Voltar 10 segundos");
        back.setOnClickListener(v -> seekTo(position() - 10_000));
        TextView fwd = button("+10 s", "Avançar 10 segundos");
        fwd.setOnClickListener(v -> seekTo(position() + 10_000));
        speed = button("1×", "Velocidade");
        speed.setOnClickListener(v -> {
            speedIdx = (speedIdx + 1) % SPEEDS.length;
            speed.setText((int) SPEEDS[speedIdx] + "×");
            applySpeed();
        });
        clock = new TextView(c);
        clock.setTextColor(Color.WHITE);
        clock.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        clock.setGravity(Gravity.CENTER);
        bar = new SeekBar(c);
        bar.setMax(10_000);
        bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF8A949E));
        bar.setContentDescription("Posição na gravação");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                if (user) showClock(total * p / 10_000);
            }
            @Override public void onStartTrackingTouch(SeekBar b) {
                dragging = true;
            }
            @Override public void onStopTrackingTouch(SeekBar b) {
                dragging = false;
                seekTo(total * b.getProgress() / 10_000);
            }
        });
        TextView close = button("Fechar", "Fechar a gravação");
        close.setOnClickListener(v -> close());
        // Every button on the left, within the driver's reach; the timeline takes the rest.
        row.addView(close, cell(dp(110)));
        row.addView(play, cell(dp(72)));
        row.addView(back, cell(dp(92)));
        row.addView(fwd, cell(dp(92)));
        row.addView(speed, cell(dp(72)));
        row.addView(bar, new LinearLayout.LayoutParams(0, dp(60), 1f));
        row.addView(clock, cell(dp(290)));
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, dp(84));
        rp.gravity = Gravity.BOTTOM;
        rp.bottomMargin = bottomInset;
        addView(row, rp);
        main.post(tick);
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
            Log.w(TAG, "speed not supported", e);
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

    private void seekTo(long ms) {
        long at = Math.max(0, Math.min(total - 1, ms));
        int i = fileAt(at);
        long in = at - offsets[i];
        if (i == index && player != null && prepared && !ended) {
            player.seekTo((int) Math.max(0, Math.min(in, player.getDuration() - 200)));
        } else {
            open(i, in);
        }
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

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (closed) return;
            if (!dragging) {
                long at = position();
                bar.setProgress((int) (at * 10_000 / total));
                showClock(at);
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
}
