package com.havalh6.viewer;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.function.Consumer;

/**
 * The camera's recordings screen, the native twin of the web's hv-studio recordings tab. Two
 * columns on one dark sheet: on the left GRAVAÇÃO / DESTINO / QUALIDADE / MANTER POR / ESPAÇO
 * MÁXIMO with the disk bar; on the right the GRAVAÇÕES list with play, length, size,
 * ★ and delete. It reads and drives {@link CameraRecorder},
 * the same engine the web talks to. Labels and notes are the web's, word for word. The cloud tile and
 * marks come with the cloud part of the plan.
 */
final class NativeRecordingStudio {
    private static final int SCRIM = 0xB3000000;
    private static final int SHEET = 0xF2101520;
    private static final int ACCENT = 0xFF4FD6E8;
    private static final int TEXT = 0xFFF5F7FA;
    private static final int SECOND = 0xFFC7D1DB;
    private static final int TERTIARY = 0xFFAAB7C4;
    private static final int LINE = 0x1AFFFFFF;
    private static final int CHIP = 0x14FFFFFF;
    private static final int DANGER = 0xFFE5484D;
    private static final long ASK_MS = 4000L;

    private static final int[] DAYS = {1, 3, 7, 14, 30, 0};
    private static final int[] MBS = {512, 1024, 2048, 0};

    private final Activity act;
    private final Consumer<String> onPlay;
    private final float d;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService io = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final FrameLayout overlay;
    private LinearLayout leftCol, rightCol;
    private boolean closed;
    private String askId = "";
    private long askUntil;
    /** What the columns show now, to redraw only on a change. */
    private String drawn = "";

    static void open(Activity a, Consumer<String> onPlay) {
        if (a == null) return;
        new NativeRecordingStudio(a, onPlay);
    }

    private NativeRecordingStudio(Activity a, Consumer<String> onPlay) {
        this.act = a;
        this.onPlay = onPlay;
        this.d = a.getResources().getDisplayMetrics().density;

        overlay = new FrameLayout(a);
        overlay.setBackgroundColor(SCRIM);
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> close());

        LinearLayout sheet = new LinearLayout(a);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setClickable(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(SHEET);
        bg.setCornerRadius(dp(22));
        bg.setStroke(dp(1), LINE);
        sheet.setBackground(bg);
        sheet.setPadding(dp(26), dp(20), dp(26), dp(22));

        sheet.addView(head());

        LinearLayout cols = new LinearLayout(a);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        leftCol = column();
        rightCol = column();
        cols.addView(scroll(leftCol), new LinearLayout.LayoutParams(0, -1, 1f));
        View div = new View(a);
        div.setBackgroundColor(LINE);
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(1), -1);
        dl.setMargins(dp(18), dp(4), dp(18), dp(4));
        cols.addView(div, dl);
        cols.addView(scroll(rightCol), new LinearLayout.LayoutParams(0, -1, 1f));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, 0, 1f);
        cl.topMargin = dp(12);
        sheet.addView(cols, cl);

        int w = act.getResources().getDisplayMetrics().widthPixels;
        int height = act.getResources().getDisplayMetrics().heightPixels;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                Math.min(dp(1320), w - dp(120)), Math.min(dp(640), height - dp(48)), Gravity.CENTER);
        overlay.addView(sheet, lp);
        root().addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        tick();
    }

    private ScrollView scroll(View child) {
        ScrollView s = new ScrollView(act);
        s.setVerticalScrollBarEnabled(true);
        s.addView(child, new FrameLayout.LayoutParams(-1, -2));
        return s;
    }

    private LinearLayout column() {
        LinearLayout c = new LinearLayout(act);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(0, 0, dp(6), 0);
        return c;
    }

    private View head() {
        FrameLayout bar = new FrameLayout(act);
        TextView title = new TextView(act);
        title.setText("Gravações da câmera");
        title.setTextColor(TEXT);
        title.setTextSize(22);
        title.setTypeface(Typeface.create(title.getTypeface(), Typeface.BOLD));
        bar.addView(title, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL | Gravity.START));

        TextView x = new TextView(act);
        x.setText("×");
        x.setTextColor(SECOND);
        x.setTextSize(26);
        x.setGravity(Gravity.CENTER);
        x.setOnClickListener(v -> close());
        int s = dp(42);
        bar.addView(x, new FrameLayout.LayoutParams(s, s, Gravity.CENTER_VERTICAL | Gravity.END));
        return bar;
    }

    /** Every 0.8 s, and right after an action through {@link #rebuild}. */
    private void tick() {
        if (closed) return;
        rebuild();
        h.postDelayed(this::tick, 800);
    }

    /**
     * Reads the recorder off the main thread (listJson scans the files) and redraws only what
     * changed: replacing the views on every tick would drop a tap that is halfway through.
     */
    private void rebuild() {
        if (closed) return;
        io.execute(() -> {
            CameraRecorder rec = CameraRecorder.get(act);
            final JSONObject st = parse(rec.stateJson());
            final JSONObject list = parse(rec.listJson());
            h.post(() -> {
                if (closed) return;
                String asking = android.os.SystemClock.elapsedRealtime() < askUntil ? askId : "";
                String next = st + "|" + list + "|" + asking;
                if (next.equals(drawn)) return;
                drawn = next;
                buildLeft(st, list);
                buildRight(list);
            });
        });
    }

    private static JSONObject parse(String json) {
        try {
            return new JSONObject(json == null ? "{}" : json);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    // ── Left: settings ──

    private void buildLeft(JSONObject st, JSONObject list) {
        leftCol.removeAllViews();
        String mode = st.optString("mode", "manual");
        String state = st.optString("state", "idle");
        boolean on = "recording".equals(state) || "starting".equals(state);

        leftCol.addView(label("GRAVAÇÃO DA CÂMERA", false));
        FlowLayout modes = flow();
        modes.addView(chip("Manual", "manual".equals(mode), () -> policy("mode", "manual")));
        modes.addView(chip("Automática", "trip".equals(mode), () -> policy("mode", "trip")));
        leftCol.addView(modes);
        leftCol.addView(note(statusText(st)));
        TextView toggle = solid(on ? "Parar" : "Gravar agora", () -> {
            CameraRecorder.get(act).setRecording(!on);
            rebuild();
        });
        LinearLayout.LayoutParams tl = (LinearLayout.LayoutParams) toggle.getLayoutParams();
        tl.setMarginStart(0);
        leftCol.addView(toggle);

        // DESTINO
        leftCol.addView(label("DESTINO", true));
        JSONObject car = list.optJSONObject("car");
        JSONObject usb = list.optJSONObject("usb");
        String dest = "usb".equals(st.optString("dest")) ? "usb" : "car";
        boolean running = "running".equals(st.optString("move"));
        FlowLayout dests = flow();
        dests.addView(destTile("Memória do carro", sub(car), "car".equals(dest), running,
                () -> setDest("car")));
        String usbLabel = usb != null && usb.optString("label", "").length() > 0
                ? (usb.optString("label").toLowerCase().contains("usb") ? usb.optString("label") : "USB · " + usb.optString("label"))
                : "USB";
        dests.addView(destTile(usbLabel, usb != null ? sub(usb) : "USB não detectado",
                "usb".equals(dest), usb == null || running, () -> setDest("usb")));
        leftCol.addView(dests);

        String moveText = moveText(st, car, usb, dest, running);
        if (!moveText.isEmpty()) leftCol.addView(note(moveText));

        leftCol.addView(note("A memória do carro é limitada; prefira um USB."));
        JSONObject disk = ("usb".equals(dest) && usb != null) ? usb : car;
        leftCol.addView(diskBar(disk));
        long total = disk == null ? 0 : disk.optLong("total");
        long free = disk == null ? 0 : disk.optLong("free");
        long ours = disk == null ? 0 : disk.optLong("ours");
        long other = Math.max(0, total - free - ours);
        String diskPrefix = ("usb".equals(dest) && usb == null) ? "Sem o USB, grava na memória do carro. " : "";
        leftCol.addView(note(diskPrefix + "Gravações " + bytes(ours) + " · outros " + bytes(other) + " · livre " + bytes(free)));

        // QUALIDADE
        leftCol.addView(label("QUALIDADE", true));
        String q = st.optString("quality", "normal");
        FlowLayout quals = flow();
        quals.addView(chip("Normal", "normal".equals(q), () -> policy("quality", "normal")));
        quals.addView(chip("Alta", "high".equals(q), () -> policy("quality", "high")));
        leftCol.addView(quals);
        String codec = st.optString("codec", "");
        String qNote = "high".equals(q)
                ? "Alta: imagem inteira (1760×720), cerca de 0,8 GB por hora."
                : "Normal: metade da imagem (864×352), cerca de 0,2 GB por hora.";
        if (!codec.isEmpty()) qNote += " Gravando em " + codec + ".";
        leftCol.addView(note(qNote));

        // MANTER POR
        leftCol.addView(label("MANTER POR", true));
        int maxDays = st.optInt("maxDays", 7);
        FlowLayout days = flow();
        for (int dChoice : DAYS) {
            final int dd = dChoice;
            String lbl = dd == 0 ? "Sem limite" : dd == 1 ? "1 dia" : dd + " dias";
            days.addView(chip(lbl, maxDays == dd, () -> policyInt("maxDays", dd)));
        }
        leftCol.addView(days);

        // ESPAÇO MÁXIMO
        leftCol.addView(label("ESPAÇO MÁXIMO", true));
        int maxMb = st.optInt("maxMb", 2048);
        FlowLayout mbs = flow();
        for (int mbChoice : MBS) {
            final int mb = mbChoice;
            String lbl = mb == 0 ? "Sem limite" : gbLabel(mb);
            mbs.addView(chip(lbl, maxMb == mb, () -> policyInt("maxMb", mb)));
        }
        leftCol.addView(mbs);
        String spaceNote = maxMb == 0
                ? (maxDays == 0 ? "Sem limite de dias nem de espaço: as mais antigas saem só quando restar 1 GB livre."
                        : "Sem limite: as mais antigas saem só quando restar 1 GB livre.")
                : "Usando " + bytes(list.optLong("usedBytes")) + " de " + bytes((long) maxMb * 1024 * 1024) + ". As mais antigas saem primeiro.";
        leftCol.addView(note(spaceNote));

        String privacy = ("usb".equals(dest) && usb != null)
                ? "Novas gravações vão para o USB, na pasta Android/data/com.havalh6.viewer/files/recordings. Desinstalar o app apaga essa pasta."
                : "Novas gravações vão para a memória do carro, na pasta HavalH6Viewer/recordings.";
        privacy += " As salvas (★) não são apagadas automaticamente.";
        leftCol.addView(note(privacy));
    }

    // ── Right: the list ──

    private void buildRight(JSONObject list) {
        rightCol.removeAllViews();
        rightCol.addView(label("GRAVAÇÕES", false));
        JSONArray items = list.optJSONArray("recordings");
        if (items == null || items.length() == 0) {
            rightCol.addView(note("Nenhuma gravação ainda."));
            return;
        }
        for (int i = 0; i < items.length(); i++) {
            JSONObject c = items.optJSONObject(i);
            if (c != null) rightCol.addView(row(c));
        }
    }

    private View row(JSONObject c) {
        final String id = c.optString("id");
        long start = c.optLong("start"), end = c.optLong("end");
        boolean live = c.optBoolean("live");
        boolean kept = c.optBoolean("kept");
        boolean usb = c.optBoolean("usb");

        LinearLayout r = new LinearLayout(act);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(7), 0, dp(7));

        TextView play = new TextView(act);
        play.setText("▶  " + when(start, end) + (live ? "   ● gravando" : ""));
        play.setTextColor(live ? ACCENT : TEXT);
        play.setTextSize(17);
        play.setMaxLines(1);
        play.setOnClickListener(v -> { if (onPlay != null) onPlay.accept(id); });
        r.addView(play, new LinearLayout.LayoutParams(0, -2, 1f));

        r.addView(meta(len(end - start)));
        r.addView(meta((usb ? "USB " : "") + bytes(c.optLong("bytes"))));

        TextView star = iconBtn("★", kept ? ACCENT : TERTIARY, () -> keep(id, !kept));
        r.addView(star);

        boolean asking = id.equals(askId) && android.os.SystemClock.elapsedRealtime() < askUntil;
        TextView del = iconBtn(asking ? "APAGAR?" : "✕", asking ? DANGER : TERTIARY, () -> delete(id));
        r.addView(del);
        return r;
    }

    // ── Actions ──

    private void policy(String key, String value) {
        try {
            CameraRecorder.get(act).setPolicy(new JSONObject().put(key, value).toString());
        } catch (Exception ignored) {
        }
        rebuild();
    }

    private void policyInt(String key, int value) {
        try {
            CameraRecorder.get(act).setPolicy(new JSONObject().put(key, value).toString());
        } catch (Exception ignored) {
        }
        rebuild();
    }

    private void setDest(String dest) {
        policy("dest", dest);
    }

    private void keep(String id, boolean on) {
        CameraRecorder.get(act).keep(id, on);
        rebuild();
    }

    private void delete(String id) {
        if (!id.equals(askId) || android.os.SystemClock.elapsedRealtime() >= askUntil) {
            askId = id;
            askUntil = android.os.SystemClock.elapsedRealtime() + ASK_MS;
            rebuild();
            return;
        }
        askId = "";
        CameraRecorder.get(act).delete(id);
        rebuild();
    }

    // ── Text (web parity) ──

    private String statusText(JSONObject st) {
        String state = st.optString("state");
        if ("recording".equals(state)) {
            long since = st.optLong("since");
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.setTimeInMillis(since > 0 ? since : System.currentTimeMillis());
            return "Gravando desde " + two(cal.get(java.util.Calendar.HOUR_OF_DAY)) + ":" + two(cal.get(java.util.Calendar.MINUTE)) + ".";
        }
        if ("starting".equals(state)) return "Iniciando a gravação…";
        String error = st.optString("error");
        switch (error) {
            case "permission": return "Sem permissão de armazenamento: conceda-a ao Impulse Launcher e tente de novo.";
            case "waiting": return "Aguardando a câmera.";
            case "encoder": return "O codificador de vídeo falhou; tentando de novo.";
            case "storage": return "Não foi possível criar a pasta de gravações.";
            default:
                return "trip".equals(st.optString("mode"))
                        ? "Grava sozinha com o câmbio fora do P e para 20 s depois de voltar ao P."
                        : "Grava só quando você tocar em Gravar agora.";
        }
    }

    private String moveText(JSONObject st, JSONObject car, JSONObject usb, String dest, boolean running) {
        if (running) {
            int done = st.optInt("moveDone"), total = st.optInt("moveTotal");
            int pct = total > 0 ? Math.round(done * 100f / total) : 0;
            return "Movendo para o USB… " + pct + " % (" + bytes(st.optLong("moveDone")) + " de " + bytes(st.optLong("moveTotal")) + "). Não retire o USB.";
        }
        String move = st.optString("move");
        if ("done".equals(move)) return "Gravações movidas para o USB.";
        if ("failed".equals(move)) return "Não foi possível mover tudo. O que faltou continua na memória do carro.";
        return "";
    }

    private String sub(JSONObject disk) {
        if (disk == null) return "";
        return bytes(disk.optLong("free")) + " livres de " + bytes(disk.optLong("total"));
    }

    private static String when(long start, long end) {
        java.util.Calendar a = java.util.Calendar.getInstance();
        a.setTimeInMillis(start);
        java.util.Calendar z = java.util.Calendar.getInstance();
        z.setTimeInMillis(end);
        return two(a.get(java.util.Calendar.DAY_OF_MONTH)) + "/" + two(a.get(java.util.Calendar.MONTH) + 1)
                + " · " + two(a.get(java.util.Calendar.HOUR_OF_DAY)) + ":" + two(a.get(java.util.Calendar.MINUTE))
                + " – " + two(z.get(java.util.Calendar.HOUR_OF_DAY)) + ":" + two(z.get(java.util.Calendar.MINUTE));
    }

    private static String len(long ms) {
        long s = Math.max(0, Math.round(ms / 1000f));
        if (s < 60) return s + " s";
        long m = Math.round(s / 60f);
        return m < 60 ? m + " min" : (m / 60) + " h " + two((int) (m % 60));
    }

    private static String bytes(long n) {
        if (n >= 1024L * 1024 * 1024) {
            double g = n / (1024d * 1024 * 1024);
            return String.format(java.util.Locale.US, "%.1f", g).replace('.', ',') + " GB";
        }
        return Math.max(0, Math.round(n / (1024f * 1024))) + " MB";
    }

    private static String gbLabel(int mb) {
        double g = mb / 1024d;
        String s = (g == Math.floor(g)) ? String.valueOf((int) g) : String.valueOf(g);
        return s.replace('.', ',') + " GB";
    }

    private static String two(int n) {
        return n < 10 ? "0" + n : String.valueOf(n);
    }

    // ── Pieces ──

    private TextView label(String text, boolean spaced) {
        TextView t = new TextView(act);
        t.setText(text);
        t.setTextColor(TERTIARY);
        t.setTextSize(13);
        t.setLetterSpacing(0.08f);
        t.setTypeface(Typeface.create(t.getTypeface(), Typeface.BOLD));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(spaced ? 18 : 2);
        lp.bottomMargin = dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    private TextView note(String text) {
        TextView t = new TextView(act);
        t.setText(text);
        t.setTextColor(TERTIARY);
        t.setTextSize(14);
        t.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    private TextView meta(String text) {
        TextView t = new TextView(act);
        t.setText(text);
        t.setTextColor(SECOND);
        t.setTextSize(15);
        t.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginStart(dp(12));
        t.setLayoutParams(lp);
        return t;
    }

    private TextView chip(String label, boolean active, Runnable click) {
        TextView t = new TextView(act);
        t.setText(label);
        t.setTextColor(active ? 0xFF07131A : TEXT);
        t.setTextSize(16);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), dp(9), dp(16), dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(active ? ACCENT : CHIP);
        bg.setCornerRadius(dp(11));
        if (!active) bg.setStroke(dp(1), LINE);
        t.setBackground(bg);
        t.setOnClickListener(v -> click.run());
        return t;
    }

    private View destTile(String label, String sub, boolean active, boolean disabled, Runnable click) {
        LinearLayout t = new LinearLayout(act);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(active ? 0x334FD6E8 : CHIP);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(active ? 2 : 1), active ? ACCENT : LINE);
        t.setBackground(bg);
        t.setAlpha(disabled ? 0.5f : 1f);
        TextView l = new TextView(act);
        l.setText(label);
        l.setTextColor(TEXT);
        l.setTextSize(16);
        l.setTypeface(Typeface.create(l.getTypeface(), Typeface.BOLD));
        t.addView(l);
        TextView s = new TextView(act);
        s.setText(sub);
        s.setTextColor(TERTIARY);
        s.setTextSize(13);
        t.addView(s);
        if (!disabled) t.setOnClickListener(v -> click.run());
        return t;
    }

    private View diskBar(JSONObject disk) {
        long total = disk == null ? 0 : disk.optLong("total");
        long free = disk == null ? 0 : disk.optLong("free");
        long ours = disk == null ? 0 : disk.optLong("ours");
        long other = Math.max(0, total - free - ours);
        float fo = total > 0 ? ours / (float) total : 0;
        float ft = total > 0 ? other / (float) total : 0;

        LinearLayout track = new LinearLayout(act);
        track.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable tb = new GradientDrawable();
        tb.setColor(0x14FFFFFF);
        tb.setCornerRadius(dp(5));
        track.setBackground(tb);
        track.setClipToOutline(true);

        View oursBar = new View(act);
        oursBar.setBackgroundColor(ACCENT);
        track.addView(oursBar, new LinearLayout.LayoutParams(0, dp(9), fo));
        View otherBar = new View(act);
        otherBar.setBackgroundColor(0x55FFFFFF);
        track.addView(otherBar, new LinearLayout.LayoutParams(0, dp(9), ft));
        View rest = new View(act);
        track.addView(rest, new LinearLayout.LayoutParams(0, dp(9), Math.max(0.0001f, 1f - fo - ft)));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(9));
        lp.topMargin = dp(10);
        track.setLayoutParams(lp);
        return track;
    }

    private TextView iconBtn(String glyph, int color, Runnable click) {
        TextView t = new TextView(act);
        t.setText(glyph);
        t.setTextColor(color);
        t.setTextSize(glyph.length() > 2 ? 14 : 20);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        t.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginStart(dp(6));
        t.setLayoutParams(lp);
        return t;
    }

    private TextView solid(String label, Runnable click) {
        TextView b = new TextView(act);
        b.setText(label);
        b.setTextColor(0xFF07131A);
        b.setTextSize(16);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(Typeface.create(b.getTypeface(), Typeface.BOLD));
        b.setPadding(dp(22), dp(11), dp(22), dp(11));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ACCENT);
        bg.setCornerRadius(dp(12));
        b.setBackground(bg);
        b.setOnClickListener(v -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = dp(10);
        b.setLayoutParams(lp);
        return b;
    }

    private FlowLayout flow() {
        FlowLayout f = new FlowLayout(act, dp(8));
        f.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        return f;
    }

    private void close() {
        if (closed) return;
        closed = true;
        h.removeCallbacksAndMessages(null);
        io.shutdownNow();
        if (overlay.getParent() != null) root().removeView(overlay);
    }

    private FrameLayout root() {
        return act.findViewById(android.R.id.content);
    }

    private int dp(float v) {
        return Math.round(v * d);
    }

    /** Chips wrap to the next line when the row is full, like the web's flex-wrap. */
    private static final class FlowLayout extends ViewGroup {
        private final int gap;

        FlowLayout(Activity a, int gap) {
            super(a);
            this.gap = gap;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int width = MeasureSpec.getSize(wSpec);
            int x = 0, y = 0, rowH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                measureChild(c, MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), hSpec);
                int cw = c.getMeasuredWidth(), ch = c.getMeasuredHeight();
                if (x > 0 && x + cw > width) {
                    x = 0;
                    y += rowH + gap;
                    rowH = 0;
                }
                x += cw + gap;
                rowH = Math.max(rowH, ch);
            }
            setMeasuredDimension(width, y + rowH);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int width = r - l;
            int x = 0, y = 0, rowH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                int cw = c.getMeasuredWidth(), ch = c.getMeasuredHeight();
                if (x > 0 && x + cw > width) {
                    x = 0;
                    y += rowH + gap;
                    rowH = 0;
                }
                c.layout(x, y, x + cw, y + ch);
                x += cw + gap;
                rowH = Math.max(rowH, ch);
            }
        }
    }
}
