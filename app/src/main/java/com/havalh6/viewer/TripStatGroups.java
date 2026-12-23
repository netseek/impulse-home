package com.havalh6.viewer;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;

/**
 * CONSUMO › VIAGENS › DADOS: a trip's figures in 1.0.3's groups, order and short captions
 * (tripKit.js tripStats, statIcon and statGroups). City and road are not here yet.
 */
final class TripStatGroups {
    /** The figure's icon; NONE where 1.0.3 shows only the caption. */
    enum Icon { NONE, DISTANCE, TIME, SPEED, CLIMB, STOPS, HARSH, USE, FUEL, BATTERY, SHARE, REGEN, CHARGE, MONEY, BOLT }

    enum Kind {
        TRIP("VIAGEM"), FUEL("COMBUSTÍVEL"), EV("ELÉTRICO"), COST("CUSTO"), GUIDE("ANDROID AUTO"), SETTINGS("AJUSTES");
        final String label;
        Kind(String label) { this.label = label; }
    }

    static final class Row {
        final Icon icon;
        final String value, caption;
        Row(Icon icon, String value, String caption) {
            this.icon = icon;
            this.value = value;
            this.caption = caption;
        }
    }

    static final class Group {
        final Kind kind;
        final List<Row> rows = new ArrayList<>();
        Group(Kind kind) { this.kind = kind; }
        private Group add(Icon icon, String value, String caption) {
            rows.add(new Row(icon, value, caption));
            return this;
        }
    }

    /** The driver's units: each value with its unit, "—" when there is none. */
    interface Units {
        String fuel(JSONObject trip);
        String fuel(double kmPerL);
        String electric(double kwhPer100Km);
    }

    private TripStatGroups() {}

    /** {@code halts}: how many times the car stopped, -1 unknown; {@code stops}: its refuels and charges. */
    static List<Group> of(JSONObject t, int halts, JSONArray stops, JSONArray settings, NativePanelPrice.Cost cost, Units units) {
        List<Group> out = new ArrayList<>();
        if (t == null) return out;
        double km = t.optDouble("km");
        long drive = t.optLong("driveMs");
        double average = drive > 0 ? t.optDouble("kmIntegrated", km) * 3_600_000 / drive : Double.NaN;
        double max = t.optDouble("maxKmh");
        out.add(new Group(Kind.TRIP)
                .add(Icon.DISTANCE, NativePanelData.limit(km, 1, " km"), "Distância")
                .add(Icon.TIME, NativePanelData.duration(drive), "Tempo")
                .add(Icon.SPEED, average > 0 ? NativePanelData.limit(average, 0, " km/h") : NativePanelData.DASH, "Média")
                .add(Icon.SPEED, max > 0 ? NativePanelData.limit(max, 0, " km/h") : NativePanelData.DASH, "Máxima")
                .add(Icon.CLIMB, NativePanelData.limit(t.optDouble("climbM"), 0, " m"), "Subida")
                .add(Icon.STOPS, halts < 0 ? NativePanelData.DASH : Integer.toString(halts), "Paradas")
                .add(Icon.HARSH, t.optInt("harshAccel") + " / " + t.optInt("harshBrake"), "Bruscas"));

        double litres = t.optDouble("fuelL"), refuel = NativePanelTripStats.replenished(stops, false);
        Group fuel = new Group(Kind.FUEL)
                .add(Icon.USE, units.fuel(t), "Consumo")
                .add(Icon.FUEL, litres >= .05 ? NativePanelData.limit(litres, 2, " L") : "0 L", "Usado");
        if (refuel > 0) fuel.add(Icon.FUEL, NativePanelData.limit(refuel, 1, " L"), "Abastecido");
        out.add(fuel);

        double drawn = t.optDouble("kwhOut"), charge = NativePanelTripStats.replenished(stops, true);
        Group ev = new Group(Kind.EV)
                .add(Icon.USE, units.electric(t.optDouble("kwhPer100Km")), "Consumo")
                .add(Icon.BATTERY, NativePanelData.finite(drawn) ? NativePanelData.limit(drawn, 2, " kWh") : "0 kWh", "Usado")
                .add(Icon.SHARE, NativePanelData.limit(100 * t.optDouble("evShare"), 0, "%"), "Elétrico")
                .add(Icon.REGEN, NativePanelData.limit(t.optDouble("kwhIn"), 2, " kWh"), "Recuperado");
        if (charge > 0) ev.add(Icon.CHARGE, "+" + NativePanelData.limit(charge, 0, "% de bateria"), "Recarga");
        out.add(ev);

        if (cost != null && cost.known) out.add(new Group(Kind.COST)
                .add(Icon.FUEL, NativePanelPrice.money(cost.knownFuel ? cost.fuel : Double.NaN), "Combustível")
                .add(Icon.BOLT, NativePanelPrice.money(cost.knownElectric ? cost.electric : Double.NaN), "Energia")
                .add(Icon.MONEY, NativePanelPrice.money(cost.total()), cost.partial ? "Parcial" : "Total")
                .add(Icon.MONEY, km >= .5 ? NativePanelPrice.money(cost.total() / km) + "/km" : NativePanelData.DASH, "Por km"));

        if (t.optInt("guided") != 0) out.add(new Group(Kind.GUIDE)
                .add(Icon.NONE, t.optInt("arrived") != 0 ? "Chegou ao destino"
                        : t.optBoolean("open") ? "Rota da viagem atual" : "Navegação encerrada antes", "Android Auto")
                .add(Icon.NONE, leg(t, "plannedKm", "plannedS"), "Planejado")
                .add(Icon.NONE, leg(t, "guidedKm", "guidedS"), "Guiado"));

        Group changes = new Group(Kind.SETTINGS);
        for (int i = 0; settings != null && i < settings.length(); i++) {
            JSONObject s = settings.optJSONObject(i);
            if (s == null || !(s.optDouble("km") >= .05)) continue;
            double kmPerL = s.optDouble("kmPerL"), kwh = s.optDouble("kwhPer100Km");
            changes.add(Icon.NONE, NativePanelGlance.joined(NativePanelData.limit(s.optDouble("km"), 1, " km"),
                    NativePanelData.finite(kmPerL) ? units.fuel(kmPerL) : "",
                    NativePanelData.finite(kwh) ? units.electric(kwh) : ""), s.optString("label"));
        }
        if (!changes.rows.isEmpty()) out.add(changes);
        return out;
    }

    /** The same groups and captions: only values changed, so the drawn rows can be kept. */
    static boolean sameShape(List<Group> a, List<Group> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Group x = a.get(i), y = b.get(i);
            if (x.kind != y.kind || x.rows.size() != y.rows.size()) return false;
            for (int j = 0; j < x.rows.size(); j++) {
                if (!x.rows.get(j).caption.equals(y.rows.get(j).caption)) return false;
            }
        }
        return true;
    }

    private static String leg(JSONObject t, String km, String seconds) {
        return NativePanelGlance.joined(NativePanelData.limit(t.optDouble(km), 1, " km"),
                NativePanelData.duration(t.optLong(seconds) * 1000));
    }
}
