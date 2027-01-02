package com.havalh6.viewer;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;

import br.com.redesurftank.havalshisuku.streams.StreamProtocol;

/**
 * The CÂMERA (360°) and MAPA widgets of the 1.0.3 launcher, natively. Impulse
 * draws the stream into a {@link StreamView} that fills the card; this class places it, keeps the
 * card's own text under it until frames flow, draws what the web card drew over the picture, and
 * follows the hub (MainActivity forwards it).
 *
 * <p>CÂMERA: a tap opens the quick menu (the three views and Gravações); until the first tap the
 * picture carries "Toque para as opções da câmera"; while CameraRecorder records, a slowly
 * blinking red dot sits top right. Rate: h6_streamFps (15, or 30 as "Fluidez alta").
 * MAPA: the Android Auto map, and while guiding the next turn over it (h6_mapTbtMode full / min /
 * off, h6_mapTbtModeSmall on a 1x1, h6_mapTbtPos t/b + l/c/r). While the stream is not live, a map
 * of where the car is, drawn by {@link #mapEngine} (h6_map3d = 0 keeps the text). All keys are the web ones, imported
 * by LegacyViewerSettings; native changes are saved under the same names without the prefix.
 */
final class NativePanelStream {
    static final String[] VARIANTS = {
            StreamProtocol.VARIANT_BIRDSEYE, StreamProtocol.VARIANT_CAMERA, StreamProtocol.VARIANT_FULL};
    static final String[] TBT_MODES = {"full", "min", "off"};
    static final String[] TBT_POSITIONS = {"tl", "tc", "tr", "bl", "bc", "br"};
    private static final String TAP_HINT = "Toque para as opções da câmera";
    private static final int MAP_FPS = 15;
    private static final int REC_RED = 0xffe0392c;
    private static final long POSITION_MS = 2_000L;

    /** What draws the idle map. */
    static NativeMapEngine.Factory mapEngine = NativeRouteMapEngine::new;

    /** Set by MainActivity once the hub client exists; null means no Impulse hub in this build. */
    private static ImpulseHubClient hub;
    /** Cards on screen (main thread). */
    private static final ArrayList<Card> cards = new ArrayList<>();
    private static boolean windowActive = true;
    private static final Handler main = new Handler(Looper.getMainLooper());
    /** Recording dot: CameraRecorder has no listener, so the cards look once a second. */
    private static final Runnable recTick = new Runnable() {
        @Override public void run() {
            boolean any = false;
            for (Card card : new ArrayList<>(cards)) {
                if (card.camera()) {
                    card.syncRecording();
                    any = true;
                }
            }
            if (any) main.postDelayed(this, 1000);
        }
    };

    private static boolean mapTicking;
    /** The idle map's clock: runs only while some MAPA card has no live stream to show. */
    private static final Runnable mapTick = new Runnable() {
        @Override public void run() {
            boolean any = false;
            for (Card card : new ArrayList<>(cards)) {
                if (!card.camera() && card.wantsIdleMap()) {
                    card.locate();
                    any = true;
                }
            }
            mapTicking = any;
            if (any) main.postDelayed(this, POSITION_MS);
        }
    };

    private NativePanelStream() {}

    static void setHub(ImpulseHubClient client) {
        hub = client;
        for (Card card : new ArrayList<>(cards)) card.refresh();
    }

    /** ImpulseHubClient.Listener.onStreamState, main thread. */
    static void onStreamState(String stream) {
        for (Card card : new ArrayList<>(cards)) {
            if (card.stream.equals(stream)) {
                if (card.view != null) card.view.sync();
                card.refresh();
            }
        }
    }

    /** ImpulseHubClient.Listener.onHubStatus, main thread. */
    static void onHubStatus(boolean ready) {
        for (Card card : new ArrayList<>(cards)) {
            if (card.view != null) {
                if (!ready) card.view.forget();
                card.view.sync();
            }
            card.refresh();
        }
    }

    /** Activity shown (true) or covered by a fullscreen app (false): Impulse stops drawing meanwhile. */
    static void setWindowActive(boolean on) {
        windowActive = on;
        for (Card card : new ArrayList<>(cards)) {
            if (card.view != null) card.view.setActive(on);
            if (!card.camera()) card.syncIdleMap();
        }
    }

    /** The camera rate changed in a hold menu: every camera card re-attaches at the new cap. */
    static void streamFpsChanged() {
        for (Card card : new ArrayList<>(cards)) {
            if (card.camera() && card.view != null) card.view.setMaxFps(streamFps(card.panel.ui.host));
        }
    }

    static void build(NativePanels.Panel p, NativeDesktopStore.Widget widget) {
        boolean camera = "camera".equals(p.type);
        String id = widget == null ? p.type : widget.id;
        int w = widget == null ? p.columns : widget.size.w;
        int h = widget == null ? p.rows : widget.size.h;
        p.setPadding(0, 0, 0, 0);
        Card card = new Card(p, camera ? StreamProtocol.STREAM_CAMERA : StreamProtocol.STREAM_MAP, id, w, h);
        p.body.addView(card.frame, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        if (camera) {
            p.setOnClickListener(v -> card.toggleMenu());
            p.setContentDescription("Câmera 360°. Toque para as opções");
        } else {
            p.watch(NativePanelNavigation.NAV, NativePanelNavigation.SESSION, NativePanelNavigation.PLACE);
            p.setOnClickListener(v -> p.ui.action("openNavigation"));
            p.setContentDescription("Mapa do Android Auto");
        }
        p.bind(card::refresh);
    }

    private static final class Card {
        final NativePanels.Panel panel;
        final NativePanels ui;
        final String stream;
        final String id;
        final int columns;
        final int rows;
        final FrameLayout frame;
        final TextView title;
        final TextView hint;
        StreamView view;
        // CÂMERA
        TextView tapHint;
        View recDot;
        ObjectAnimator recBlink;
        LinearLayout menu;
        // MAPA
        /** Holds the engine's View right above the card's text; null while there is no idle map. */
        FrameLayout idle;
        NativeMapEngine engine;
        boolean locating;
        FrameLayout tbt;
        LinearLayout tbtFull, tbtPill, tbtManeuver;
        NativePanelNavigationView.TurnIcon turn, pillTurn;
        TextView tbtDistance, tbtStreet, pillDistance, pillStreet, pillTrip;
        /** Restante, Tempo, Chegada: the value over its name. */
        final LinearLayout[] tbtMetrics = new LinearLayout[3];

        Card(NativePanels.Panel panel, String stream, String id, int columns, int rows) {
            this.panel = panel;
            this.ui = panel.ui;
            this.stream = stream;
            this.id = id;
            this.columns = columns;
            this.rows = rows;
            frame = new FrameLayout(ui.context);
            LinearLayout under = new LinearLayout(ui.context);
            under.setOrientation(LinearLayout.VERTICAL);
            under.setGravity(Gravity.CENTER);
            int pad = ui.dp(10);
            under.setPadding(pad, pad, pad, pad);
            title = panel.text("", columns >= 2 ? 13 : 11, true);
            title.setTypeface(Typeface.create(title.getTypeface(), Typeface.BOLD));
            title.setLetterSpacing(.08f);
            title.setGravity(Gravity.CENTER);
            hint = panel.text("", columns >= 2 ? 15 : 12, false);
            hint.setGravity(Gravity.CENTER);
            under.addView(title, new LinearLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-2, -2);
            hp.topMargin = ui.dp(4);
            under.addView(hint, hp);
            frame.addView(under, new FrameLayout.LayoutParams(-1, -1));
            if (camera()) buildCameraOverlays();
            else buildTurnCard();
            frame.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View v) {
                    if (!cards.contains(Card.this)) cards.add(Card.this);
                    ensureView();
                    refresh();
                    if (camera()) {
                        main.removeCallbacks(recTick);
                        main.post(recTick);
                    }
                }

                @Override public void onViewDetachedFromWindow(View v) {
                    cards.remove(Card.this);
                    if (recBlink != null) recBlink.cancel();
                    dropView();
                    dropIdleMap();
                }
            });
        }

        boolean camera() { return StreamProtocol.STREAM_CAMERA.equals(stream); }

        // ── overlays ────────────────────────────────────────────────────────

        private TextView pill(String text, float sp) {
            TextView t = new TextView(ui.context);
            t.setText(text);
            t.setTextSize(sp);
            t.setTextColor(0xffffffff);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setIncludeFontPadding(false);
            int hpad = ui.dp(10), vpad = ui.dp(6);
            t.setPadding(hpad, vpad, hpad, vpad);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xb3000000);
            bg.setCornerRadius(ui.dp(14));
            t.setBackground(bg);
            return t;
        }

        private void buildCameraOverlays() {
            tapHint = pill(TAP_HINT, columns >= 2 ? 12 : 10);
            FrameLayout.LayoutParams hl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            hl.bottomMargin = ui.dp(10);
            hl.leftMargin = hl.rightMargin = ui.dp(8);
            frame.addView(tapHint, hl);
            tapHint.setVisibility(View.GONE);

            recDot = new View(ui.context);
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(REC_RED);
            dot.setStroke(ui.dp(2), 0x66ffffff);
            recDot.setBackground(dot);
            int size = ui.dp(columns >= 2 ? 16 : 13);
            FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
            dl.topMargin = dl.rightMargin = ui.dp(10);
            frame.addView(recDot, dl);
            recDot.setVisibility(View.GONE);
            recDot.setContentDescription("Gravando");

            menu = new LinearLayout(ui.context);
            menu.setOrientation(LinearLayout.HORIZONTAL);
            menu.setGravity(Gravity.CENTER);
            int mp = ui.dp(6);
            menu.setPadding(mp, mp, mp, mp);
            GradientDrawable mbg = new GradientDrawable();
            mbg.setColor(0xcc0b1015);
            mbg.setCornerRadius(ui.dp(16));
            menu.setBackground(mbg);
            // Web parity: the camera options sit over the top-left corner (CSS applyStreamMenu),
            // not centered over the picture.
            FrameLayout.LayoutParams menuLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            int mm = ui.dp(10);
            menuLp.setMargins(mm, mm, mm, mm);
            frame.addView(menu, menuLp);
            menu.setVisibility(View.GONE);
            menu.setClickable(true);
        }

        private void fillMenu() {
            menu.removeAllViews();
            boolean narrow = columns < 2;
            String current = variant();
            for (String v : VARIANTS) {
                String label = narrow ? (StreamProtocol.VARIANT_FULL.equals(v) ? "Ambas" : label(v)) : label(v);
                addMenuButton(label, v.equals(current), () -> {
                    setVariant(v);
                    hideMenu();
                });
            }
            addMenuButton("● Gravações", false, () -> {
                hideMenu();
                ui.action("openRecordings");
            });
            addMenuButton("×", false, this::hideMenu);
        }

        private void addMenuButton(String label, boolean on, Runnable click) {
            TextView b = new TextView(ui.context);
            b.setText(label);
            b.setTextSize(columns >= 2 ? 13 : 11);
            b.setTextColor(on ? 0xff0b1015 : 0xffffffff);
            b.setGravity(Gravity.CENTER);
            b.setIncludeFontPadding(false);
            b.setSingleLine(true);
            int hpad = ui.dp(columns >= 2 ? 12 : 7);
            b.setPadding(hpad, 0, hpad, 0);
            b.setMinHeight(ui.dp(40));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(on ? 0xffffffff : 0x26ffffff);
            bg.setCornerRadius(ui.dp(12));
            b.setBackground(bg);
            b.setOnClickListener(v -> click.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, ui.dp(40));
            if (menu.getChildCount() > 0) lp.leftMargin = ui.dp(5);
            menu.addView(b, lp);
        }

        void toggleMenu() {
            markHintSeen();
            if (menu.getVisibility() == View.VISIBLE) {
                hideMenu();
                return;
            }
            fillMenu();
            menu.setVisibility(View.VISIBLE);
            refresh();
        }

        private void hideMenu() {
            if (menu != null) menu.setVisibility(View.GONE);
            refresh();
        }

        private void markHintSeen() {
            if (hintSeen(ui.host)) return;
            ui.host.put("cameraTapHintSeen", "1");
        }

        void syncRecording() {
            boolean on = CameraRecorder.get(ui.context).recording();
            if (recDot == null) return;
            if (on && recDot.getVisibility() != View.VISIBLE) {
                recDot.setVisibility(View.VISIBLE);
                recBlink = ObjectAnimator.ofFloat(recDot, View.ALPHA, 1f, .25f);
                recBlink.setDuration(900);
                recBlink.setRepeatMode(ValueAnimator.REVERSE);
                recBlink.setRepeatCount(ValueAnimator.INFINITE);
                recBlink.start();
            } else if (!on && recDot.getVisibility() == View.VISIBLE) {
                if (recBlink != null) recBlink.cancel();
                recBlink = null;
                recDot.setAlpha(1f);
                recDot.setVisibility(View.GONE);
            }
        }

        /**
         * The web card, same measures: the arrow over the distance on the left, the street and the
         * trip (Restante, Tempo, Chegada, each over its name) on the right. "Mínimo" is the web pill:
         * a small arrow, distance and street on one line, the trip under them.
         */
        private void buildTurnCard() {
            tbt = new FrameLayout(ui.context);
            float u = tbtScale();

            tbtFull = tbtBox(0xeb161e28, 20 * u);
            ((GradientDrawable) tbtFull.getBackground()).setStroke(Math.max(1, ui.dp(1)), 0x1fffffff);
            tbtFull.setPadding(ui.dp(20 * u), ui.dp(14 * u), ui.dp(24 * u), ui.dp(14 * u));
            tbtManeuver = new LinearLayout(ui.context);
            tbtManeuver.setOrientation(LinearLayout.VERTICAL);
            tbtManeuver.setGravity(Gravity.CENTER_HORIZONTAL);
            turn = new NativePanelNavigationView.TurnIcon(ui);
            tbtManeuver.addView(turn, new LinearLayout.LayoutParams(ui.dp(52 * u), ui.dp(52 * u)));
            tbtDistance = tbtText(22 * u, true);
            tbtManeuver.addView(tbtDistance, wrap(0, 4 * u));
            tbtFull.addView(tbtManeuver);
            LinearLayout words = new LinearLayout(ui.context);
            words.setOrientation(LinearLayout.VERTICAL);
            tbtStreet = tbtText(26 * u, true);
            words.addView(tbtStreet, wrap(0, 0));
            LinearLayout metrics = new LinearLayout(ui.context);
            String[] names = {"Restante", "Tempo", "Chegada"};
            for (int i = 0; i < names.length; i++) {
                LinearLayout metric = new LinearLayout(ui.context);
                metric.setOrientation(LinearLayout.VERTICAL);
                metric.addView(tbtText(22 * u, true));
                TextView name = tbtText(13 * u, false);
                name.setText(names[i]);
                name.setTextColor(0xffc7d1db);
                metric.addView(name);
                LinearLayout.LayoutParams ml = wrap(0, 0);
                ml.rightMargin = i < names.length - 1 ? ui.dp(24 * u) : 0;
                metrics.addView(metric, ml);
                tbtMetrics[i] = metric;
            }
            words.addView(metrics, wrap(0, 8 * u));
            tbtFull.addView(words, wrap(22 * u, 0));
            tbt.addView(tbtFull, new FrameLayout.LayoutParams(-2, -2));

            tbtPill = tbtBox(0xd90b1118, 18);
            tbtPill.setPadding(ui.dp(8), ui.dp(6), ui.dp(12), ui.dp(6));
            pillTurn = new NativePanelNavigationView.TurnIcon(ui);
            tbtPill.addView(pillTurn, new LinearLayout.LayoutParams(ui.dp(38), ui.dp(38)));
            LinearLayout lines = new LinearLayout(ui.context);
            lines.setOrientation(LinearLayout.VERTICAL);
            LinearLayout first = new LinearLayout(ui.context);
            first.setGravity(Gravity.CENTER_VERTICAL);
            pillDistance = tbtText(20, true);
            pillStreet = tbtText(16, false);
            first.addView(pillDistance, wrap(0, 0));
            first.addView(pillStreet, wrap(10, 0));
            lines.addView(first);
            pillTrip = tbtText(14, false);
            pillTrip.setAlpha(.8f);
            lines.addView(pillTrip, wrap(0, 3));
            tbtPill.addView(lines, wrap(8, 0));
            tbt.addView(tbtPill, new FrameLayout.LayoutParams(-2, -2));

            frame.addView(tbt, new FrameLayout.LayoutParams(-2, -2));
            tbt.setVisibility(View.GONE);
        }

        /** The full card is about 360 wide: on a one column map (1x2) it shrinks to fit. */
        private float tbtScale() { return columns >= 2 ? 1f : .62f; }

        private LinearLayout tbtBox(int color, float radius) {
            LinearLayout box = new LinearLayout(ui.context);
            box.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(color);
            bg.setCornerRadius(ui.dp(radius));
            box.setBackground(bg);
            return box;
        }

        private LinearLayout.LayoutParams wrap(float left, float top) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.leftMargin = ui.dp(left);
            lp.topMargin = ui.dp(top);
            return lp;
        }

        private TextView tbtText(float size, boolean bold) {
            TextView t = new TextView(ui.context);
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, size);
            t.setTextColor(0xffffffff);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setIncludeFontPadding(false);
            if (bold) t.setTypeface(Typeface.create(t.getTypeface(), Typeface.BOLD));
            return t;
        }

        private void tbtLine(TextView view, String text) {
            ui.text(view, text);
            view.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        }

        private static int textWidth(TextView view) {
            return (int) Math.ceil(view.getPaint().measureText(view.getText().toString()));
        }

        private void syncTurnCard(boolean live) {
            String mode = tbtMode(ui.host, columns, rows);
            NativePanelNavigation.Snapshot nav = ui.navigationSnapshot();
            boolean show = live && !"off".equals(mode) && nav.active
                    && !(nav.distance.isEmpty() && nav.street.isEmpty());
            tbt.setVisibility(show ? View.VISIBLE : View.GONE);
            if (!show) {
                turn.resetAnimation();
                pillTurn.resetAnimation();
                return;
            }
            boolean full = "full".equals(mode);
            tbtFull.setVisibility(full ? View.VISIBLE : View.GONE);
            tbtPill.setVisibility(full ? View.GONE : View.VISIBLE);
            int width = (frame.getWidth() > 0 ? frame.getWidth() : ui.dp(260 * columns)) - 2 * ui.dp(8);
            String[] trip = {nav.remaining, nav.duration, nav.eta};
            if (full) {
                float u = tbtScale();
                turn.update(nav.state);
                tbtLine(tbtDistance, nav.distance);
                tbtLine(tbtStreet, nav.street);
                int left = Math.max(ui.dp(52 * u), textWidth(tbtDistance));
                tbtStreet.setMaxWidth(Math.max(ui.dp(80), width - left - ui.dp(66 * u)));
                for (int i = 0; i < trip.length; i++) {
                    TextView value = (TextView) tbtMetrics[i].getChildAt(0);
                    ui.text(value, trip[i]);
                    if (i == 2) value.setTextColor(ui.accent());
                    tbtMetrics[i].setVisibility(trip[i].isEmpty() ? View.GONE : View.VISIBLE);
                }
            } else {
                pillTurn.update(nav.state);
                tbtLine(pillDistance, nav.distance);
                tbtLine(pillStreet, nav.street);
                StringBuilder line = new StringBuilder();
                for (int i = 0; i < trip.length; i++) {
                    if (trip[i].isEmpty()) continue;
                    if (line.length() > 0) line.append("  ·  ");
                    if (i == 2 && columns >= 2) line.append("chegada ");
                    line.append(trip[i]);
                }
                tbtLine(pillTrip, line.toString());
                int room = width - ui.dp(66);
                pillStreet.setMaxWidth(Math.max(ui.dp(40), room - textWidth(pillDistance) - ui.dp(10)));
                pillTrip.setMaxWidth(Math.max(ui.dp(80), room));
            }
            String pos = tbtPos(ui.host);
            int vertical = pos.charAt(0) == 'b' ? Gravity.BOTTOM : Gravity.TOP;
            int horizontal = pos.charAt(1) == 'c' ? Gravity.CENTER_HORIZONTAL
                    : pos.charAt(1) == 'r' ? Gravity.END : Gravity.START;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) tbt.getLayoutParams();
            int margin = ui.dp(8);
            if (lp.gravity != (vertical | horizontal) || lp.leftMargin != margin) {
                lp.gravity = vertical | horizontal;
                lp.leftMargin = lp.rightMargin = lp.topMargin = lp.bottomMargin = margin;
                tbt.setLayoutParams(lp);
            }
        }

        // ── stream view ─────────────────────────────────────────────────────

        private void ensureView() {
            if (view != null || hub == null) return;
            String variant = camera() ? variant() : StreamProtocol.VARIANT_FULL;
            // A TextureView picture: it clips to the card's rounded corners and fades in, and no
            // hole is punched through the board while the stream is not live.
            view = new StreamView(ui.context, hub, id, stream, variant,
                    camera() ? streamFps(ui.host) : MAP_FPS, false);
            view.setCornerRadius(ui.dp(18));
            view.setActive(windowActive);
            // Right above the card's own text and the idle map, under every overlay.
            frame.addView(view, idle == null ? 1 : 2, new FrameLayout.LayoutParams(-1, -1));
        }

        // ── idle map ────────────────────────────────────────────────────────

        boolean wantsIdleMap() {
            boolean ready = hub != null && hub.isReady();
            return windowActive && frame.isAttachedToWindow()
                    && NativeMapEngine.wanted(ready, ready ? hub.state(stream) : StreamProtocol.STATE_UNAVAILABLE,
                            ui.demo(), !"0".equals(pref(ui.host, "map3d", "1")));
        }

        /** Starts the clock, or takes the map down when the stream is back. */
        void syncIdleMap() {
            if (wantsIdleMap()) {
                if (mapTicking) return;
                mapTicking = true;
                main.post(mapTick);
            } else if (engine != null) {
                if (windowActive) dropIdleMap();
                else engine.setActive(false);
            }
        }

        void locate() {
            boolean shown = frame.getGlobalVisibleRect(new android.graphics.Rect());
            if (engine != null) engine.setActive(shown);
            if (!shown || locating) return;
            locating = true;
            ui.worker(ui.host::location, fix -> {
                locating = false;
                if (fix == null || !wantsIdleMap()) return;
                if (engine == null) addIdleMap();
                engine.setPosition(fix.getLatitude(), fix.getLongitude(),
                        fix.hasBearing() ? fix.getBearing() : Float.NaN);
            });
        }

        private void addIdleMap() {
            engine = mapEngine.create(ui.context);
            // Not interactive, as in 1.0.3: a touch goes on to the card, a swipe to the desktop.
            idle = new FrameLayout(ui.context) {
                @Override public boolean onInterceptTouchEvent(android.view.MotionEvent event) { return true; }
            };
            // Disabled, so NativeDesktopView does not take the map for something that scrolls.
            idle.setEnabled(false);
            idle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            GradientDrawable clip = new GradientDrawable();
            clip.setCornerRadius(ui.dp(18));
            idle.setBackground(clip);
            idle.setClipToOutline(true);
            idle.addView(engine.view(), new FrameLayout.LayoutParams(-1, -1));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            lp.topMargin = lp.leftMargin = lp.rightMargin = ui.dp(8);
            idle.addView(pill(idleHint(), columns >= 2 ? 12 : 10), lp);
            frame.addView(idle, 1, new FrameLayout.LayoutParams(-1, -1));
        }

        private void dropIdleMap() {
            if (engine == null) return;
            frame.removeView(idle);
            engine.release();
            engine = null;
            idle = null;
        }

        private String idleHint() { return columns >= 2 ? "Sem navegação ativa" : "Sem rota"; }

        private void dropView() {
            if (view == null) return;
            view.release();
            frame.removeView(view);
            view = null;
        }

        void refresh() {
            if (hub != null && view == null && frame.isAttachedToWindow()) ensureView();
            boolean ready = hub != null && hub.isReady();
            int state = ready ? hub.state(stream) : StreamProtocol.STATE_UNAVAILABLE;
            boolean live = state == StreamProtocol.STATE_LIVE;
            if (camera()) {
                title.setText(label(variant()).toUpperCase(java.util.Locale.ROOT));
                hint.setText(!ready ? "Requer Impulse atualizado"
                        : live ? "" : state == StreamProtocol.STATE_AVAILABLE ? "Conectando…" : "Câmera indisponível");
                boolean menuOpen = menu.getVisibility() == View.VISIBLE;
                tapHint.setVisibility(live && !menuOpen && !hintSeen(ui.host) ? View.VISIBLE : View.GONE);
                syncRecording();
            } else {
                title.setText("MAPA");
                hint.setText(!ready ? "Requer Impulse atualizado"
                        : live ? "" : idleHint());
                syncTurnCard(live);
                syncIdleMap();
            }
        }

        void setVariant(String next) {
            JSONObject saved = savedVariants(ui.host);
            try {
                saved.put(id, next);
            } catch (JSONException ignored) {}
            ui.host.put("cameraVariants", saved.toString());
            if (view != null) view.setVariant(next);
            refresh();
        }

        /** The web rule: the saved choice, else by width (1 column 360°, 2 câmera, 3+ both). */
        String variant() {
            String saved = savedVariants(ui.host).optString(id, "");
            for (String v : VARIANTS) if (v.equals(saved)) return v;
            return columns >= 3 ? StreamProtocol.VARIANT_FULL
                    : columns >= 2 ? StreamProtocol.VARIANT_CAMERA : StreamProtocol.VARIANT_BIRDSEYE;
        }
    }

    // ── preferences (web keys first, native overrides) ─────────────────────

    private static String pref(NativePanels.Host host, String name, String fallback) {
        String value = host.pref(name, "");
        if (value.isEmpty()) value = host.legacyPreference("h6_" + name, "");
        return value.isEmpty() ? fallback : value;
    }

    private static JSONObject savedVariants(NativePanels.Host host) {
        String raw = pref(host, "cameraVariants", "");
        try {
            return raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    static boolean hintSeen(NativePanels.Host host) {
        return "1".equals(pref(host, "cameraTapHintSeen", "0"));
    }

    /** h6_streamFps: 15 by default, 30 as "Fluidez alta" (Impulse caps it at 30). */
    static int streamFps(NativePanels.Host host) {
        try {
            int fps = Integer.parseInt(pref(host, "streamFps", "15").trim());
            return fps >= 30 ? 30 : 15;
        } catch (NumberFormatException e) {
            return 15;
        }
    }

    static void setStreamFps(NativePanels.Host host, int fps) {
        host.put("streamFps", String.valueOf(fps >= 30 ? 30 : 15));
        streamFpsChanged();
    }

    /** A 1x1 MAPA has its own choice, Não or Mínimo only (default Mínimo); bigger ones default Completo. */
    static String tbtMode(NativePanels.Host host, int columns, int rows) {
        boolean small = columns <= 1 && rows <= 1;
        String mode = pref(host, small ? "mapTbtModeSmall" : "mapTbtMode", small ? "min" : "full");
        if (small && "full".equals(mode)) mode = "min";
        for (String m : TBT_MODES) if (m.equals(mode)) return m;
        return small ? "min" : "full";
    }

    static void setTbtMode(NativePanels.Host host, int columns, int rows, String mode) {
        boolean small = columns <= 1 && rows <= 1;
        host.put(small ? "mapTbtModeSmall" : "mapTbtMode", mode);
        refreshAll();
    }

    static String tbtPos(NativePanels.Host host) {
        String pos = pref(host, "mapTbtPos", "tl");
        return pos.matches("^[tb][lcr]$") ? pos : "tl";
    }

    static void setTbtPos(NativePanels.Host host, String pos) {
        host.put("mapTbtPos", pos);
        refreshAll();
    }

    static String tbtModeLabel(String mode) {
        return "full".equals(mode) ? "Completo" : "min".equals(mode) ? "Mínimo" : "Não";
    }

    static String tbtPosLabel(String pos) {
        String v = pos.charAt(0) == 'b' ? "embaixo" : "em cima";
        String h = pos.charAt(1) == 'c' ? "no centro" : pos.charAt(1) == 'r' ? "à direita" : "à esquerda";
        return v + ", " + h;
    }

    private static void refreshAll() {
        for (Card card : new ArrayList<>(cards)) card.refresh();
    }

    static String label(String variant) {
        if (StreamProtocol.VARIANT_BIRDSEYE.equals(variant)) return "360°";
        if (StreamProtocol.VARIANT_CAMERA.equals(variant)) return "Câmera";
        return "360° + câmera";
    }
}
