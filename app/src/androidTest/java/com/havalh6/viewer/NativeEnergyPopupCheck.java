package com.havalh6.viewer;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.concurrent.atomic.AtomicReference;

/** Verifies the compact workspace against a fixture with no recorder or live location. */
public final class NativeEnergyPopupCheck {
    private NativeEnergyPopupCheck() {}

    public static void verify(Instrumentation instrumentation, NativeHome home) {
        AtomicReference<Throwable> error = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            try { verify(home); }
            catch (Throwable failure) { error.set(failure); }
        });
        if (error.get() != null) throw new AssertionError("Falha no popup Consumo", error.get());
    }

    private static void verify(NativeHome home) {
        verifySettingsReads(home);
        verifyRecordedActions(home);
        NativePanels ui = new NativePanels(home.getContext(), new DemoHost());
        try {
            ui.setForeground(true);
            ui.setSignal(NativePanels.DEMO_KEY, "1");
            NativePanels.Panel popup = ui.createPopup("consumption", null);
            measure(ui, popup);
            ViewGroup tabs = popup.findViewWithTag("energy:tabs");
            View settings = require(popup, "energy:settings");
            check(tabs != null && tabs.getParent() == popup.header && tabs.getChildCount() == 3
                            && settings.getParent() == popup.header && tabs.getChildAt(0).isSelected(),
                    "Cabeçalho deve mostrar três abas e uma engrenagem independente");
            check(popup.badge.getVisibility() == View.VISIBLE
                            && NativePanels.DEMO.contentEquals(popup.badge.getContentDescription()),
                    "O selo DEMO deve preservar a descrição completa para acessibilidade");

            View instant = require(popup, "energy:instant");
            View tripSummary = require(popup, "energy:trip-summary");
            View chart = require(popup, "energy:chart-zone");
            View levels = require(popup, "energy:levels");
            check(instant.getBottom() <= tripSummary.getTop() && chart.getBottom() <= levels.getTop()
                            && instant.getParent() != chart.getParent(),
                    "Instantâneos e viagem ficam à esquerda, gráfico e níveis à direita");
            View plot = require(popup, "energy:live-chart");
            check(plot.getHeight() > ui.dp(195),
                    "O gráfico compacto deve usar a altura reservada ao painel");
            checkChartPalette(plot);
            check(findText(popup, "Detalhado") == null && findText(popup, "Finalizar viagem").getVisibility() != View.GONE
                            && ((View) findText(popup, "Finalizar viagem").getParent()).getVisibility() == View.GONE,
                    "A visualização compacta DEMO mantém o gráfico limpo e omite a ação do gravador");

            tabs.getChildAt(1).performClick();
            measure(ui, popup);
            View list = require(popup, "energy:trip-list");
            View detail = require(popup, "energy:trip-detail");
            check(list.getRight() <= detail.getLeft(), "A lista de viagens deve permanecer ao lado do detalhe");
            require(list, NativePanelEnergyTrips.LIVE_ROW).performClick();
            check(require(popup, "energy:trip-view:map").isSelected() && detail.findViewWithTag("energy:trip-map") != null,
                    "Viagem atual deve começar no mapa");
            verifyTripViews(ui, popup, list, detail);
            settings.performClick();
            check(findText(popup, "UNIDADES DE CONSUMO") != null
                            && "Voltar".contentEquals(settings.getContentDescription()),
                    "Engrenagem abre opções sem introduzir uma quarta aba");
            settings.performClick();
            check(tabs.getChildAt(1).isSelected() && require(popup, "energy:trip-view:data").isSelected()
                            && require(popup, "energy:trip-detail").findViewWithTag("energy:trip-figures") != null,
                    "Voltar dos ajustes deve restaurar a viagem e sua visualização");

            tabs.getChildAt(2).performClick();
            View history = require(popup, "energy:history-controls");
            check(findText(history, "Gráfico").isSelected() && findText(history, "7 dias").isSelected(),
                    "Histórico deve começar com gráfico de sete dias");
            findText(history, "Dados").performClick();
            history = require(popup, "energy:history-controls");
            check(findText(history, "Dados").isSelected() && findText(popup, "DISTÂNCIA") != null,
                    "Dados deve mostrar os tópicos do período");
            findText(history, "30 dias").performClick();
            check(findText(require(popup, "energy:history-controls"), "30 dias").isSelected(),
                    "Trocar o período mantém o painel Histórico navegável");
            verifyReopen(home, ui, popup);
            verifyHistoryShortcut(ui);
        } finally { ui.release(); }
    }

    /** 1.7: MAPA, GRÁFICO and DADOS as in 1.0.3, the video mark and the way to the video. */
    private static void verifyTripViews(NativePanels ui, NativePanels.Panel popup, View list, View detail) {
        check(headTrip(popup).equals("Viagem atual"), "O cabeçalho deve nomear a viagem aberta");
        check(list.getWidth() == ui.dp(292), "No popup compacto a lista deve ter os 292 px da 1.0.3");
        View map = require(detail, "energy:trip-map");
        require(map, "energy:metric:fuel").performClick();
        check(require(map, "energy:metric:fuel").isSelected() && !require(map, "energy:metric:speed").isSelected(),
                "Tocar numa métrica deve destacar só ela");
        require(map, "energy:graph-toggle").performClick();
        TextView toggle = (TextView) require(detail, "energy:graph-toggle");
        check("MAPA".contentEquals(toggle.getText()) && require(detail, "energy:metric:fuel").isSelected(),
                "GRÁFICO deve manter a métrica e oferecer a volta ao mapa");
        toggle.performClick();
        require(popup, "energy:trip-view:data").performClick();
        View figures = require(detail, "energy:trip-figures");
        check(detail.findViewWithTag("energy:trip-map") == null && require(popup, "energy:trip-view:data").isSelected(),
                "DADOS deve ocupar o lugar do mapa no popup compacto");
        for (String group : new String[]{"trip", "fuel", "ev", "cost"}) require(figures, "energy:figures:" + group);
        measure(ui, popup);
        View fuel = require(figures, "energy:figures:fuel"), ev = require(figures, "energy:figures:ev");
        check(fuel.getRight() <= ev.getLeft() && fuel.getHeight() == ev.getHeight(),
                "Combustível e elétrico devem ficar lado a lado");
        check(findText(figures, "Distância") != null && findText(figures, "Bruscas") != null,
                "DADOS deve usar as legendas curtas da 1.0.3");
        check(popup.findViewWithTag("energy:finish") == null && popup.findViewWithTag("energy:export-trip") == null,
                "A DEMO não deve oferecer finalizar nem exportar");
        View link = require(popup, "energy:video-link");
        check(link.getVisibility() == View.GONE, "A viagem atual não tem vídeo para abrir");
        ViewGroup rows = (ViewGroup) require(list, NativePanelEnergyTrips.LIVE_ROW).getParent();
        View filmed = null, plain = null;
        for (int i = 1; i < rows.getChildCount(); i++) {
            View row = rows.getChildAt(i);
            if (row.findViewWithTag("energy:trip-mark:video") == null) plain = row;
            else filmed = row;
        }
        check(plain != null && (filmed != null) == DemoVideo.on(), "Só a viagem com vídeo leva a marca da câmera");
        if (filmed != null) {
            filmed.performClick();
            check(link.getVisibility() == View.VISIBLE, "VÍDEO › deve aparecer na viagem com vídeo");
        }
        plain.performClick();
        check(link.getVisibility() == View.GONE && plain.isSelected() && (filmed == null || !filmed.isSelected()),
                "VÍDEO › deve sair na viagem sem vídeo");
        require(list, NativePanelEnergyTrips.LIVE_ROW).performClick();
    }

    /** A real trip: FINALIZAR on the map and in DADOS while it records, EXPORTAR once saved, as in 1.0.3. */
    private static void verifyRecordedActions(NativeHome home) {
        class RecordedHost extends DemoHost {
            TripBridge bridge;
            @Override public TripBridge trips() { return bridge; }
        }
        RecordedHost host = new RecordedHost();
        NativePanels ui = new NativePanels(home.getContext(), host);
        try {
            NativePanels.Panel popup = ui.createPopup("consumption", null);
            NativePanelEnergy.Workspace w = new NativePanelEnergy.Workspace(popup);
            popup.header.removeAllViews();
            popup.body.removeAllViews();
            w.attach();
            w.render(1);
            org.json.JSONObject live = new org.json.JSONObject().put("startMs", 1_700_000_000_000L).put("km", 5)
                    .put("driveMs", 600_000).put("fuelL", .4);
            w.detail = live;
            w.detailId = live.optLong("startMs");
            w.liveDetail = true;
            // Only drawn, never tapped: the bridge has no recorder behind it.
            host.bridge = new TripBridge(null);
            w.drawDetail();
            check(findText(require(popup, "energy:trip-map"), "FINALIZAR VIAGEM") != null
                            && popup.findViewWithTag("energy:export-trip") == null,
                    "A viagem em gravação deve oferecer FINALIZAR sobre o mapa");
            w.selection.dataOnly = true;
            w.drawDetail();
            check(findText(require(popup, "energy:trip-data"), "FINALIZAR VIAGEM") != null,
                    "FINALIZAR deve continuar disponível em DADOS");
            w.liveDetail = false;
            w.drawDetail();
            check(popup.findViewWithTag("energy:finish") == null && require(popup, "energy:export-trip") != null,
                    "A viagem salva deve oferecer EXPORTAR e não FINALIZAR");
        } catch (org.json.JSONException e) {
            throw new AssertionError(e);
        } finally { ui.release(); }
    }

    private static String headTrip(View popup) {
        return ((TextView) require(popup, "energy:head-trip")).getText().toString();
    }

    private static void verifyHistoryShortcut(NativePanels ui) {
        org.json.JSONArray trips = ui.energyData.examples().trips;
        long id = System.currentTimeMillis() - 10L * 86_400_000;
        try {
            while (trips.length() < 30) {
                trips.put(new org.json.JSONObject().put("startMs", id + 1000L * (31 - trips.length()))
                        .put("km", 8).put("fuelL", 1));
            }
            trips.put(new org.json.JSONObject().put("startMs", id).put("km", 30).put("fuelL", 1));
        } catch (org.json.JSONException e) { throw new AssertionError(e); }
        ui.energyPopupSelection.tab = 2;
        ui.energyPopupSelection.historyAsList = true;
        ui.energyPopupSelection.dataOnly = true;
        NativePanels.Panel panel = ui.createPopup("consumption", null);
        panel.paint(true);
        View shortcut = findText(panel, "Melhor consumo");
        check(shortcut != null, "Histórico deve oferecer o atalho de melhor consumo");
        android.widget.ScrollView outer = (android.widget.ScrollView) panel.body.getParent();
        panel.measure(View.MeasureSpec.makeMeasureSpec(ui.dp(828), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(ui.dp(230), View.MeasureSpec.EXACTLY));
        panel.layout(0, 0, panel.getMeasuredWidth(), panel.getMeasuredHeight());
        outer.scrollTo(0, ui.dp(40));
        check(outer.getScrollY() > 0, "O histórico deve começar rolado neste teste");
        shortcut.performClick();
        measure(ui, panel);
        View selected = require(panel, "energy:trip:" + id);
        View row = selected;
        View list = (View) row.getParent().getParent();
        check(selected.isSelected() && outer.getScrollY() == 0 && list.getScrollY() > 0
                        && row.getTop() >= list.getScrollY() && row.getBottom() <= list.getScrollY() + list.getHeight(),
                "O atalho deve revelar e destacar a viagem anterior sem ocultar os controles");
        check(require(panel, "energy:trip-view:data").isSelected(),
                "O atalho deve manter a visualização escolhida");
    }

    private static void verifyReopen(NativeHome home, NativePanels ui, NativePanels.Panel popup) {
        FrameLayout fixture = new FrameLayout(home.getContext());
        home.addView(fixture, new FrameLayout.LayoutParams(0, 0));
        try {
            fixture.addView(popup);
            NativePanels.Panel history = reopen(fixture, ui, popup);
            ViewGroup tabs = (ViewGroup) require(history, "energy:tabs");
            View filters = require(history, "energy:history-controls");
            check(tabs.getChildAt(2).isSelected() && findText(filters, "30 dias").isSelected()
                            && findText(filters, "Dados").isSelected(),
                    "Reabrir mantém Histórico, o período e a visualização de dados");

            tabs.getChildAt(1).performClick();
            long firstId = ui.energyData.examples().trips.optJSONObject(0).optLong("startMs");
            long id = ui.energyData.examples().trips.optJSONObject(1).optLong("startMs");
            require(history, "energy:trip:" + firstId).performClick();
            require(history, "energy:trip:" + id).performClick();
            check(!require(history, "energy:trip:" + firstId).isSelected()
                            && require(history, "energy:trip:" + id).isSelected(),
                    "A troca de viagem deve manter a identificação das linhas e destacar apenas a nova seleção");
            require(history, "energy:trip-view:data").performClick();
            String name = headTrip(history);
            check(!name.isEmpty() && !name.equals("Viagem atual"), "O teste deve selecionar uma viagem gravada");

            NativePanels.Panel trips = reopen(fixture, ui, history);
            tabs = (ViewGroup) require(trips, "energy:tabs");
            check(require(trips, "energy:trip:" + id).isSelected(),
                    "Reabrir Viagens deve destacar a viagem cujo detalhe está visível");
            check(tabs.getChildAt(1).isSelected() && headTrip(trips).equals(name)
                            && require(trips, "energy:trip-view:data").isSelected(),
                    "Reabrir mantém a viagem selecionada e a visualização de dados");

            require(trips, "energy:settings").performClick();
            NativePanels.Panel options = reopen(fixture, ui, trips);
            View back = require(options, "energy:settings");
            check("Voltar".contentEquals(back.getContentDescription())
                            && findText(options, "UNIDADES DE CONSUMO") != null,
                    "Reabrir mantém os ajustes em primeiro plano");
            back.performClick();
            check(headTrip(options).equals(name),
                    "Voltar após reabrir restaura a viagem selecionada");
            back.performClick();
            ((ViewGroup) require(options, "energy:tabs")).getChildAt(0).performClick();
            NativePanels.Panel now = reopen(fixture, ui, options);
            check(((ViewGroup) require(now, "energy:tabs")).getChildAt(0).isSelected()
                            && "Configurações de consumo".contentEquals(require(now,"energy:settings").getContentDescription()),
                    "Mudar de aba descarta os ajustes ao reabrir");
        } finally {
            home.removeView(fixture);
        }
    }

    private static NativePanels.Panel reopen(FrameLayout fixture, NativePanels ui, NativePanels.Panel popup) {
        fixture.removeView(popup);
        NativePanels.Panel next = ui.createPopup("consumption", null);
        fixture.addView(next);
        measure(ui, next);
        return next;
    }

    private static void checkChartPalette(View chart) {
        int width = chart.getWidth(), height = chart.getHeight();
        Bitmap pixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            chart.draw(new Canvas(pixels));
            int[] colors = {NativePanelEnergyPresentation.DRIVE, NativePanelEnergyPresentation.REGEN, NativePanelEnergyPresentation.FUEL};
            int[] covered = new int[colors.length];
            int[] row = new int[width];
            for (int y = 0; y < height; y++) {
                pixels.getPixels(row, 0, width, 0, y, width, 1);
                for (int pixel : row) {
                    if (Color.alpha(pixel) < 150) continue;
                    for (int i = 0; i < colors.length; i++) {
                        if (near(pixel, colors[i])) covered[i]++;
                    }
                }
            }
            check(covered[0] > 20 && covered[1] > 20 && covered[2] > 20,
                    "O gráfico deve usar ciano para tração, verde para regeneração e laranja para combustível");
        } finally { pixels.recycle(); }
    }

    private static boolean near(int pixel, int reference) {
        return Math.abs(Color.red(pixel) - Color.red(reference)) <= 16
                && Math.abs(Color.green(pixel) - Color.green(reference)) <= 16
                && Math.abs(Color.blue(pixel) - Color.blue(reference)) <= 16;
    }

    private static void measure(NativePanels ui, NativePanels.Panel popup) {
        popup.paint(true);
        int width = ui.dp(828), height = ui.dp(470);
        popup.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        popup.layout(0, 0, width, height);
    }

    private static View require(View root, String tag) {
        View view = root.findViewWithTag(tag);
        check(view != null, "Vista ausente: " + tag);
        return view;
    }

    private static View findText(View root, String text) {
        if (root instanceof TextView && ((TextView) root).getText().toString().startsWith(text)) return root;
        if (!(root instanceof ViewGroup)) return null;
        ViewGroup group = (ViewGroup) root;
        for (int i = 0; i < group.getChildCount(); i++) {
            View match = findText(group.getChildAt(i), text);
            if (match != null) return match;
        }
        return null;
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }

    private static void verifySettingsReads(NativeHome home) {
        class OfflineHost extends DemoHost {
            int lookups;
            @Override public TripBridge trips() { lookups++; return null; }
        }
        OfflineHost host = new OfflineHost();
        NativePanels ui = new NativePanels(home.getContext(), host);
        try {
            ui.energyPopupSelection.settingsOpen = true;
            NativePanels.Panel popup = ui.createPopup("consumption", null);
            // The initial render checks whether an exporter is available.
            int initial = host.lookups;
            popup.paint(true);
            popup.paint(false);
            check(host.lookups == initial, "Ajustes sem exportador não devem consultar viagens");
            require(popup, "energy:settings").performClick();
            check(host.lookups > initial, "Agora deve voltar a consultar viagens");
        } finally { ui.release(); }
    }

    private static class DemoHost extends NativePanelTestHost {
        @Override public TripBridge trips() { throw new AssertionError("DEMO consultou o gravador"); }
        @Override public void onCommand(String key, String value) { throw new AssertionError("DEMO enviou comando"); }
        @Override public String read(String key) { return ""; }
        @Override public String pref(String key, String fallback) { return fallback; }
        @Override public String legacyPreference(String key, String fallback) { return fallback; }
        @Override public void onPanelChanged() {}
        @Override public void onGraphLayoutChanged() {}
        @Override public void onAction(String action) {}
        @Override public void onOpening(int index, int percent, boolean manual) {}
        @Override public void onCard(String type) {}
    }
}
