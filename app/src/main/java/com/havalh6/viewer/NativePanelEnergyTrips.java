package com.havalh6.viewer;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * CONSUMO › VIAGENS in the popup, as 1.0.3 lays it out: the trips on the left in Viagens' rows,
 * the one being recorded first and a camera on those with video; the selected trip's map on the
 * right, with GRÁFICO and the metrics over it and the legend at its side; MAPA | DADOS under the
 * list, or both side by side in the wide layout. The header names the trip and, when it has
 * video, VÍDEO › opens it in Viagens. The data and the loading stay in the workspace.
 */
final class NativePanelEnergyTrips {
    static final String LIVE_ROW = "energy:trip:live";
    /** 1.0.3's video purple (.hv-trip-vid, .hv-trip-open). */
    private static final int VIDEO = 0xffb48cff;
    private static final int BUTTON_INK = 0xff1a1f24;
    private static final String[] METRICS = {"speed", "ev", "fuel", "alt"};
    private static final String[] METRIC_NAMES = {"Velocidade", "Elétrico", "Combustível", "Altitude"};
    private static final int[] METRIC_ICONS = {R.drawable.ic_en_speed, R.drawable.ic_en_ev, R.drawable.ic_en_fuel, R.drawable.ic_en_alt};

    private final NativePanelEnergy.Workspace w;
    private final NativePanels ui;
    private TextView headTitle, videoLink;
    private final ImageView[] views = new ImageView[2];
    private List<TripManagerRows.Recording> recordings = Collections.emptyList();
    private Map<Long, Boolean> video = new HashMap<>();
    private boolean listedLive;
    private LinearLayout figures;
    private List<TripStatGroups.Group> shown;
    private final List<TextView> values = new ArrayList<>();
    private String shownCost;
    private long headFor = -1;
    private boolean headLive;

    NativePanelEnergyTrips(NativePanelEnergy.Workspace workspace) {
        w = workspace;
        ui = w.ui;
    }

    // ── Header: the selected trip at the right, and VÍDEO › when it has one ──

    void attachHead(LinearLayout header) {
        headTitle = new TextView(ui.context);
        headTitle.setTag("energy:head-trip");
        headTitle.setTextSize(24);
        headTitle.setTypeface(NativeFonts.semibold());
        headTitle.setTextColor(ui.ink());
        headTitle.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        headTitle.setMaxLines(1);
        headTitle.setEllipsize(TextUtils.TruncateAt.END);
        headTitle.setIncludeFontPadding(false);
        headTitle.setVisibility(View.GONE);
        LinearLayout.LayoutParams title = new LinearLayout.LayoutParams(0, -2, 1);
        title.setMarginStart(ui.dp(16));
        header.addView(headTitle, title);

        videoLink = new TextView(ui.context);
        videoLink.setTag("energy:video-link");
        videoLink.setText("VÍDEO ›");
        videoLink.setTextSize(22);
        videoLink.setTypeface(NativeFonts.semibold());
        videoLink.setTextColor(VIDEO);
        videoLink.setGravity(Gravity.CENTER);
        videoLink.setIncludeFontPadding(false);
        videoLink.setPadding(ui.dp(14), 0, ui.dp(14), 0);
        videoLink.setBackground(ui.box(0, VIDEO, 10));
        videoLink.setContentDescription("Ver o vídeo em Viagens");
        android.graphics.drawable.Drawable icon = ui.context.getDrawable(R.drawable.ic_trips);
        if (icon != null) {
            icon = icon.mutate();
            icon.setTint(VIDEO);
            icon.setBounds(0, 0, ui.dp(22), ui.dp(22));
            videoLink.setCompoundDrawables(icon, null, null, null);
            videoLink.setCompoundDrawablePadding(ui.dp(6));
        }
        videoLink.setOnClickListener(v -> openVideo());
        videoLink.setVisibility(View.GONE);
        LinearLayout.LayoutParams link = new LinearLayout.LayoutParams(-2, ui.dp(44));
        link.setMarginStart(ui.dp(12));
        header.addView(videoLink, link);
    }

    /** Each second and after a selection: which trip, and whether it has video. */
    void updateHead() {
        if (headTitle == null) return;
        boolean on = w.manager == null && w.tab == 1 && w.detailId != 0;
        NativePanelGlance.show(headTitle, on);
        NativePanelGlance.show(videoLink, on && !w.liveDetail
                && TripManagerRows.videoMark(w.detailId, TripManagerRows.of(recordings, w.detailId), video) == TripManagerRows.Mark.VIDEO);
        if (!on || (headFor == w.detailId && headLive == w.liveDetail)) return;
        headFor = w.detailId;
        headLive = w.liveDetail;
        ui.text(headTitle, w.liveDetail ? "Viagem atual" : name(w.detailId));
    }

    private String name(long start) {
        JSONArray trips = ui.energyData.displayTrips(ui);
        for (int i = 0; trips != null && i < trips.length(); i++) {
            JSONObject t = trips.optJSONObject(i);
            if (t == null || t.optLong("startMs") != start) continue;
            String places = NativePanelTripManager.places(t);
            if (!places.isEmpty()) return places;
        }
        return TripManagerRows.when(start, System.currentTimeMillis());
    }

    /** VÍDEO ›: the trip in Viagens, with its video. */
    private void openVideo() {
        w.selection.managerKey = Long.toString(w.detailId);
        w.selection.managerBack = false;
        w.render(NativePanelTripManager.MODE);
    }

    // ── Body: the list and the detail box ──

    void render() {
        headFor = -1;
        LinearLayout root = NativePanelTripManager.fillBody(w, "energy:trips", 8);
        LinearLayout list = new LinearLayout(ui.context);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setTag("energy:trip-list");
        // 1.0.3's minmax(292px, .55fr): the compact popup's share would cut the places' names.
        root.addView(list, w.wide ? new LinearLayout.LayoutParams(0, -1, .55f) : new LinearLayout.LayoutParams(ui.dp(292), -1));
        LinearLayout detail = new LinearLayout(ui.context);
        detail.setOrientation(LinearLayout.VERTICAL);
        detail.setTag("energy:trip-detail");
        int pad = ui.dp(10);
        detail.setPadding(pad, pad, pad, pad);
        detail.setBackground(ui.box(ui.night() ? 0x09ffffff : 0x0a182a38, 0, 16));
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(0, -1, 1.5f);
        detailLp.setMarginStart(ui.dp(12));
        root.addView(detail, detailLp);
        w.tripDetailColumn = detail;

        // Without a recorder, SELECIONAR still exports trips from here; with one, Viagens does (1.0.3).
        if (!ui.demo() && ui.host.recorder() == null && ui.host.trips() != null) w.addTripActions(list);
        NativePanelEnergy.GestureRegion rows = new NativePanelEnergy.GestureRegion(ui.context, "energy:trip-rows");
        list.addView(rows, new LinearLayout.LayoutParams(-1, 0, 1));
        w.tripsEmpty = w.label(rows, "", 22, true);
        ScrollView scroll = new ScrollView(ui.context);
        scroll.setVerticalScrollBarEnabled(false);
        w.tripList = new LinearLayout(ui.context);
        w.tripList.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(w.tripList, new ScrollView.LayoutParams(-1, -2));
        rows.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
        if (!w.wide) viewSwitch(list);
        w.populateTrips(ui.energyData.displayTrips(ui));
        NativePanelTripManager.videos(ui, w.selection, (recs, clips) -> {
            if (w.tab != 1 || w.manager != null || w.tripList == null) return;
            recordings = recs;
            video = clips;
            w.populateTrips(ui.energyData.displayTrips(ui));
            updateHead();
        });
    }

    /** MAPA | DADOS under the list, as two icons. */
    private void viewSwitch(LinearLayout to) {
        LinearLayout seg = new LinearLayout(ui.context);
        seg.setTag("energy:trip-view");
        int pad = ui.dp(3);
        seg.setPadding(pad, pad, pad, pad);
        seg.setBackground(ui.box(ui.night() ? 0x14ffffff : 0x14182a38, 0, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, ui.dp(50));
        lp.topMargin = ui.dp(8);
        to.addView(seg, lp);
        int[] icons = {R.drawable.ic_tm_map, R.drawable.ic_en_table};
        String[] names = {"Mapa", "Dados"};
        for (int i = 0; i < 2; i++) {
            boolean data = i == 1;
            ImageView b = new ImageView(ui.context);
            b.setImageResource(icons[i]);
            b.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int side = ui.dp(9);
            b.setPadding(0, side, 0, side);
            b.setContentDescription(names[i]);
            b.setTag(data ? "energy:trip-view:data" : "energy:trip-view:map");
            b.setOnClickListener(v -> {
                if (w.selection.dataOnly == data) return;
                w.selection.dataOnly = data;
                styleViews();
                w.drawDetail();
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, -1, 1);
            if (i > 0) blp.setMarginStart(ui.dp(4));
            seg.addView(b, blp);
            views[i] = b;
        }
        styleViews();
    }

    private void styleViews() {
        for (int i = 0; i < 2; i++) {
            if (views[i] == null) continue;
            boolean on = w.selection.dataOnly == (i == 1);
            views[i].setSelected(on);
            views[i].setBackground(on ? ui.box(ui.night() ? 0x24ffffff : 0x1f182a38, 0, 11) : null);
            views[i].setColorFilter(on ? NativePanelTripManager.readable(ui) : ui.ink());
        }
    }

    // ── The list ──

    /** The trip being recorded, then the saved trips; a recording without a trip stays in Viagens. */
    void populate(JSONArray trips) {
        JSONObject live = w.currentLive();
        listedLive = live != null;
        int count = trips == null ? 0 : NativePanelTripList.visibleCount(trips, w.olderTrips, w.selection.savedTrip);
        List<TripManagerRows.Row> rows = TripManagerRows.rows(live, trips, count, recordings, video,
                TripManagerRows.Now.NONE, false);
        for (TripManagerRows.Row r : rows) {
            if (r.recording != null) continue;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            if (w.tripList.getChildCount() > 0) lp.topMargin = ui.dp(10);
            w.tripList.addView(row(r), lp);
        }
        if (trips != null && count < trips.length()) {
            TextView more = new TextView(ui.context);
            more.setText("Viagens anteriores");
            more.setTextSize(22);
            more.setGravity(Gravity.CENTER);
            more.setTag("energy:older-trips");
            ui.styleButton(more, false, true);
            more.setOnClickListener(v -> {
                w.olderTrips = true;
                w.populateTrips(ui.energyData.displayTrips(ui));
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, ui.dp(56));
            lp.topMargin = ui.dp(10);
            w.tripList.addView(more, lp);
        }
    }

    /** The list again when the trip being recorded starts or ends; its row's figures otherwise. */
    boolean refreshLive() {
        JSONObject live = w.currentLive();
        if ((live != null) != listedLive) return false;
        View row = live == null || w.tripList == null ? null : w.tripList.findViewWithTag(LIVE_ROW);
        if (row != null) NativePanelTripManager.liveTexts(ui, shell(row), live);
        return true;
    }

    private View row(TripManagerRows.Row r) {
        LinearLayout v = NativePanelTripManager.rowShell(ui);
        NativePanelTripManager.rowTexts(ui, v, r);
        FrameLayout f = new FrameLayout(ui.context);
        long id = r.live ? r.trip.optLong("startMs") : r.start;
        f.setTag(r.live ? LIVE_ROW : "energy:trip:" + id);
        f.addView(v, new FrameLayout.LayoutParams(-1, -2));
        TripManagerRows.Mark clip = r.live ? null : TripManagerRows.videoMark(r.start, r.recordings, video);
        StringBuilder said = new StringBuilder(((TextView) v.getChildAt(0)).getText())
                .append(", ").append(((TextView) ((LinearLayout) v.getChildAt(1)).getChildAt(0)).getText());
        if (clip != null) {
            View mark = videoMark(clip);
            FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            at.topMargin = ui.dp(10);
            at.setMarginEnd(ui.dp(12));
            f.addView(mark, at);
            // The title stops short of the mark.
            v.getChildAt(0).setPadding(0, 0, ui.dp(clip == TripManagerRows.Mark.VIDEO ? 28 : 118), 0);
            said.append(", ").append(clip == TripManagerRows.Mark.VIDEO ? "com vídeo" : "vídeo expirado");
        }
        f.setContentDescription(said);
        f.setOnClickListener(x -> w.tripTapped(id, r.live));
        style(f, w.tripRowOn(id, r.live));
        return f;
    }

    /** 1.0.3's camera at the row's top right; an expired one says so. */
    private View videoMark(TripManagerRows.Mark clip) {
        boolean on = clip == TripManagerRows.Mark.VIDEO;
        LinearLayout mark = new LinearLayout(ui.context);
        mark.setGravity(Gravity.CENTER_VERTICAL);
        mark.setTag(on ? "energy:trip-mark:video" : "energy:trip-mark:expired");
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        int color = on ? VIDEO : ui.muted();
        ImageView icon = new ImageView(ui.context);
        icon.setImageResource(on ? R.drawable.ic_tm_cam : R.drawable.ic_tm_cam_off);
        icon.setColorFilter(color);
        mark.addView(icon, new LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)));
        if (!on) {
            TextView gone = new TextView(ui.context);
            gone.setText("expirado");
            gone.setTextSize(22);
            gone.setTypeface(NativeFonts.semibold());
            gone.setTextColor(color);
            gone.setIncludeFontPadding(false);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMarginStart(ui.dp(4));
            mark.addView(gone, lp);
        }
        return mark;
    }

    void style(View row, boolean on) {
        row.setSelected(on);
        NativePanelTripManager.styleRow(ui, shell(row), on, LIVE_ROW.equals(row.getTag()));
    }

    private static LinearLayout shell(View row) {
        return (LinearLayout) ((FrameLayout) row).getChildAt(0);
    }

    // ── The detail: the map with its controls, the data, or both ──

    void drawDetail() {
        LinearLayout target = w.tripDetailColumn;
        if (target == null) return;
        target.removeAllViews();
        figures = null;
        headFor = -1;
        updateHead();
        if (w.detail == null) {
            TextView wait = w.label(target, "Aguardando dados da viagem…", 22, true);
            wait.setGravity(Gravity.CENTER);
            wait.setLayoutParams(new LinearLayout.LayoutParams(-1, -1));
            return;
        }
        boolean mapOn = w.wide || !w.selection.dataOnly;
        boolean dataOn = w.wide || w.selection.dataOnly;
        LinearLayout panes = new LinearLayout(ui.context);
        panes.setBaselineAligned(false);
        target.addView(panes, new LinearLayout.LayoutParams(-1, -1));
        if (mapOn) panes.addView(mapPane(), new LinearLayout.LayoutParams(0, -1, 1.3f));
        if (!dataOn) return;
        NativePanelEnergy.GestureRegion data = new NativePanelEnergy.GestureRegion(ui.context, "energy:trip-data");
        ScrollView scroll = new ScrollView(ui.context);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout column = new LinearLayout(ui.context);
        column.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(column, new ScrollView.LayoutParams(-1, -2));
        data.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
        if (mapOn) lp.setMarginStart(ui.dp(12));
        panes.addView(data, lp);
        fillData(column, mapOn);
    }

    // ── DADOS: the figures in 1.0.3's boxes, the analysis, the refuels and charges ──

    private void fillData(LinearLayout to, boolean mapOn) {
        if (!mapOn && canFinish()) {
            TextView finish = actionButton("FINALIZAR VIAGEM", "energy:finish", ui.ink(), 0x1fe5484d, 0x99e5484d);
            finish.setOnClickListener(v -> w.confirmFinish());
            to.addView(finish, below(-2, 48, 0));
        }
        // With a recorder a trip's video goes to USB from Viagens instead (1.0.3).
        if (!w.liveDetail && !w.exampleDetail && !ui.demo() && ui.host.trips() != null && ui.host.recorder() == null) {
            TextView export = actionButton("EXPORTAR VIAGEM", "energy:export-trip", ui.ink(),
                    ui.night() ? 0x14ffffff : 0x14182a38, ui.outline());
            long id = w.detailId;
            export.setOnClickListener(v -> w.export(Long.toString(id)));
            to.addView(export, below(-2, 48, 0));
        }
        figures = new LinearLayout(ui.context);
        figures.setOrientation(LinearLayout.VERTICAL);
        figures.setTag("energy:trip-figures");
        to.addView(figures, below(-1, 0, to.getChildCount() == 0 ? 0 : 10));
        shown = null;
        JSONObject trip = w.shownTrip();
        refreshData(trip);
        int gap = 10;
        for (NativePanelTripStats.Insight insight : NativePanelTripStats.analysis(w.detail, ui.energyData.displayTrips(ui))) {
            to.addView(insight(insight), below(-1, 0, gap));
            gap = 6;
        }
        w.tripStops(to, 22);
    }

    private LinearLayout.LayoutParams below(int width, int height, int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(width, height == 0 ? -2 : ui.dp(height));
        lp.topMargin = ui.dp(top);
        return lp;
    }

    private boolean canFinish() {
        return w.liveDetail && !w.exampleDetail && !ui.demo() && ui.host.trips() != null;
    }

    private TextView actionButton(String label, String tag, int color, int fill, int border) {
        TextView b = new TextView(ui.context);
        b.setText(label);
        b.setTag(tag);
        b.setTextSize(22);
        b.setTypeface(NativeFonts.semibold());
        b.setTextColor(color);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setPadding(ui.dp(20), 0, ui.dp(20), 0);
        b.setBackground(ui.box(fill, border, 14));
        return b;
    }

    /** The figures of {@code trip}: the drawn ones get their new values; other boxes are drawn again. */
    void refreshData(JSONObject trip) {
        if (figures == null || trip == null) return;
        NativePanelEnergy.Snapshot model = new NativePanelEnergy.Snapshot(ui);
        JSONObject listed = w.listedTrip(trip);
        List<TripStatGroups.Group> next = TripStatGroups.of(trip, listed == null ? -1 : listed.optInt("stops", -1),
                w.detail == null ? null : w.detail.optJSONArray("stops"),
                w.detail == null ? null : w.detail.optJSONArray("settingSegments"), ui.prices.tripCost(trip), units(model));
        shownCost = ui.prices.cost(trip);
        if (shown == null || !TripStatGroups.sameShape(shown, next)) {
            drawFigures(next);
        } else {
            int at = 0;
            for (TripStatGroups.Group g : next) for (TripStatGroups.Row r : g.rows) ui.text(values.get(at++), r.value);
        }
        shown = next;
    }

    /** A price edited while the trip is open. */
    void refreshCost() {
        JSONObject trip = figures == null ? null : w.shownTrip();
        if (trip != null && !ui.prices.cost(trip).equals(shownCost)) refreshData(trip);
    }

    private static TripStatGroups.Units units(NativePanelEnergy.Snapshot model) {
        // As 1.0.3 writes them beside a figure: "kWh/100", "L/100".
        String fuel = " " + model.fuelUnit().replace("/100 km", "/100"), electric = " " + model.evUnit().replace("/100 km", "/100");
        return new TripStatGroups.Units() {
            @Override public String fuel(JSONObject trip) { return fuel(model.tripFuel(trip)); }
            @Override public String fuel(double kmPerL) {
                return NativePanelData.finite(kmPerL) ? model.fuel(kmPerL) + fuel : NativePanelData.DASH;
            }
            @Override public String electric(double kwhPer100Km) {
                return NativePanelData.finite(kwhPer100Km) ? model.electric(kwhPer100Km) + electric : NativePanelData.DASH;
            }
        };
    }

    private void drawFigures(List<TripStatGroups.Group> groups) {
        figures.removeAllViews();
        values.clear();
        LinearLayout pair = null;
        for (TripStatGroups.Group g : groups) {
            boolean half = g.kind == TripStatGroups.Kind.FUEL || g.kind == TripStatGroups.Kind.EV;
            View box = box(g, half ? 1 : g.kind == TripStatGroups.Kind.SETTINGS ? 2 : 3);
            if (!half) {
                pair = null;
                figures.addView(box, below(-1, 0, figures.getChildCount() == 0 ? 0 : 10));
                continue;
            }
            boolean first = pair == null;
            if (first) {
                pair = new LinearLayout(ui.context);
                pair.setBaselineAligned(false);
                figures.addView(pair, below(-1, 0, figures.getChildCount() == 0 ? 0 : 10));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
            if (!first) lp.setMarginStart(ui.dp(10));
            pair.addView(box, lp);
        }
    }

    private View box(TripStatGroups.Group g, int columns) {
        LinearLayout box = new LinearLayout(ui.context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setTag("energy:figures:" + g.kind.name().toLowerCase(java.util.Locale.ROOT));
        box.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12));
        int fill = 0x0affffff;
        int edge = g.kind == TripStatGroups.Kind.FUEL ? 0xfff2994a : g.kind == TripStatGroups.Kind.EV ? 0xff63d9e7 : 0;
        box.setBackground(edge == 0 ? ui.box(fill, 0, 14) : new EdgeBox(fill, edge, ui.dp(14), ui.dp(3)));
        TextView title = text(g.kind.label, 22, NativeFonts.bold(), NativePanelTripManager.second(ui));
        title.setLetterSpacing(.02f);
        box.addView(title);
        LinearLayout line = null;
        for (int i = 0; i < g.rows.size(); i++) {
            if (i % columns == 0) {
                line = new LinearLayout(ui.context);
                line.setBaselineAligned(false);
                box.addView(line, below(-1, 0, i == 0 ? 5 : columns == 1 ? 9 : 15));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            if (i % columns != 0) lp.setMarginStart(ui.dp(14));
            line.addView(figure(g.rows.get(i)), lp);
        }
        for (int i = g.rows.size(); line != null && i % columns != 0; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1);
            lp.setMarginStart(ui.dp(14));
            line.addView(new View(ui.context), lp);
        }
        return box;
    }

    /** The icon beside the value over its caption. */
    private View figure(TripStatGroups.Row r) {
        LinearLayout cell = new LinearLayout(ui.context);
        cell.setGravity(Gravity.CENTER_VERTICAL);
        int second = NativePanelTripManager.second(ui), icon = icon(r.icon);
        if (icon != 0) {
            ImageView i = new ImageView(ui.context);
            i.setImageResource(icon);
            i.setColorFilter(second);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.dp(26), ui.dp(26));
            lp.setMarginEnd(ui.dp(10));
            cell.addView(i, lp);
        }
        LinearLayout words = new LinearLayout(ui.context);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView value = text(r.value, 22, NativeFonts.semibold(), ui.ink());
        words.addView(value);
        // 1.0.3 sets the pair tighter (1.1 and 1.15) than DM Sans' own line.
        words.addView(text(r.caption, 22, NativeFonts.semibold(), second), below(-2, 0, -4));
        cell.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        values.add(value);
        return cell;
    }

    private TextView text(String value, int size, android.graphics.Typeface face, int color) {
        TextView t = new TextView(ui.context);
        t.setText(value);
        t.setTextSize(size);
        t.setTypeface(face);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        return t;
    }

    private static int icon(TripStatGroups.Icon icon) {
        switch (icon) {
            case DISTANCE: return R.drawable.ic_en_distance;
            case TIME: return R.drawable.ic_en_time;
            case SPEED: return R.drawable.ic_en_speed;
            case CLIMB: return R.drawable.ic_en_alt;
            case STOPS: return R.drawable.ic_en_stops;
            case HARSH: return R.drawable.ic_en_harsh;
            case USE: return R.drawable.ic_en_use;
            case FUEL: return R.drawable.ic_en_fuel;
            case BATTERY: return R.drawable.ic_en_battery;
            case SHARE: return R.drawable.ic_en_share;
            case REGEN: return R.drawable.ic_en_regen;
            case CHARGE: return R.drawable.ic_en_charge;
            case MONEY: return R.drawable.ic_en_money;
            case BOLT: return R.drawable.ic_en_ev;
            default: return 0;
        }
    }

    /** One finding: a dot, green when good and amber when bad, and the sentence. */
    private View insight(NativePanelTripStats.Insight insight) {
        FrameLayout box = new FrameLayout(ui.context);
        box.setBackground(ui.box(ui.night() ? 0x0dffffff : 0x0d182a38, 0, 10));
        View dot = new View(ui.context);
        int color = insight.tone == NativePanelTripStats.GOOD ? 0xff3ee08a
                : insight.tone == NativePanelTripStats.BAD ? 0xfff0bd65 : ui.muted();
        dot.setBackground(ui.box(color, 0, 4));
        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(ui.dp(8), ui.dp(8));
        at.setMargins(ui.dp(10), ui.dp(18), 0, 0);
        box.addView(dot, at);
        TextView t = text(insight.text, 24, NativeFonts.regular(), ui.ink());
        t.setPadding(ui.dp(26), ui.dp(7), ui.dp(10), ui.dp(7));
        box.addView(t, new FrameLayout.LayoutParams(-1, -2));
        return box;
    }

    private FrameLayout mapPane() {
        FrameLayout pane = new FrameLayout(ui.context);
        pane.setTag("energy:trip-map");
        pane.setBackground(ui.box(ui.night() ? 0xff1d252d : 0xffdcd9d2, 0, 12));
        pane.setClipToOutline(true);
        if (!w.selection.useProfile) {
            NativeRouteMap map = new NativeRouteMap(ui.context, w.detail, w.map, w.showHalts);
            map.setLive(w.liveDetail);
            w.routeMap = map;
            w.chooseMapMetric();
            map.setExpandAction(w::toggleMapOverlay);
            // 1.0.3: the narrow layout's metric buttons may wrap, so its legend sits higher.
            map.setLegendPanel(w.wide ? 36 : 106);
            pane.addView(map, new FrameLayout.LayoutParams(-1, -1));
            if (canFinish()) {
                TextView finish = actionButton("FINALIZAR VIAGEM", "energy:finish", 0xffffffff, 0xffd93a40, 0xffffffff);
                finish.setElevation(ui.dp(3));
                finish.setOnClickListener(v -> w.confirmFinish());
                FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(-2, ui.dp(48), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                top.topMargin = ui.dp(12);
                pane.addView(finish, top);
            }
        } else {
            w.routeGraphic = new NativePanelEnergy.RouteGraphic(ui, w.detail, w.selection.mapMetric);
            w.routeGraphic.setPanel();
            pane.addView(w.routeGraphic, new FrameLayout.LayoutParams(-1, -1));
        }
        FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        at.setMargins(ui.dp(10), 0, ui.dp(10), ui.dp(10));
        pane.addView(mapBar(), at);
        return pane;
    }

    /** GRÁFICO (or MAPA over the chart), then the metrics as white icon buttons. */
    private LinearLayout mapBar() {
        LinearLayout bar = new LinearLayout(ui.context);
        bar.setTag("energy:map-bar");
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView toggle = new TextView(ui.context);
        toggle.setTag("energy:graph-toggle");
        toggle.setText(w.selection.useProfile ? "MAPA" : "GRÁFICO");
        toggle.setTextSize(22);
        toggle.setTypeface(NativeFonts.semibold());
        toggle.setTextColor(0xffffffff);
        toggle.setGravity(Gravity.CENTER);
        toggle.setIncludeFontPadding(false);
        toggle.setPadding(ui.dp(14), 0, ui.dp(14), 0);
        toggle.setBackground(ui.box(BUTTON_INK, 0, 11));
        toggle.setElevation(ui.dp(3));
        toggle.setOnClickListener(v -> {
            w.selection.useProfile = !w.selection.useProfile;
            w.drawDetail();
        });
        bar.addView(toggle, new LinearLayout.LayoutParams(-2, ui.dp(44)));
        ImageView[] buttons = new ImageView[METRICS.length];
        for (int i = 0; i < METRICS.length; i++) {
            String key = METRICS[i];
            ImageView b = new ImageView(ui.context);
            b.setImageResource(METRIC_ICONS[i]);
            b.setScaleType(ImageView.ScaleType.FIT_CENTER);
            b.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9));
            b.setBackground(ui.box(0xffffffff, 0, 11));
            b.setElevation(ui.dp(3));
            b.setContentDescription(METRIC_NAMES[i]);
            b.setTag("energy:metric:" + key);
            b.setOnClickListener(v -> {
                w.selection.mapMetric = key;
                if (w.routeMap != null) w.chooseMapMetric();
                else if (w.routeGraphic != null) w.routeGraphic.update(w.detail, key);
                styleMetrics(buttons);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ui.dp(50), ui.dp(44));
            lp.setMarginStart(ui.dp(6));
            bar.addView(b, lp);
            buttons[i] = b;
        }
        styleMetrics(buttons);
        return bar;
    }

    private void styleMetrics(ImageView[] buttons) {
        for (int i = 0; i < buttons.length; i++) {
            boolean on = METRICS[i].equals(w.selection.mapMetric);
            buttons[i].setSelected(on);
            buttons[i].setColorFilter(on ? NativePanelTripManager.readable(ui) : BUTTON_INK);
        }
    }

    /** A rounded box with a line of colour down the inside of its left edge (1.0.3's inset shadow). */
    private static final class EdgeBox extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path round = new android.graphics.Path(), edge = new android.graphics.Path();
        private final int fill, color, radius, width;

        EdgeBox(int fill, int color, int radius, int width) {
            this.fill = fill;
            this.color = color;
            this.radius = radius;
            this.width = width;
        }

        @Override protected void onBoundsChange(android.graphics.Rect b) {
            android.graphics.RectF r = new android.graphics.RectF(b);
            round.rewind();
            round.addRoundRect(r, radius, radius, android.graphics.Path.Direction.CW);
            // What the box covers and the same box moved right by the line's width does not.
            android.graphics.Path moved = new android.graphics.Path();
            r.offset(width, 0);
            moved.addRoundRect(r, radius, radius, android.graphics.Path.Direction.CW);
            edge.rewind();
            edge.op(round, moved, android.graphics.Path.Op.DIFFERENCE);
        }

        @Override public void draw(android.graphics.Canvas c) {
            paint.setColor(fill);
            c.drawPath(round, paint);
            paint.setColor(color);
            c.drawPath(edge, paint);
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter filter) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }
}
