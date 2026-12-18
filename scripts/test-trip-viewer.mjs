/*
 * The trip viewer (docs/features/trip-viewer.md): the telemetry readers it shares with the car
 * through tripKit.js, the car's player reading the same helpers, the trip figures (VIAGENS → DADOS)
 * and their icons shared the same way, the one-file build, and the trip
 * box of a trip's MP4 read back the way the page reads it. Each check is negative-controlled.
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';
import { buildTripViewer } from './build-trip-viewer.mjs';

const root = resolve(fileURLToPath(new URL('..', import.meta.url)));
const KIT_SRC = readFileSync(resolve(root, 'tripKit.js'), 'utf8');
const HTML = readFileSync(resolve(root, 'index.html'), 'utf8');
const PAGE = readFileSync(resolve(root, 'trip-viewer', 'viagens.html'), 'utf8');
// eslint-disable-next-line no-new-func
const loadKit = (src) => { const w = {}; new Function('window', 'module', 'self', src)(w, undefined, undefined); return w.TripKit; };

const T0 = 1796730185000;
const TLM = [
  'H6TLM 1 ' + (T0 + 445) + ' cam-20261208-084305.mp4',
  '#k spd car.basic.car_speed',
  '0 spd 10',
  '0 nav {"v":1}',
  '0 L.fuel_low 1',
  '500 spd 10',
  '500 spd 20',
  '1000 gear 2',
  '58000 spd 30',
  '5000 spd 99',
].join('\n');

const CHECKS = {
  'a clip log lands on the timeline as the car reads it': (K) => {
    const d = K.addTlm({}, TLM, 60000, T0, 60000);
    // Shifted by the header's 445 ms, repeated values and skipped ids dropped, nothing after the end.
    assert.deepEqual(d.spd, { t: [60445, 61445, 120445], v: ['10', '20', '30'] });
    assert.deepEqual(d.gear, { t: [62445], v: ['2'] });
    assert.equal(d.nav, undefined);
    assert.equal(d['L.fuel_low'], undefined);
    assert.deepEqual(K.addTlm({}, 'not telemetry\n0 spd 1', 0, T0, 1000), {});
  },
  'the trip samples fill the gaps between clips only': (K) => {
    const pts = [[T0, -22.9, -43.1, 5, 40, 3.2, 1, 6.5, 0, 1], [T0 + 30000, -22.91, -43.11, 5, 50, -1, 4, 0.8, 0, 2], [T0 + 64000, -22.95, -43.15, 5, 88, 9, 1, 9, 0, 2.5], [T0 + 70000, -22.92, -43.12, 5, 60, 2, 1, 7, 0, 3]];
    const d = K.addTripPoints({ spd: { t: [65000], v: ['77'] } }, pts, T0, 100000, [[60000, 69000]]);
    // 64 s is inside the clip's video: the clip's own 77 stays, the sample's 88 does not.
    assert.deepEqual(d.spd, { t: [0, 30000, 65000, 70000], v: ['40', '50', '77', '60'] });
    assert.deepEqual(d.fuelI.v, ['{1,6.5}', '{4,0.8}', '{1,7}']);
    assert.equal(d.lat.v[0], '-22.900000');
  },
  'the panel reads gear, mode, lamps and battery power as the car does': (K) => {
    assert.deepEqual(['2', '3', '4', '1', null].map(K.gearLabel), ['D', 'P', 'R', 'N', '']);
    assert.equal(K.flowLabel('x|regen'), 'Regenerando');
    assert.equal(K.flowLabel(null), 'Potência');
    assert.deepEqual([K.lampOn('1'), K.lampOn('0'), K.lampOn(''), K.lampOn(null)], [true, false, false, false]);
    const kw = K.playerKw({ hvA: { t: [10, 20], v: ['10', '-5'] }, hvV: { t: [0], v: ['400'] }, kw: { t: [15], v: [7] } });
    assert.deepEqual(kw, { t: [10, 15, 20], v: [4, 7, -2] });
  },
  'a trip\'s figures come out in the car\'s groups, with its icons': (K) => {
    const fmt = {
      km: (v) => v + ' km', duration: (ms) => ms / 60000 + ' min', fuel: () => '14 km/L', ev: () => '4 kWh/100', pct: (v) => Math.round(v * 100) + '%',
      fixed: (v, d) => Number(v).toFixed(d).replace('.', ','),
      settings: (segs) => K.settingRows(segs, { km: (v) => v + ' km', fuel: (v) => v + ' km/L', ev: (v) => v + ' kWh' }),
    };
    const t = { km: 10, driveMs: 1200000, maxKmh: 69, climbM: NaN, stops: 6, harshAccel: 3, harshBrake: 0, fuelL: 0.684, kwhOut: 1.84, kwhIn: 1.45, evShare: 0.43 };
    const detail = { stops: [{ kind: 'refuel', amount: 30 }, { kind: 'charge', amount: 40 }, { kind: 'charge', amount: 2 }], settingSegments: [{ label: 'Normal · EV', km: 8 }, { label: 'Sport', km: 0.01 }] };
    const rows = K.tripStats(t, detail, fmt);
    const v = (g, k) => (rows.find((r) => r.g === g && r.k === k) || {}).v;
    assert.equal(v('trip', 'VELOC. MÉDIA'), '30 km/h');
    assert.equal(v('trip', 'SUBIDA'), '—');
    assert.equal(v('trip', 'PARADAS'), '6');
    assert.equal(K.tripStats(Object.assign({}, t, { stops: [] }), detail, fmt).find((r) => r.k === 'PARADAS').v, '—', 'a list is not a count');
    // The km by what moved the car, adding up to the trip; unknown says so.
    const oneKm = K.tripStats(t, detail, Object.assign({}, fmt, { km: (x) => Number(x).toFixed(1) + ' km' })).filter((r) => r.k === 'DISTÂNCIA').map((r) => r.v);
    assert.deepEqual([oneKm[2], oneKm[1]], ['4.3 km · 43%', '5.7 km · 57%']);
    assert.ok(!rows.some((r) => r.k === '% ELÉTRICO'), 'the share is with its km');
    const none = K.tripStats({ km: 0, driveMs: 0 }, null, fmt).filter((r) => r.k === 'DISTÂNCIA').map((r) => r.v);
    assert.deepEqual(none, ['0 km', '—', '—']);
    assert.equal(v('fuel', 'USADO'), '0,68 L');
    assert.equal(v('fuel', 'ABASTECIDO'), '30,0 L');
    assert.equal(v('ev', 'RECARREGADO'), '+42% de bateria');
    assert.equal(K.tripStats(t, null, fmt).some((r) => r.k === 'ABASTECIDO' || r.k === 'RECARREGADO'), false);
    const groups = K.statGroups(rows);
    assert.deepEqual(groups.map((g) => g.label), ['VIAGEM', 'COMBUSTÍVEL', 'ELÉTRICO', 'AJUSTES']);
    assert.deepEqual(groups[3].rows.map((r) => r.k), ['Normal · EV'], 'a stretch under 50 m is left out');
    const used = (g) => groups.find((x) => x.cls === g).rows.find((r) => r.k === 'USADO');
    assert.equal(used('fuel').i, K.STAT_ICONS.fuel);
    assert.equal(used('ev').i, K.STAT_ICONS.battery);
    assert.ok(groups.slice(0, 3).every((g) => g.rows[0].s === 'Distância' && g.rows[0].i === K.STAT_ICONS.dist));
  },
  'city against road needs 2 km a side and says which way the fuel went': (K) => {
    const f = { kmPerL: (b) => b.km / b.fuelL, fuel: (v) => v.toFixed(1), ev: (v) => v.toFixed(1) };
    const s = K.citySplit({ km: 4, evKm: 3, iceKm: 1, fuelL: 0.2 }, { km: 6, evKm: 0, iceKm: 6, fuelL: 0.5 }, f);
    assert.equal(s.city.pct, 40);
    assert.equal(s.city.evPct, 75);
    assert.equal(s.city.fuel, '20.0');
    assert.match(s.insight, /^Combustível por km: 67% maior na estrada/);
    assert.equal(K.citySplit({ km: 1.5, fuelL: 0.1 }, { km: 6, fuelL: 0.5 }, f).city.fuel, 'poucos dados');
    assert.equal(K.citySplit(null, { km: 6 }, f), null);
  },
};

const MUTANTS = [
  ['Math.abs(epoch - clipStart) < 10000 ? epoch - clipStart : 0', '0'],
  ["if (n && s.v[n - 1] === value) continue;", ''],
  ['if (t > end) break;', ''],
  ['if (!(at >= 0 && at <= total) || inside(at)) return;', 'if (!(at >= 0 && at <= total)) return;'],
  ["return g === 2 ? 'D' : g === 3 ? 'P'", "return g === 3 ? 'D' : g === 2 ? 'P'"],
  ['for (var k = 0; k < gap.t.length; k++) all.push([gap.t[k], gap.v[k]]);', ''],
  ["if (refuelL > 0) rows.push({ g: 'fuel', k: 'ABASTECIDO'", "if (refuelL >= 0) rows.push({ g: 'fuel', k: 'ABASTECIDO'"],
  ["return (sp.kind === 'charge') === charge;", "return sp.kind === 'charge';"],
  ["var fixed = f.fixed || function (v, d) { return Number(v).toFixed(d); };", "var fixed = function (v, d) { return Number(v).toFixed(d); };"],
  ['return Number(g.km) >= 0.05;', 'return true;'],
  ["k: 'DISTÂNCIA', v: driven(1 - evShare)", "k: 'DISTÂNCIA', v: driven(evShare)"],
  ["isFinite(share) ? f.km(", "true ? f.km("],
  ["var hit = STAT_LABELS[group + ':' + k] || STAT_LABELS[k]", 'var hit = STAT_LABELS[k]'],
  ['if (!last || last.g !== g) {', 'if (!last) {'],
  ['var enough = km >= 2;', 'var enough = km >= 1;'],
  ["insight = 'Combustível por km: ' + Math.round(Math.abs(diff) * 100) + '% ' + (diff < 0 ? 'menor' : 'maior')", "insight = 'Combustível por km: ' + Math.round(Math.abs(diff) * 100) + '% ' + (diff > 0 ? 'menor' : 'maior')"],
];

const take = (name) => {
  const start = PAGE.indexOf(name);
  assert.ok(start >= 0, 'page has ' + name);
  const brace = PAGE.indexOf('{', start);
  let depth = 0;
  for (let i = brace; i < PAGE.length; i++) {
    if (PAGE[i] === '{') depth++;
    if (PAGE[i] === '}' && --depth === 0) return PAGE.slice(start, i + 1);
  }
  throw new Error('unterminated ' + name);
};

const K = loadKit(KIT_SRC);
let ran = 0;
for (const [name, fn] of Object.entries(CHECKS)) { fn(K); ran++; console.log('ok -', name); }
for (const [from, to] of MUTANTS) {
  assert.ok(KIT_SRC.includes(from), `mutant anchor present: ${from}`);
  const M = loadKit(KIT_SRC.replace(from, to));
  const caught = Object.values(CHECKS).some((fn) => { try { fn(M); return false; } catch (e) { return true; } });
  assert.ok(caught, `mutant survived: ${to || '(removed) ' + from}`);
}
console.log(`ok - ${MUTANTS.length} mutants caught`);

// The car's player reads the same helpers: one copy of each rule.
const playerKw = HTML.includes('const kw = TripKit.playerKw(p.data);') && !HTML.includes("+this._recAt(p, 'hvV', a.t[i])");
const gear = HTML.includes("set(r.gear, TripKit.gearLabel(at('gear')));") && !HTML.includes("g === 2 ? 'D' : g === 3 ? 'P'");
assert.ok(playerKw && gear && HTML.includes('const on = (id) => TripKit.lampOn(at(id));'), 'the car player reads TripKit for kW, gear and lamps');
// The lamp and gauge icons: one list in the kit, none drawn inline on either side.
assert.ok(HTML.includes('TripKit.PLAYER_LAMPS.map(') && HTML.includes('TripKit.PLAYER_ICONS.soc') && !HTML.includes('M10 6 4 12l6 6'), 'the car player draws the kit\'s icons');
assert.ok(PAGE.includes('K.PLAYER_LAMPS.map(') && PAGE.includes('K.PLAYER_ICONS[id]') && !PAGE.includes('M10 6 4 12l6 6'), 'the viewer draws the kit\'s icons');
assert.deepEqual(K.PLAYER_LAMPS.map((l) => l.id), ['turnL', 'bsdL', 'lowB', 'highB', 'hazard', 'doors', 'fog', 'bsdR', 'turnR']);
for (const id of K.PLAYER_LAMPS.map((l) => l.id)) assert.ok(HTML.includes("r." + id + ".classList.toggle('on'"), 'the car lights ' + id);
// A car data file's clip plays from its off: 0 for a stick's own clip file, the box's atMs inside a cloud MP4.
assert.ok(PAGE.includes('off: Number(c.off) || 0 }));') && !PAGE.includes(': null, off: 0 }));'), 'a data file\'s clip keeps its place in the file');
assert.ok(PAGE.includes('K.playerKw(d)') && PAGE.includes('K.addTlm(d, c.tlm') && PAGE.includes('K.gearLabel(at('), 'the viewer reads TripKit for the same');
ran++;
console.log('ok - the car player and the viewer share the panel rules');

// The trip page's own figures: the chart's scales, AJUSTES as a timeline, a refuel's facts.
{
  const helpers = "const n1 = (v, d = 1) => (isFinite(v) ? Number(v).toFixed(d).replace('.', ',') : '–');\n"
    + "const n0 = (v) => (isFinite(v) ? Math.round(v).toLocaleString('pt-BR') : '–');\n"
    + "const money = (v) => (isFinite(v) ? 'R$ ' + n1(v, 2) : '—');\n";
  const fns = new Function('K', helpers + [take('function axisTicks'), take('function settingRuns'), take('function settingSpans'), take('function stopFacts')].join('\n')
    + '\nreturn { axisTicks, settingRuns, settingSpans, stopFacts };')(K);
  // Round values on the scales and the grid: -30..40 kW reads -20, 0, 20, 40, not quarters of 17.5.
  assert.deepEqual(K.niceTicks(-30, 40, 4), [-20, 0, 20, 40]);
  assert.deepEqual(K.niceTicks(0, 80, 4), [0, 20, 40, 60, 80]);
  assert.deepEqual(K.niceTicks(93, 97, 4), [93, 94, 95, 96, 97]);
  assert.deepEqual(fns.axisTicks(-30, 40).map((x) => x[1]), ['-20', '0', '20', '40']);
  assert.deepEqual(fns.axisTicks(0, 0.4).map((x) => x[1]), ['0,0', '0,1', '0,2', '0,3', '0,4'], 'a small step keeps a decimal');
  // The smooth line: one point per few pixels, the mean of its samples; a gap splits it.
  const runs0 = K.smoothRuns({ t: [0, 1, 2, 3, 10, 13, 14], v: [0, 2, NaN, 5, 6, 8, 10] }, (t) => t * 10, (v) => v, 25);
  assert.deepEqual(runs0, [[[5, 1]], [[30, 5], [75, 5], [100, 6], [135, 9]]], 'a gap splits; a long wait holds its value; 130 and 140 px share a bucket');
  const carCharts = HTML.split('TripKit.drawChart(').slice(1).map((x) => x.slice(0, 300));
  assert.ok(carCharts.length >= 2 && carCharts.every((x) => !/smooth/.test(x)) && PAGE.includes('smooth: true, grid'), 'the smooth look is the viewer\'s; the car keeps its steps');
  assert.ok(PAGE.includes("box.addEventListener('pointerleave', () => { hideTip(); if (leaveFn) leaveFn(); });") && PAGE.includes('showTip(xOf(ev))'), 'a tip follows the pointer');
  // One trip page with its video: the chart's clock (from its first sample) and the trip's (from
  // its start) map both ways, so playing moves the cursor and a click on the chart seeks the video.
  const clock2 = new Function(take('function chartClock') + '\n' + PAGE.split('\n').find((l) => l.startsWith('const onChartClock')) + '\nreturn { chartClock, onChartClock };')();
  const clk = clock2.chartClock({ timed: true, start: 1000060000 }, 1000000000);
  assert.equal(clk.toTrip(0), 60000, 'the chart starts a minute into the trip');
  assert.equal(clk.toChart(clk.toTrip(12345)), 12345);
  assert.equal(clock2.chartClock({ timed: false, start: 5 }, 0), null, 'a chart drawn by sample has no clock');
  assert.deepEqual(clock2.onChartClock({ t: [60000, 90000], v: [1, 2] }, clk), { t: [0, 30000], v: [1, 2] }, 'the clips\' lines on the chart\'s clock');
  assert.ok(PAGE.includes("if (trip) leave = tripPage(trip, m[1] === 'video');") && !PAGE.includes('function playerPage'), 'the video link opens the trip page, video shown');
  assert.ok(PAGE.includes("x.classList.toggle('novideo', !videoOn); x.classList.toggle('nomap', !mapOn);") && PAGE.includes('localStorage.setItem(VIDEO_KEY') && PAGE.includes('localStorage.setItem(MAP_KEY'),
    'the video and the map hide, the other takes the row; the choices are kept');
  assert.ok(PAGE.includes('const media = el(\'div\', { cls: \'media\' }, hasVideo ? screen : null, strip, mapBox, el(\'div\', { cls: \'box mapfoot\' }, mChips, legend));')
    && PAGE.includes('grid-template-areas: "screen map" "strip foot"'), 'the moment under the video, the map\'s colours under the map');
  assert.ok(PAGE.includes('@container (min-width: 1300px)') && PAGE.includes('.strip .s-row { display: contents; }'), 'the moment on one line where it is wide');
  assert.ok(PAGE.includes('set(vclk, timeOf(start + P.t));') && PAGE.includes('.media:not(.novideo) .strip .clk { display: none; }'), 'the clock on the picture');
  assert.ok(PAGE.includes("r.v12.classList.toggle('low', v12 < 12);") && !PAGE.includes("'bateria 12 V: '"), 'the 12 V battery as a battery');
  assert.ok(PAGE.includes("el('small', {}, 'Ext'), r.tOut = el('b')") && PAGE.includes('r.temps.hidden = !isFinite(out) && !isFinite(inside);') && !PAGE.includes("'° fora'"), 'the temperatures: a thermometer, Ext and Int');
  assert.ok(PAGE.includes("const ic = kw < 0 ? 'regen' : mode === 'Motor' ? 'fuel' : 'bolt';") && PAGE.includes("el('small', { cls: 'cap' }, 'Instantâneo')") && PAGE.includes("el('div', { cls: 's-gauges' }, gauge('soc', 'Bateria'), gauge('fuel', 'Tanque'))"), 'power and consumption as figures with icons, the gauges to the right');
  assert.ok(PAGE.includes("draggable: !!dragFn") && PAGE.includes("car.on('drag', () => { if (dragFn) dragFn(car.getLngLat()); });") && PAGE.includes('map.onCarDrag((ll, end) => {'), 'dragging the car scrubs');
  {
    const src = PAGE.slice(PAGE.indexOf('function routeAt('), PAGE.indexOf("const VIDEO_KEY"));
    const fns = new Function(src + 'return { routeAt, routeNearest };')();
    const R = [{ t: 0, lon: 0, lat: 0 }, { t: 100, lon: 1, lat: 0 }];
    assert.deepEqual(fns.routeAt(R, 25), [0.25, 0], 'the car between two fixes far apart');
    assert.equal(fns.routeAt(R, 200), null);
    assert.equal(Math.round(fns.routeNearest(R, 0.6, 0.1).t), 60, 'a point beside a long stretch goes to its middle, not to a fix');
    const twice = [{ t: 0, lon: 0, lat: 0 }, { t: 100, lon: 1, lat: 0 }, { t: 200, lon: 0, lat: 0 }];
    assert.equal(Math.round(fns.routeNearest(twice, 0.5, 0, 140).t), 150, 'a drag stays on the pass it is on');
  }
  {
    assert.ok(PAGE.includes('placeCar(P.t, P.following && !P.dragging);') && PAGE.includes('placeCar(T, P.following);') && !PAGE.includes("'Seguir'"), 'centring the car is not only while it plays');
    assert.ok(PAGE.includes("extentBtn.addEventListener('click', () => { setFollow(false); moved = false; fit(); });"), 'the whole route again');
  }
  assert.ok(PAGE.includes('if (P.hover != null) return;') && PAGE.includes('chart.onLeave(() => { P.hover = null; paint(true); });'), 'the strip follows the pointer, then playback again');
  const segs = [
    { t: 0, endT: 600000, label: 'Normal · EVP', powerMode: 1, km: 8, fuelL: 0.4, kwhOut: 1, kwhIn: 0.2, driveMs: 1 },
    { t: 600000, endT: 700000, label: 'Normal · EVP', powerMode: 1, km: 0, fuelL: 0, kwhOut: 0, kwhIn: 0, driveMs: 1 },
    { t: 700000, endT: 1000000, label: 'Eco · EV', powerMode: 3, km: 2, fuelL: 0, kwhOut: 0.3, kwhIn: 0.1, driveMs: 1, kmPerL: null, kwhPer100Km: 10 },
  ];
  const runs = fns.settingRuns(segs);
  assert.equal(runs.length, 2, 'one label, one row');
  assert.equal(runs[0].km, 8);
  assert.equal(runs[0].endT, 700000, 'the joined stretch ends where its last part did');
  assert.equal(runs[0].kmPerL, 20);
  assert.equal(Math.round(runs[0].kwhPer100Km), 10);
  assert.equal(runs[1].kmPerL, null, 'no fuel, no rate');
  assert.equal(segs[0].km, 8, 'the trip itself is left as it was');
  const spans = fns.settingSpans({ startMs: 0, endMs: 1000000, settingSegments: segs });
  assert.deepEqual(spans.map((x) => [x.drive, x.power, Math.round(x.from), Math.round(x.width)]), [['Normal', 'pw-evp', 0, 70], ['Eco', 'pw-ev', 70, 30]]);
  assert.deepEqual(fns.stopFacts({ kind: 'refuel', amount: 30, before: 10, after: 90 }, 6), { charge: false, what: '+30,0 L', levels: '10% → 90%', cost: 'R$ 180,00' });
  assert.deepEqual(fns.stopFacts({ kind: 'charge', amount: 45, before: 20, after: 65 }, 6), { charge: true, what: '+45%', levels: '20% → 65%', cost: '' });
  assert.deepEqual(fns.stopFacts({ kind: 'charge', amount: 45, before: 20, after: 65 }, 6, 0.5, 34), { charge: true, what: '≈15,3 kWh', levels: '20% → 65%', cost: 'R$ 7,65' }, 'a charge in kWh once the pack is measured');
  assert.equal(fns.stopFacts({ kind: 'refuel' }, 6).what, 'Abastecimento');
  // Wired: the car's groups without the two drawn here, the price editor in CUSTO, the stops on the map.
  assert.ok(PAGE.includes('Object.assign({}, STAT_FORMAT, { settings: null, split: null })'), 'AJUSTES and CIDADE E ESTRADA are drawn once');
  assert.ok(PAGE.includes('if (settings && cost) line.after(settings);') && PAGE.includes('[stopsList(t), settings && !cost ? settings : null, splitCard(t)]')
    && PAGE.includes('{ cost: priceEditor(paintCards) }'), 'AJUSTES beside CUSTO, then the refuels and CIDADE E ESTRADA');
  assert.ok(PAGE.includes('map.setStops(') && PAGE.includes('K.cost(t, p.fuel, p.kwh)'));
  const carPrices = /const H6_DEFAULT_ENERGY_PRICES = \{\s*fuel: ([\d.]+),\s*kwh: ([\d.]+),\s*\};/.exec(HTML);
  assert.ok(carPrices, 'the car\'s default prices');
  assert.deepEqual(K.DEFAULT_PRICES, { fuel: Number(carPrices[1]), kwh: Number(carPrices[2]) }, 'the viewer costs trips at the car\'s default prices');
  ran++;
  console.log('ok - the trip page: scales, settings timeline, refuels and cost');
}

// A sync app's "Impulse Viagens (1).html" reads "viagens (1).js" beside it: the page's own loader, run.
{
  const m = /<script>\s*(\/\/ A sync app[\s\S]*?)<\/script>/.exec(PAGE);
  assert.ok(m, 'the numbered-copy loader is in the page');
  const load = (path, trips) => {
    const wrote = [];
    new Function('window', 'location', 'document', m[1])({ IMPULSE_TRIPS: trips }, { pathname: path }, { write: (h) => wrote.push(h) });
    return wrote.join('');
  };
  assert.equal(load('/G:/Impulse/Impulse%20Viagens%20(1).html'), '<script src="viagens%20(1).js"></script>');
  assert.equal(load('/G:/Impulse/Impulse%20Viagens%20(12).html'), '<script src="viagens%20(12).js"></script>');
  assert.equal(load('/G:/Impulse/Impulse%20Viagens.html'), '', 'the plain page has viagens.js only');
  assert.equal(load('/G:/Impulse/Impulse%20Viagens%20(1).html', {}), '', 'viagens.js found: nothing more');
  ran++;
  console.log('ok - a numbered copy of the page reads its numbered data');
}

// VIAGENS → DADOS: the car's screen and the viewer's trip page draw the kit's rows, groups and icons.
const carStats = ['TripKit.tripStats(t, detail, {', 'return TripKit.statIcon(group, r);', 'return TripKit.statGroups(rows);', 'return TripKit.citySplit(city, road, {', 'return TripKit.settingRows(segments, {'];
for (const call of carStats) assert.ok(HTML.includes(call), 'the car reads ' + call);
assert.ok(!HTML.includes('const ICONS = { bars:') && !HTML.includes("{ g: 'trip', k: 'DISTÂNCIA'"), 'the rows and icons are not also in index.html');
assert.ok(PAGE.includes('K.statGroups(K.tripStats(') && PAGE.includes('K.statIcon(g.cls, row)'), 'the viewer draws the same');
// The history page adds trips up itself: electric km never above the total, refuels and charges counted.
// eslint-disable-next-line no-new-func
const sumTrips = new Function('K', 'return ' + take('function sumTrips'))(K);
const sum = sumTrips([{ km: 4, evKm: 4.2, fuelL: 0, stops: [{ kind: 'charge', amount: 30 }] }, { km: 6, evKm: 1, fuelL: 0.5, stops: [{ kind: 'refuel', amount: 20 }] }]);
assert.deepEqual([sum.km, sum.evKm, sum.refuels, sum.refuelL, sum.charges, sum.chargePct], [10, 5, 1, 20, 1, 30]);
assert.equal(sum.iceKmPerL, 10, 'engine km per litre leaves the electric km out');
{
  // The charges the car missed: a rise between two trips at the same odometer, and nothing else.
  // eslint-disable-next-line no-new-func
  const { missedCharges, packKwh } = new Function(take('function missedCharges') + '\n' + take('function packKwh') + '\nreturn { missedCharges, packKwh };')();
  const trip = (startMs, socStart, socEnd, odoStart, odoEnd, stops) => ({ startMs, socStart, socEnd, odoStart, odoEnd, stops: stops || [], km: odoEnd - odoStart, kwhOut: (socStart - socEnd) * 0.34, kwhIn: 0 });
  const missedOf = (list) => Array.from(missedCharges(list).values(), (s) => [s.t, s.before, s.after, s.amount]);
  const before = trip(1, 60, 20, 100, 150);
  assert.deepEqual(missedOf([trip(2, 90, 80, 150, 160), before]), [[2, 20, 90, 70]], 'in any order');
  assert.deepEqual(missedOf([before, trip(2, 90, 80, 150, 160, [{ kind: 'charge', amount: 70 }])]), [], 'a recorded charge is not counted twice');
  assert.deepEqual(missedOf([before, trip(2, 90, 80, 163, 170)]), [], 'a drive missing between them: the engine may have charged it');
  assert.deepEqual(missedOf([before, trip(2, 27, 20, 150, 160)]), [], 'a small rise is the gauge');
  const withMissed = [before, trip(2, 90, 80, 150, 160)];
  const total = sumTrips(withMissed, missedCharges(withMissed));
  assert.deepEqual([total.charges, total.missed, total.chargePct], [1, 1, 70]);
  // The pack as TripStore measures it: three trips of 10 points or more, or nothing.
  assert.ok(Math.abs(packKwh([before, trip(2, 90, 80, 150, 160), trip(3, 80, 60, 160, 170), trip(4, 60, 55, 170, 175)]) - 34) < 1e-9);
  assert.ok(Number.isNaN(packKwh(withMissed)));
}
{
  // The periods: their dates, their bars, the one before, and what an average divides by.
  const at = PAGE.indexOf('const MONTHS = [');
  const names = PAGE.slice(at, PAGE.indexOf('/**', at));
  // eslint-disable-next-line no-new-func
  const { histPeriod, dayKey } = new Function(names + take('function histPeriod') + '\nreturn { histPeriod, dayKey };')();
  const first = new Date(2026, 8, 17, 8);
  const of = (id, now = new Date(2026, 11, 18, 13)) => {
    const p = histPeriod(id, now, first);
    return [dayKey(p.from), dayKey(p.to), p.buckets.length, p.elapsed, p.prev && dayKey(p.prev.from), p.prev && dayKey(p.prev.to)];
  };
  assert.deepEqual(of('7d'), ['2026-12-12', '2026-12-19', 7, 7, '2026-12-05', '2026-12-12']);
  assert.deepEqual(of('mes'), ['2026-12-01', '2027-01-01', 31, 18, '2026-11-01', '2026-11-19'], 'a running month against the same days');
  assert.deepEqual(of('mes-passado'), ['2026-11-01', '2026-12-01', 30, 30, '2026-10-01', '2026-11-01']);
  assert.deepEqual(of('2026-09'), ['2026-09-01', '2026-10-01', 30, 14, '2026-08-01', '2026-09-01'], 'days before the first trip are not in the average');
  assert.deepEqual(of('ano'), ['2026-01-01', '2027-01-01', 12, 4, '2025-01-01', '2025-12-19']);
  assert.deepEqual(of('ano-passado'), ['2025-01-01', '2026-01-01', 12, 1, '2024-01-01', '2025-01-01']);
  assert.deepEqual(of('12m'), ['2026-01-01', '2027-01-01', 12, 4, '2025-01-01', '2026-01-01']);
  assert.deepEqual(of('all'), ['2026-09-01', '2027-01-01', 4, 4, null, null]);
  assert.deepEqual(of('mes-passado', new Date(2027, 0, 31)).slice(0, 2), ['2026-12-01', '2027-01-01'], 'January looks back a year');
  assert.deepEqual(of('mes', new Date(2027, 2, 31)).slice(4), ['2027-02-01', '2027-03-01'], 'the 31st against a shorter month is all of it');
  // Every period on the page, and any month, has an address.
  const routeRe = new RegExp(/const hist = \/(.+)\/\.exec/.exec(PAGE)[1]);
  for (const id of [.../const HIST_RANGES = (.+);/.exec(PAGE)[1].matchAll(/\['([^']+)'/g)].map((x) => x[1]).concat('2026-10')) {
    assert.equal((routeRe.exec('#/historico/' + id) || [])[1], id, 'the address of ' + id);
  }
  // A step to the month or year beside it stays inside what was recorded.
  // eslint-disable-next-line no-new-func
  const { histPeriod: period, histStep } = new Function(names + take('function histPeriod') + take('function histStep') + '\nreturn { histPeriod, histStep };')();
  const now = new Date(2026, 11, 18), old = new Date(2024, 8, 17);
  const steps = (id, from = first) => [-1, 1].map((by) => histStep(period(id, now, from), by, now, from));
  assert.deepEqual(steps('mes'), ['2026-11', null]);
  assert.deepEqual(steps('2026-09'), [null, '2026-10']);
  assert.deepEqual(steps('ano'), [null, null]);
  assert.deepEqual(steps('ano-passado', old), ['2024', 'ano']);
  assert.deepEqual(steps('2024', old), [null, 'ano-passado']);
  assert.deepEqual(steps('30d'), [null, null]);
  for (const id of ['2024', '2026-11']) assert.equal((routeRe.exec('#/historico/' + id) || [])[1], id);
}
{
  // City and road: the car's where it has them, the estimate from the route unless it is turned off.
  const ruleAt = PAGE.indexOf('const ROAD_RULE = ');
  const rule = PAGE.slice(ruleAt, PAGE.indexOf('\n', ruleAt) + 1);
  // eslint-disable-next-line no-new-func
  const fns = new Function(rule + 'const estimates = new WeakMap();\n' + ['estimateSplit', 'splitOf', 'sumSides', 'splitCounts', 'barParts', 'levelPoints', 'rulerTicks', 'sideOf', 'listTrips'].map((f) => take('function ' + f)).join('\n')
    + '\nconst MONTHS = ["JAN", "FEV", "MAR", "ABR", "MAI", "JUN", "JUL", "AGO", "SET", "OUT", "NOV", "DEZ"];\nreturn { ROAD_RULE, estimateSplit, splitOf, sumSides, splitCounts, barParts, levelPoints, rulerTicks, sideOf, listTrips };')();
  // The estimate follows the car's own rule.
  const java = readFileSync(resolve(root, 'app/src/main/java/com/havalh6/viewer/RoadClassifier.java'), 'utf8');
  const constant = (name) => Number(new RegExp(name + ' = ([\\d_]+)').exec(java)[1].replace(/_/g, ''));
  const R = fns.ROAD_RULE;
  assert.deepEqual([R.enterKmh, R.enterMs, R.noStopMs, R.exitKmh, R.exitMs],
    ['ROAD_ENTER_KMH', 'ROAD_ENTER_MS', 'ROAD_NO_STOP_MS', 'ROAD_EXIT_KMH', 'ROAD_EXIT_MS'].map(constant), 'RoadClassifier and the estimate agree');
  // A route of 10 s steps at each speed: [kmh, steps, fuelMode, rate].
  const routeOf = (legs) => {
    let t = 0, lat = -22.9;
    const rows = [[lat, -43, legs[0][0], 10, legs[0][2], legs[0][3], 0, t]];
    legs.forEach(([kmh, n, mode, rate]) => { for (let i = 0; i < n; i++) { t += 10000; lat -= kmh / 360 / 111.195; rows.push([lat, -43, kmh, 10, mode, rate, 0, t]); } });
    return rows;
  };
  const trip = { startMs: 1, km: 20, evKm: 5, fuelL: 1, kwhOut: 4, kwhIn: 1, driveMs: 1200000, route: routeOf([[40, 30, 4, 0], [100, 60, 1, 6], [0, 6, 4, 0], [40, 30, 4, 0]]) };
  const e = fns.estimateSplit(trip);
  assert.ok(Math.abs(e.city.km + e.road.km - 20) < 1e-9, 'the parts are the trip');
  // 100 km/h counts as road 30 s in: 57 or 58 of its 60 steps, of 23.3 km in all.
  assert.ok(Math.abs(e.road.km / 20 - 16 / 23.33) < 0.02, 'road ' + e.road.km);
  assert.ok(e.road.fuelL > 0.9 && Math.abs(e.road.fuelL + e.city.fuelL - 1) < 1e-9, 'the fuel goes where it was burned');
  assert.ok(e.city.evKm > 4.9 && e.road.evKm < 0.1, 'electric where no fuel flowed');
  assert.ok(e.city.kwhOut + e.road.kwhOut < 4, 'standing still is in neither');
  const after = fns.estimateSplit({ km: 10, fuelL: 1, route: routeOf([[100, 60, 4, 0], [0, 3, 4, 0], [60, 60, 1, 6]]) });
  assert.ok(Math.abs(after.city.km / 10 - 10.8 / 26.7) < 0.03, 'a stop ends the road, 60 km/h does not start it: ' + after.city.km);
  const burned = fns.estimateSplit({ km: 10, fuelL: 1.2, route: routeOf([[40, 30, 1, 6], [100, 60, 1, 6]]) });
  assert.ok(Math.abs(burned.city.fuelL - 0.25) < 0.03, 'the running rate is per 100 km: ' + burned.city.fuelL);
  assert.equal(fns.estimateSplit({ km: 5, route: routeOf([[40, 30, 4, 0]]).map((r) => r.slice(0, 6)) }), null, 'a route with no times');
  assert.equal(fns.splitOf(trip, false), null, 'not estimated with the estimate off');
  assert.equal(fns.splitOf(trip, true).estimated, true);
  const own = { startMs: 2, km: 10, evKm: 10, fuelL: 0, kwhOut: 2, kwhIn: 0, city: { km: 9, kwhOut: 2 }, road: { km: 0 }, route: trip.route };
  assert.equal(fns.splitOf(own, true), own, "the car's figures over the estimate");
  const off = fns.sumSides([trip, own], false), on = fns.sumSides([trip, own], true);
  assert.deepEqual([off.km, off.tripKm, off.estimated, on.tripKm, on.estimated], [9, 10, 0, 30, 1]);
  assert.ok(off.est.city.km === 0 && Math.abs(on.est.city.km - e.city.km) < 1e-9 && Math.abs(on.city.km - 9 - e.city.km) < 1e-9, 'what is estimated is in the sum and apart');
  // What the legend and the (i) go by: nothing missing, nothing to explain.
  const noTimes = { km: 4, route: [] };
  assert.deepEqual(fns.splitCounts([own], true), { own: 1, estimated: 0, none: 0, missing: 0 });
  assert.deepEqual(fns.splitCounts([trip, own, noTimes, { km: 0 }], true), { own: 1, estimated: 1, none: 1, missing: 2 });
  assert.deepEqual(fns.splitCounts([trip, own, noTimes], false), { own: 1, estimated: 0, none: 2, missing: 2 });
  assert.ok(/let histEstimate = true;\ntry \{ histEstimate = localStorage\.getItem\(NO_ESTIMATE_KEY\) !== '1'/.test(PAGE.replace(/\r/g, '')), 'estimated unless turned off');
  // The bars: the parts add up to the bar, what has no split says so, and R$/km is over each part's own km.
  const costOf = (o) => ({ fuel: (o.fuelL || 0) * 6, ev: (o.kwhOut - (o.kwhIn || 0)) * 1, total: (o.fuelL || 0) * 6 + (o.kwhOut - (o.kwhIn || 0)) });
  const all = sumTrips([trip, own]);
  assert.deepEqual(fns.barParts('km', 'energy', all, off, costOf), { ev: 15, ice: 15 });
  assert.deepEqual(fns.barParts('cost', 'energy', all, off, costOf), { ev: 5, ice: 6 });
  assert.deepEqual(fns.barParts('km', 'road', all, off, costOf), { city: 10, road: 0, rest: 20, cityEst: 0, roadEst: 0 });
  assert.deepEqual(fns.barParts('cost', 'road', all, off, costOf), { city: 2, road: 0, rest: 9, cityEst: 0, roadEst: 0 });
  const rates = fns.barParts('rate', 'energy', all, off, costOf);
  assert.ok(Math.abs(rates.ev + rates.ice - 11 / 30) < 1e-9, 'the two stack to the R$/km');
  const perKm = fns.barParts('rate', 'road', all, off, costOf);
  assert.ok(Math.abs(perKm.city - 2 / 9) < 1e-9 && Number.isNaN(perKm.road), 'nothing said of a road not driven');
  assert.ok(perKm.cityEst === 0 && perKm.roadEst === 0);
  // With the estimate: the hatched part is the estimated trip's, and a rate with any of it is hatched whole.
  const km = fns.barParts('km', 'road', all, on, costOf), spent = fns.barParts('cost', 'road', all, on, costOf), both = fns.barParts('rate', 'road', all, on, costOf);
  const f = on.tripKm / on.km;
  assert.ok(Math.abs(km.cityEst - e.city.km * f) < 1e-9 && Math.abs(km.city - (9 + e.city.km) * f) < 1e-9 && km.roadEst === km.road, 'km: ' + km.cityEst);
  assert.ok(Math.abs(spent.cityEst - costOf(e.city).total) < 1e-9 && Math.abs(spent.city - spent.cityEst - 2) < 1e-9 && Math.abs(spent.roadEst - spent.road) < 1e-9, 'R$: ' + spent.cityEst);
  assert.ok(both.cityEst === both.city && both.roadEst === both.road && both.city > 0 && both.road > 0);
  // The list: by date or distance, either way; a trip is of the side most of its km were on, and one with no side says so.
  {
    const L = [
      { startMs: 1, km: 5, city: { km: 5 }, road: { km: 0 } },
      { startMs: 2, km: 80, city: { km: 20 }, road: { km: 60 } },
      { startMs: 3, km: 30, city: { km: 20 }, road: { km: 10 } },
      { startMs: 4, km: 5 },
      { ...trip, startMs: 5 },
    ];
    const list = (o, estimate = true) => { const x = fns.listTrips(L, { video: false, side: 'all', by: 'date', desc: true, ...o }, (t) => t.startMs === 3, estimate); return [x.trips.map((t) => t.startMs).join(), x.unknown]; };
    assert.deepEqual(list({}), ['5,4,3,2,1', 0]);
    assert.deepEqual(list({ desc: false }), ['1,2,3,4,5', 0]);
    assert.deepEqual(list({ by: 'km' }), ['2,3,5,4,1', 0], 'the same distance: the newest first');
    assert.deepEqual(list({ by: 'km', desc: false }), ['4,1,5,3,2', 0]);
    assert.deepEqual(list({ side: 'city' }), ['3,1', 1]);
    assert.deepEqual(list({ side: 'road' }), ['5,2', 1], 'the estimate says where an older trip went');
    assert.deepEqual(list({ side: 'road' }, false), ['2', 2], 'unless it is turned off');
    assert.deepEqual(list({ video: true, side: 'road' }), ['', 0]);
    assert.equal(L.map((t) => t.startMs).join(), '1,2,3,4,5', 'the trips given stay as they were');
  }
  // The ruler: the level in order, what went in as a step, and no return to the gauge's old reading.
  const lv = (list, missed) => fns.levelPoints(list, missed || new Map(), 'fuelPct', 'refuel');
  const a = { startMs: 10, endMs: 20, fuelPctStart: 30, fuelPctEnd: 8 }, b = { startMs: 40, endMs: 50, fuelPctStart: 8, fuelPctEnd: 95 };
  assert.deepEqual(lv([b, a]), [[10, 30], [20, 8], [40, 8], [50, 95]]);
  const refuel = (t) => ({ kind: 'refuel', t, before: 8, after: 100 });
  assert.deepEqual(lv([a, { ...b, stops: [refuel(30), { kind: 'charge', t: 30, before: 1, after: 2 }] }]), [[10, 30], [20, 8], [30, 8], [30, 100], [50, 95]]);
  assert.deepEqual(lv([a, { ...b, stops: [refuel(45)] }]), [[10, 30], [20, 8], [40, 8], [45, 8], [45, 100], [50, 95]]);
  const ticks = (from, to) => fns.rulerTicks(from.getTime(), to.getTime()).map((x) => x[1]);
  assert.deepEqual(ticks(new Date(2026, 10, 1), new Date(2026, 11, 1)), ['5', '10', '15', '20', '25']);
  assert.deepEqual(ticks(new Date(2026, 8, 17), new Date(2027, 1, 10)), ['OUT', 'NOV', 'DEZ', '2027', 'FEV']);
}
ran++;
console.log('ok - the car\'s trip figures and the viewer\'s are one copy');

// The pictures in the car's popup: packed with the app, and small (they are only read when the popup opens).
for (const pic of ['exemplo.webp', 'exemplo-historico.webp']) {
  assert.ok(readFileSync(resolve(root, 'trip-viewer', pic)).length < 80 * 1024, pic + ' is small');
  assert.ok(readFileSync(resolve(root, 'scripts', 'prepare-android-www.mjs'), 'utf8').includes("'" + pic + "'")
    && readFileSync(resolve(root, 'app', 'build.gradle'), 'utf8').includes('rootProject.file("trip-viewer/' + pic + '")'), pic + ' is in the APK');
}
assert.ok(readFileSync(resolve(root, 'app', 'build.gradle'), 'utf8').includes('include "trip-viewer/exemplo*.webp"'), 'both pictures are synced');
ran++;
console.log('ok - the sample pictures ship with the app');

// One file: every marked tag inlined, the car's data file left as a plain script beside it.
const built = buildTripViewer();
assert.ok(!/ data-inline>/.test(built), 'nothing left to inline');
assert.ok(built.includes('<script src="viagens.js"></script>'), 'the car data file stays a reference');
assert.ok(built.includes('window.TripKit') || built.includes('root.TripKit = kit'), 'tripKit.js is inside');
assert.ok(built.includes('maplibregl'), 'MapLibre is inside');
const pageScript = built.slice(built.lastIndexOf("<script>\n'use strict';") + 8, built.lastIndexOf('</script>'));
// eslint-disable-next-line no-new-func
new Function(pageScript);
ran++;
console.log('ok - the build is one file and its script parses');

// The trip box, as TripMp4 lays it out: [ftyp][mdat][uuid: TRIP_UUID + gzip(JSON)], read by the page's own code.
const uuid = Buffer.from([0x49, 0x6d, 0x70, 0x54, 0x72, 0x69, 0x70, 0x56, 0x9c, 0x41, 0x7e, 0x02, 0xb5, 0x33, 0x0d, 0x68]);
const box = (type, body) => { const h = Buffer.alloc(8); h.writeUInt32BE(8 + body.length); h.write(type, 4, 'latin1'); return Buffer.concat([h, body]); };
const doc = { format: 'impulse-trip-video', version: 1, part: 1, parts: 1, clips: [{ start: T0, atMs: 0, ms: 60000, tlm: TLM }], trip: null };
const mp4 = Buffer.concat([box('ftyp', Buffer.from('isom0000')), box('mdat', Buffer.alloc(1000)), box('uuid', Buffer.concat([uuid, gzipSync(JSON.stringify(doc))]))]);
const uuidLine = PAGE.split('\n').find((l) => l.startsWith('const TRIP_UUID'));
// eslint-disable-next-line no-new-func
const readTripBox = new Function(uuidLine + '\nreturn ' + take('async function readTripBox'))();
const read = await readTripBox(new Blob([mp4]));
assert.deepEqual(read, doc);
assert.equal(await readTripBox(new Blob([box('ftyp', Buffer.from('isom0000')), box('mdat', Buffer.alloc(10))])), null);
const wrong = Buffer.from(mp4);
wrong[mp4.length - (gzipSync(JSON.stringify(doc)).length + 16) + 3] ^= 1;
assert.equal(await readTripBox(new Blob([wrong])), null, 'another uuid box is not ours');
ran++;
console.log('ok - the page reads a trip MP4\'s box');
console.log(`${ran} checks passed`);
