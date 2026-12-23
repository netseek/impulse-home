package com.havalh6.viewer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.List;

/** CONSUMO › VIAGENS › DADOS: the groups, order and captions of tripKit.js. */
public class TripStatGroupsTest {
    private static final TripStatGroups.Units UNITS = new TripStatGroups.Units() {
        @Override public String fuel(JSONObject trip) { return fuel(trip.optDouble("km") / trip.optDouble("fuelL")); }
        @Override public String fuel(double kmPerL) { return NativePanelData.limit(kmPerL, 1, " km/L"); }
        @Override public String electric(double per100) { return NativePanelData.limit(per100, 1, " kWh/100"); }
    };

    private static JSONObject trip() throws Exception {
        return new JSONObject().put("km", 12.5).put("kmIntegrated", 12).put("driveMs", 20 * 60_000L)
                .put("maxKmh", 72.4).put("climbM", 38).put("harshAccel", 1).put("harshBrake", 0)
                .put("fuelL", .78).put("kwhPer100Km", 11.8).put("kwhOut", 1.95).put("kwhIn", .4).put("evShare", .64);
    }

    private static List<TripStatGroups.Group> of(JSONObject t, JSONArray stops, JSONArray settings, NativePanelPrice.Cost cost) {
        return TripStatGroups.of(t, 6, stops, settings, cost, UNITS);
    }

    private static String text(TripStatGroups.Group g) {
        StringBuilder out = new StringBuilder(g.kind.label);
        for (TripStatGroups.Row r : g.rows) out.append(" | ").append(r.caption).append('=').append(r.value);
        return out.toString();
    }

    @Test public void theFiguresComeInTheOrderAndWordsOfTripKit() throws Exception {
        List<TripStatGroups.Group> g = of(trip(), null, null, NativePanelPrice.Cost.of(trip(), 6, 1));
        assertEquals(4, g.size());
        assertEquals("VIAGEM | Distância=12,5 km | Tempo=20 min | Média=36 km/h | Máxima=72 km/h | Subida=38 m | Paradas=6 | Bruscas=1 / 0",
                text(g.get(0)));
        assertEquals("COMBUSTÍVEL | Consumo=16,0 km/L | Usado=0,78 L", text(g.get(1)));
        assertEquals("ELÉTRICO | Consumo=11,8 kWh/100 | Usado=1,95 kWh | Elétrico=64% | Recuperado=0,40 kWh", text(g.get(2)));
        assertEquals("CUSTO | Combustível=R$ 4,68 | Energia=R$ 1,55 | Total=R$ 6,23 | Por km=R$ 0,50/km", text(g.get(3)));
    }

    @Test public void refuelsChargesGuidanceAndSettingsShowOnlyWhenThereAreAny() throws Exception {
        JSONArray stops = new JSONArray().put(new JSONObject().put("kind", "refuel").put("amount", 7.5))
                .put(new JSONObject().put("kind", "charge").put("amount", 12));
        JSONArray settings = new JSONArray()
                .put(new JSONObject().put("label", "Eco · HEV").put("km", 8).put("kmPerL", 15).put("kwhPer100Km", JSONObject.NULL))
                .put(new JSONObject().put("label", "Sport").put("km", .01));
        JSONObject t = trip().put("guided", 1).put("arrived", 1).put("plannedKm", 12).put("plannedS", 1200)
                .put("guidedKm", 12.3).put("guidedS", 1500);
        List<TripStatGroups.Group> g = of(t, stops, settings, null);
        assertEquals("COMBUSTÍVEL | Consumo=16,0 km/L | Usado=0,78 L | Abastecido=7,5 L", text(g.get(1)));
        assertTrue(text(g.get(2)).endsWith("| Recarga=+12% de bateria"));
        assertEquals("ANDROID AUTO | Android Auto=Chegou ao destino | Planejado=12,0 km · 20 min | Guiado=12,3 km · 25 min", text(g.get(3)));
        // A stretch under 50 m says nothing about a setting.
        assertEquals("AJUSTES | Eco · HEV=8,0 km · 15,0 km/L", text(g.get(4)));
        assertEquals(5, g.size());
    }

    @Test public void aFigureTheTripDoesNotHaveIsADashNeverAZero() {
        List<TripStatGroups.Group> g = TripStatGroups.of(new JSONObject(), -1, null, null, null, UNITS);
        assertEquals("VIAGEM | Distância=— | Tempo=0 min | Média=— | Máxima=— | Subida=— | Paradas=— | Bruscas=0 / 0", text(g.get(0)));
        assertTrue(TripStatGroups.of(null, 0, null, null, null, UNITS).isEmpty());
    }

    @Test public void newValuesKeepTheDrawnRowsAndANewRowDoesNot() throws Exception {
        List<TripStatGroups.Group> before = of(trip(), null, null, null);
        assertTrue(TripStatGroups.sameShape(before, of(trip().put("km", 13), null, null, null)));
        JSONArray stops = new JSONArray().put(new JSONObject().put("kind", "refuel").put("amount", 7.5));
        assertFalse(TripStatGroups.sameShape(before, of(trip(), stops, null, null)));
        assertFalse(TripStatGroups.sameShape(before, of(trip(), null, null, NativePanelPrice.Cost.of(trip(), 6, 1))));
    }

    @Test public void findingsSayWhetherTheyAreGoodOrBad() throws Exception {
        JSONArray peers = new JSONArray();
        for (int i = 1; i <= 3; i++) peers.put(trip().put("startMs", i).put("fuelL", 1).put("harshAccel", 0));
        JSONObject t = trip().put("startMs", 9).put("kwhIn", 0).put("climbM", 0).put("harshAccel", 0);
        assertEquals(NativePanelTripStats.GOOD, NativePanelTripStats.analysis(t, peers).get(0).tone);
        assertEquals(NativePanelTripStats.BAD, NativePanelTripStats.analysis(t.put("fuelL", 1.5), peers).get(0).tone);
    }
}
