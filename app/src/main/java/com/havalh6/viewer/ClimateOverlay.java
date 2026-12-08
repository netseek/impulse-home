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
    private static final float H = 168f;
    /** Temperature wheels run the full height at both edges; the controls sit between them. */
    private static final float ZONE_W = 170f;
    private static final float LEFT_X = 85f;
    private static final float RIGHT_X = 675f;
    private static final float[] BTN_X = {212f, 296f, 380f, 464f, 548f};
    private static final float SEG_X0 = 238f;
    private static final float SEG_W = 36f;
    private static final float SEG_GAP = 6f;
    private static final float FAN_Y = 130f;

    private static final int BG = 0xF20E161C;
    private static final int EDGE = 0xFF6B757D;
    private static final int LINE = 0xFF2B3A44;
    private static final int TEXT = 0xFFE8F1F5;
    private static final int DIM = 0xFF9FB3BF;
    private static final int OFF = 0xFF394650;
    /** Everything but power while the climate is off. */
    private static final int DISABLED = 0xFF4E5A63;
    private static final int GOOD = 0xFF3EE08A;
    private static final int COOL = 0xFF63D9E7;

    private final class Panel extends View {
        final float scale;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final android.graphics.Rect digit = new android.graphics.Rect();
        /** Tall and thin: Roboto Thin for the values, condensed light for the small text. */
        private final Typeface thin = Typeface.create("sans-serif-thin", Typeface.NORMAL);
        private final Typeface narrow = Typeface.create("sans-serif-condensed-light", Typeface.NORMAL);
        private final android.graphics.drawable.Drawable icPower;
        private final android.graphics.drawable.Drawable icAc;
        private final android.graphics.drawable.Drawable icFan;
        private final android.graphics.drawable.Drawable icLink;
        private final android.graphics.drawable.Drawable icGear;

        Panel(Context c) {
            super(c);
            DisplayMetrics dm = c.getResources().getDisplayMetrics();
            scale = Math.max(1f, dm.density);
            // The same icon paths as the page's A/C popup.
            icPower = c.getDrawable(R.drawable.ic_clim_power).mutate();
            icAc = c.getDrawable(R.drawable.ic_clim_ac).mutate();
            icFan = c.getDrawable(R.drawable.ic_clim_fan).mutate();
            icLink = c.getDrawable(R.drawable.ic_clim_link).mutate();
            icGear = c.getDrawable(R.drawable.ic_clim_gear).mutate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(Math.round(W * scale), Math.round(H * scale));
        }

        private float u(float v) {
            return v * scale;
        }

        private void icon(Canvas c, android.graphics.drawable.Drawable d, float cx, float cy,
                float size, int color) {
            d.setTint(color);
            int s = Math.round(u(size));
            int x = Math.round(cx - s / 2f);
            int y = Math.round(cy - s / 2f);
            d.setBounds(x, y, x + s, y + s);
            d.draw(c);
        }

        private void line(Canvas c, float x1, float y1, float x2, float y2) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(u(1f));
            p.setColor(LINE);
            c.drawLine(u(x1), u(y1), u(x2), u(y2), p);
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
            zone(c, LEFT_X, number(DRIVER, 22f));
            zone(c, RIGHT_X, number(PASS, 22f));
            line(c, ZONE_W, 18, ZONE_W, H - 18);
            line(c, W - ZONE_W, 18, W - ZONE_W, H - 18);

            // Power, A/C, AUTO, SYNC and the car's own app: the page's glyphs, a bar under the
            // ones that are on.
            boolean ac = power && flag(AC);
            boolean auto = power && flag(AUTO);
            boolean sync = power && flag(SYNC);
            int idle = power ? DIM : DISABLED;
            icon(c, icPower, u(BTN_X[0]), u(38), 34, power ? GOOD : DIM);
            bar(c, BTN_X[0], power ? GOOD : 0);
            icon(c, icAc, u(BTN_X[1]), u(38), 34, ac ? COOL : idle);
            bar(c, BTN_X[1], ac ? COOL : 0);
            icon(c, icFan, u(BTN_X[2]), u(29), 26, auto ? COOL : idle);
            label(c, "AUTO", BTN_X[2], 58, auto ? COOL : idle);
            bar(c, BTN_X[2], auto ? COOL : 0);
            icon(c, icLink, u(BTN_X[3]), u(29), 26, sync ? COOL : idle);
            label(c, "SYNC", BTN_X[3], 58, sync ? COOL : idle);
            bar(c, BTN_X[3], sync ? COOL : 0);
            icon(c, icGear, u(BTN_X[4]), u(29), 28, idle);
            label(c, "OEM", BTN_X[4], 58, idle);

            line(c, ZONE_W + 20, 86, W - ZONE_W - 20, 86);

            // Fan level: the page's small and large fan, 19 and 30 px there.
            icon(c, icFan, u(ZONE_W + 36), u(FAN_Y), 26, idle);
            int level = power ? Math.round(number(FAN, 0)) : 0;
            p.setStyle(Paint.Style.FILL);
            for (int i = 0; i < FAN_STEPS; i++) {
                float x = SEG_X0 + i * (SEG_W + SEG_GAP);
                p.setColor(i < level ? GOOD : OFF);
                r.set(u(x), u(FAN_Y - 7), u(x + SEG_W), u(FAN_Y + 7));
                c.drawRoundRect(r, u(4), u(4), p);
            }
            icon(c, icFan, u(W - ZONE_W - 36), u(FAN_Y), 40, idle);
        }

        private void bar(Canvas c, float cx, int color) {
            if (color == 0) return;
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            r.set(u(cx - 9), u(70), u(cx + 9), u(73));
            c.drawRoundRect(r, u(2), u(2), p);
        }

        private void label(Canvas c, String text, float cx, float y, int color) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(color);
            p.setTypeface(narrow);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTextSize(u(18));
            c.drawText(text, u(cx), u(y), p);
        }

        private String shown(float t) {
            return Math.abs(t - Math.round(t)) < 0.05f
                    ? String.valueOf(Math.round(t)) + "\u00B0"
                    : String.format(java.util.Locale.US, "%.1f\u00B0", t);
        }

        /** Draws {@code text} with its digits centred vertically on {@code middle}. */
        private void centred(Canvas c, String text, float cx, float middle, float size) {
            p.setTextSize(u(size));
            p.getTextBounds("0", 0, 1, digit);
            c.drawText(text, u(cx), u(middle) + digit.height() / 2f, p);
        }

        /** The page's wheel at an edge, full height: neighbours above and below the value. */
        private void zone(Canvas c, float cx, float t) {
            float middle = H / 2f;
            float step = 55f;
            float tx = cx - 8f;
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(narrow);
            p.setColor(DIM);
            centred(c, String.format(java.util.Locale.US, "%.1f°", Math.min(T_MAX, t + 0.5f)), tx, middle - step, 28);
            centred(c, String.format(java.util.Locale.US, "%.1f°", Math.max(T_MIN, t - 0.5f)), tx, middle + step, 28);
            p.setColor(TEXT);
            p.setTypeface(thin);
            p.setTextScaleX(0.82f);
            centred(c, shown(t), tx, middle, 76);
            p.setTextScaleX(1f);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(u(2f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(DIM);
            float up = middle - step;
            float down = middle + step;
            c.drawLine(u(cx + 40), u(up + 3), u(cx + 47), u(up - 3), p);
            c.drawLine(u(cx + 47), u(up - 3), u(cx + 54), u(up + 3), p);
            c.drawLine(u(cx + 40), u(down - 3), u(cx + 47), u(down + 3), p);
            c.drawLine(u(cx + 47), u(down + 3), u(cx + 54), u(down - 3), p);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() != MotionEvent.ACTION_UP) return true;
            float x = e.getX() / scale;
            float y = e.getY() / scale;
            extend();
            if (x < ZONE_W || x > W - ZONE_W) {
                onTemp(x > W / 2f, y < H / 2f ? 0.5f : -0.5f);
                return true;
            }
            if (y < 86f) {
                int best = -1;
                for (int i = 0; i < BTN_X.length; i++) {
                    if (Math.abs(x - BTN_X[i]) < 42f) best = i;
                }
                if (best == 0) onPower();
                else if (best == 1) onAc();
                else if (best == 2) writeFlag(AUTO, !flag(AUTO));
                else if (best == 3) writeFlag(SYNC, !flag(SYNC));
                else if (best == 4) {
                    hide();
                    host.openNativeApp();
                }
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
