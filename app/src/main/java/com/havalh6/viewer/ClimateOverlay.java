package com.havalh6.viewer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

import java.util.HashMap;
import java.util.Map;

/**
 * The A/C panel Impulse Home draws over whatever app is on screen.
 *
 * The page cannot do this: a WebView that is not on screen is not serviced, so with the car's own
 * A/C app held back (ClimateHandoff) a button press while another app was in front showed no panel
 * at all. This panel is plain native drawing in an overlay window, fed by the same telemetry the
 * page reads, so it works while the viewer is in the background.
 *
 * It opens on {@code car.hvac.panel_display_notify}, stays up for {@link #HOLD_MS} after the last
 * press, and offers the essentials: both temperatures, power, A/C, AUTO, SYNC, the fan level and a
 * gear that hands the car's own A/C app back.
 */
final class ClimateOverlay {

    private static final String TAG = "ClimateOverlay";

    static final String NOTIFY = "car.hvac.panel_display_notify";
    private static final String POWER = "car.hvac.power_mode";
    private static final String AC = "car.hvac.ac_enable";
    private static final String AUTO = "car.hvac.auto_enable";
    private static final String SYNC = "car.hvac.sync_enable";
    private static final String FAN = "car.hvac.fan_speed";
    private static final String DRIVER = "car.hvac.driver_temperature";
    private static final String PASS = "car.hvac.pass_temperature";

    private static final long HOLD_MS = 10000L;
    /** A value we wrote shows at once and yields to the car's echo after this long. */
    private static final long LOCAL_MS = 2500L;
    private static final int FAN_STEPS = 7;
    private static final float T_MIN = 16f;
    private static final float T_MAX = 32f;

    interface Host {
        String get(String key);

        void set(String key, String value);

        /** Overlay permission granted, the viewer is not in front and the hand-off is ours. */
        boolean canShow();

        void openNativeApp();
    }

    private final Context context;
    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, String> local = new HashMap<>();
    private final Map<String, Long> localAt = new HashMap<>();

    private Panel panel;
    private boolean showing;

    private final Runnable hide = this::hide;

    ClimateOverlay(Context context, Host host) {
        this.context = context.getApplicationContext();
        this.host = host;
    }

    boolean isShowing() {
        return showing;
    }

    /** Called for every car signal, on the main thread. */
    void onSignal(String key, String value) {
        if (key == null) return;
        if (NOTIFY.equals(key)) {
            if (value != null && !"0".equals(value.trim()) && host.canShow()) show();
            return;
        }
        if (showing && key.startsWith("car.hvac.")) {
            local.remove(key);
            localAt.remove(key);
            panel.invalidate();
            extend();
        }
    }

    void show() {
        if (showing) {
            extend();
            panel.invalidate();
            return;
        }
        try {
            WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;
            if (panel == null) panel = new Panel(context);
            int type = android.os.Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.y = Math.round(96 * panel.scale);
            wm.addView(panel, lp);
            showing = true;
            extend();
        } catch (Exception e) {
            Log.w(TAG, "Could not show the A/C overlay (" + e.getClass().getSimpleName() + ")");
            showing = false;
        }
    }

    void hide() {
        handler.removeCallbacks(hide);
        if (!showing) return;
        showing = false;
        try {
            WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && panel != null) wm.removeView(panel);
        } catch (Exception ignored) {
        }
    }

    private void extend() {
        handler.removeCallbacks(hide);
        handler.postDelayed(hide, HOLD_MS);
    }

    // ---- values -------------------------------------------------------------------------------

    private String read(String key) {
        Long at = localAt.get(key);
        if (at != null && System.currentTimeMillis() - at < LOCAL_MS) return local.get(key);
        return host.get(key);
    }

    private boolean flag(String key) {
        String v = read(key);
        if (v == null) return false;
        v = v.trim();
        return "1".equals(v) || "true".equalsIgnoreCase(v);
    }

    private float number(String key, float fallback) {
        String v = read(key);
        if (v == null) return fallback;
        try {
            return Float.parseFloat(v.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private void write(String key, String value) {
        local.put(key, value);
        localAt.put(key, System.currentTimeMillis());
        host.set(key, value);
        extend();
        if (panel != null) panel.invalidate();
    }

    private void writeFlag(String key, boolean on) {
        write(key, on ? "1" : "0");
    }

    private static String temp(float t) {
        return String.format(java.util.Locale.US, "%.1f", t);
    }

    // ---- actions ------------------------------------------------------------------------------

    private void onPower() {
        boolean on = flag(POWER);
        writeFlag(POWER, !on);
        if (!on && number(FAN, 0) <= 0) write(FAN, "1");
    }

    private void onAc() {
        if (!flag(POWER)) {
            writeFlag(POWER, true);
            if (number(FAN, 0) <= 0) write(FAN, "1");
            writeFlag(AC, true);
        } else {
            writeFlag(AC, !flag(AC));
        }
    }

    private void onTemp(boolean pass, float delta) {
        String key = pass ? PASS : DRIVER;
        float next = Math.max(T_MIN, Math.min(T_MAX,
                Math.round((number(key, 22f) + delta) * 2f) / 2f));
        if (!flag(POWER)) {
            writeFlag(POWER, true);
            if (number(FAN, 0) <= 0) write(FAN, "1");
        }
        write(key, temp(next));
        if (!pass && flag(SYNC)) write(PASS, temp(next));
    }

    private void onFan(int level) {
        if (!flag(POWER)) writeFlag(POWER, true);
        write(FAN, String.valueOf(level));
    }

    // ---- drawing ------------------------------------------------------------------------------

    /** Design units; everything below is scaled by the display density. */
    private static final float W = 760f;
    private static final float H = 216f;
    private static final float[] BTN_X = {235f, 330f, 425f, 520f};
    private static final float SEG_X0 = 76f;
    private static final float SEG_W = 64f;
    private static final float SEG_GAP = 8f;
    private static final float FAN_Y = 174f;
    private static final float LEFT_X = 95f;
    private static final float RIGHT_X = 665f;

    private static final int BG = 0xF20E161C;
    private static final int EDGE = 0xFF3B8F7A;
    private static final int LINE = 0xFF2B3A44;
    private static final int TEXT = 0xFFE8F1F5;
    private static final int DIM = 0xFF9FB3BF;
    private static final int OFF = 0xFF394650;
    private static final int GOOD = 0xFF3EE08A;
    private static final int COOL = 0xFF63D9E7;

    private final class Panel extends View {
        final float scale;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();

        Panel(Context c) {
            super(c);
            DisplayMetrics dm = c.getResources().getDisplayMetrics();
            scale = Math.max(1f, dm.density);
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(Math.round(W * scale), Math.round(H * scale));
        }

        private float u(float v) {
            return v * scale;
        }

        @Override
        protected void onDraw(Canvas c) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(BG);
            r.set(0, 0, u(W), u(H));
            c.drawRoundRect(r, u(18), u(18), p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(u(1.5f));
            p.setColor(EDGE);
            r.inset(u(0.75f), u(0.75f));
            c.drawRoundRect(r, u(18), u(18), p);

            boolean power = flag(POWER);
            temperature(c, LEFT_X, number(DRIVER, 22f), "MOTORISTA");
            temperature(c, RIGHT_X, number(PASS, 22f), "PASSAGEIRO");

            // Power, A/C, AUTO, SYNC.
            int on = power ? GOOD : DIM;
            drawPower(c, u(BTN_X[0]), u(46), on);
            drawSnow(c, u(BTN_X[1]), u(46), power && flag(AC) ? COOL : DIM);
            label(c, "A/C", BTN_X[1], 100, power && flag(AC) ? COOL : DIM);
            drawFan(c, u(BTN_X[2]), u(46), u(15), power && flag(AUTO) ? COOL : DIM, 0f);
            label(c, "AUTO", BTN_X[2], 100, power && flag(AUTO) ? COOL : DIM);
            drawLink(c, u(BTN_X[3]), u(46), power && flag(SYNC) ? COOL : DIM);
            label(c, "SYNC", BTN_X[3], 100, power && flag(SYNC) ? COOL : DIM);

            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(u(1f));
            p.setColor(LINE);
            c.drawLine(u(24), u(132), u(W - 24), u(132), p);

            // Fan level.
            drawFan(c, u(40), u(FAN_Y), u(11), DIM, 0f);
            int level = power ? Math.round(number(FAN, 0)) : 0;
            p.setStyle(Paint.Style.FILL);
            for (int i = 0; i < FAN_STEPS; i++) {
                float x = SEG_X0 + i * (SEG_W + SEG_GAP);
                p.setColor(i < level ? GOOD : OFF);
                r.set(u(x), u(FAN_Y - 7), u(x + SEG_W), u(FAN_Y + 7));
                c.drawRoundRect(r, u(4), u(4), p);
            }
            float bigX = SEG_X0 + FAN_STEPS * (SEG_W + SEG_GAP) - SEG_GAP + 40;
            drawFan(c, u(bigX), u(FAN_Y), u(18), TEXT, 0f);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(u(1f));
            p.setColor(LINE);
            c.drawLine(u(bigX + 48), u(FAN_Y - 24), u(bigX + 48), u(FAN_Y + 24), p);
            drawGear(c, u(bigX + 98), u(FAN_Y), u(17), DIM);
        }

        private void label(Canvas c, String text, float cx, float y, int color) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(u(15));
            c.drawText(text, u(cx), u(y), p);
        }

        private void temperature(Canvas c, float cx, float t, String caption) {
            p.setStyle(Paint.Style.FILL);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(DIM);
            p.setTextSize(u(13));
            c.drawText(caption, u(cx), u(22), p);
            p.setColor(TEXT);
            p.setTextSize(u(46));
            c.drawText(String.format(java.util.Locale.US, "%.1f°", t), u(cx), u(86), p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(u(3f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(DIM);
            // Chevrons.
            c.drawLine(u(cx - 14), u(34), u(cx), u(26), p);
            c.drawLine(u(cx), u(26), u(cx + 14), u(34), p);
            c.drawLine(u(cx - 14), u(102), u(cx), u(110), p);
            c.drawLine(u(cx), u(110), u(cx + 14), u(102), p);
        }

        private void drawPower(Canvas c, float cx, float cy, int color) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(u(3f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(color);
            r.set(cx - u(13), cy - u(11), cx + u(13), cy + u(15));
            c.drawArc(r, -60, 300, false, p);
            c.drawLine(cx, cy - u(16), cx, cy + u(2), p);
        }

        private void drawSnow(Canvas c, float cx, float cy, int color) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(u(3f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(color);
            for (int i = 0; i < 3; i++) {
                double a = Math.toRadians(90 + i * 60);
                float dx = (float) Math.cos(a) * u(15);
                float dy = (float) Math.sin(a) * u(15);
                c.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, p);
            }
        }

        private void drawLink(Canvas c, float cx, float cy, int color) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(u(3f));
            p.setColor(color);
            r.set(cx - u(17), cy - u(8), cx + u(3), cy + u(8));
            c.drawRoundRect(r, u(8), u(8), p);
            r.set(cx - u(3), cy - u(8), cx + u(17), cy + u(8));
            c.drawRoundRect(r, u(8), u(8), p);
        }

        private void drawFan(Canvas c, float cx, float cy, float radius, int color, float angle) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            for (int i = 0; i < 3; i++) {
                c.save();
                c.rotate(angle + i * 120f, cx, cy);
                r.set(cx - radius * 0.32f, cy - radius, cx + radius * 0.32f, cy - radius * 0.05f);
                c.drawOval(r, p);
                c.restore();
            }
            p.setColor(BG);
            c.drawCircle(cx, cy, radius * 0.16f, p);
        }

        private void drawGear(Canvas c, float cx, float cy, float radius, int color) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(u(3f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(color);
            c.drawCircle(cx, cy, radius * 0.58f, p);
            for (int i = 0; i < 8; i++) {
                double a = Math.toRadians(i * 45);
                float cs = (float) Math.cos(a);
                float sn = (float) Math.sin(a);
                c.drawLine(cx + cs * radius * 0.78f, cy + sn * radius * 0.78f,
                        cx + cs * radius, cy + sn * radius, p);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() != MotionEvent.ACTION_UP) return true;
            float x = e.getX() / scale;
            float y = e.getY() / scale;
            extend();
            if (y < 132f) {
                boolean up = y < 62f;
                if (Math.abs(x - LEFT_X) < 50f) {
                    onTemp(false, up ? 0.5f : -0.5f);
                } else if (Math.abs(x - RIGHT_X) < 50f) {
                    onTemp(true, up ? 0.5f : -0.5f);
                } else if (Math.abs(x - BTN_X[0]) < 45f) {
                    onPower();
                } else if (Math.abs(x - BTN_X[1]) < 45f) {
                    onAc();
                } else if (Math.abs(x - BTN_X[2]) < 45f) {
                    writeFlag(AUTO, !flag(AUTO));
                } else if (Math.abs(x - BTN_X[3]) < 45f) {
                    writeFlag(SYNC, !flag(SYNC));
                }
                return true;
            }
            float bigX = SEG_X0 + FAN_STEPS * (SEG_W + SEG_GAP) - SEG_GAP + 40;
            if (x > bigX + 70f) {
                hide();
                host.openNativeApp();
                return true;
            }
            if (x >= SEG_X0 - 4f && x <= SEG_X0 + FAN_STEPS * (SEG_W + SEG_GAP)) {
                int i = (int) ((x - SEG_X0) / (SEG_W + SEG_GAP));
                onFan(Math.max(1, Math.min(FAN_STEPS, i + 1)));
            }
            return true;
        }
    }
}
