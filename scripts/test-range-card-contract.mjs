/* Source-level contract for the integrated Range card. */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(fileURLToPath(new URL('..', import.meta.url)));
// Line endings are normalised on read. index.html and MainActivity.java are
// stored LF and checked out CRLF on Windows, so a source contract that
// hardcodes either one passes or fails depending on which command last
// rewrote the file. Two of these tests had already broken that way.
const html = readFileSync(resolve(root, 'index.html'), 'utf8').replace(/\r\n/g, '\n');
const native = readFileSync(resolve(root, 'app/src/main/java/com/havalh6/viewer/MainActivity.java'), 'utf8').replace(/\r\n/g, '\n');

function method(name) {
  const start = html.indexOf(`  ${name}(`);
  assert.ok(start >= 0, `missing ${name}()`);
  const brace = html.indexOf('{', start);
  let depth = 0;
  for (let i = brace; i < html.length; i++) {
    if (html[i] === '{') depth++;
    if (html[i] === '}' && --depth === 0) return html.slice(start, i + 1);
  }
  throw new Error(`unterminated ${name}()`);
}

for (const token of [
  "{ id: 'range', title: 'Autonomia', action: 'openRange' }", "case 'openRange':",
  'focusedCardIsRange', 'h6_range_unit',
  'CAR_SIGNALS.evRange', 'CAR_SIGNALS.fuelRange',
]) assert.ok(html.includes(token), `missing ${token}`);
// Demo range data must say it is simulated and not the vehicle (by property, not by exact wording).
const RANGE_DEMO_LABEL = /'DEMO · (?=[^']*SIMULAD)(?=[^']*NÃO É DO VEÍCULO)[^']+'/;
const rangeTelemetry = method('_rangeTelemetry');
assert.match(rangeTelemetry, RANGE_DEMO_LABEL, 'demo range data must be labelled simulated and not the vehicle');
assert.doesNotMatch(rangeTelemetry.replace('NÃO É DO VEÍCULO', ''), RANGE_DEMO_LABEL, 'negative control');
assert.ok(!/NOT VEHICLE/.test(rangeTelemetry), 'visible provenance is Portuguese');
for (const name of ['_rangeTelemetry', '_rangeDistanceUnit', '_openRangeCard']) {
  assert.ok(method(name).includes(name), `range method contract ${name}`);
}
assert.ok(native.includes('"openRange"'), 'Android native shell must accept Range action');
// The popup root keeps its class whatever else it gains (the maximised view adds one).
assert.ok(/class="hv-range-focus[\s"]/.test(html), 'missing the hv-range-focus popup root');
// Forecast check: the history estimate reaches native on a timer, and the expanded popup draws what native recorded.
assert.ok(/\.setRangeForecast\(/.test(method('_startRangeForecastReporter')), 'history estimate must be reported to TripBridge.setRangeForecast');
assert.ok(html.slice(html.indexOf('async componentDidMount()'), html.indexOf('async componentDidMount()') + 4000).includes('this._startRangeForecastReporter()'), 'the reporter must start at mount, not only when a range widget renders');
assert.ok(/\.getRangeCycles\(/.test(method('_rangeCycles')), 'the expanded popup reads TripBridge.getRangeCycles');
assert.ok(/this\._rangeBurnView\(/.test(method('_rangeWidgetView')), 'the range popup view carries the forecast check');
assert.ok(html.includes('{{ focusedRangeBurnSocPath }}') && html.includes('{{ focusedRangeBurnRef0Path }}') && html.includes('{{ focusedRangeWideToggle }}'), 'expanded range popup markup is missing');
assert.ok(method('_rangeBurnView').includes("rangeBurnYMax: '100%'") && method('_rangeBurnView').includes('rangeBurnSocPath') && method('_rangeBurnView').includes('X(p.ev)'), 'burn chart plots battery level against EV km with one reference diagonal');
assert.ok(/this\._rangeBurnSeries\(/.test(method('_rangeBurnView')), 'hybrid stretches are split out of the burn');
assert.ok(method('_rangeBurnSeries').includes('plotPts') && method('_rangeBurnSeries').includes('rechargeOffset'), 'display trajectory removes recharge jumps without changing real battery samples');
assert.ok(html.includes('hv-range-burn-hero') && html.includes('focusedRangeBurnKwh100') && html.includes('focusedRangeBurnForecast'), 'C3 hero and kWh/100 are in the popup');
assert.ok(html.includes('{{ focusedRangeBurnForecast }}</strong>') && html.includes('EV / carga') && !html.includes('esta carga @100%'), 'hero is this charge forecast, not the burn-rate equivalent');
assert.ok(html.includes('focusedRangeBurnHistFull100') && html.includes('focusedRangeBurnRemaining') && html.includes('class="hv-rb-hyb"') && html.includes('height="240"'), 'hybrid stretch is a column between the chart horizontal lines');
assert.ok(html.includes('Bateria real') && method('_rangeBurnView').includes("'Histórico por carga'") && method('_rangeBurnView').includes("'Veículo'") && html.includes('rangeBurnRefLegend') && !html.includes('>SOC</span>'), 'chart legend uses driver language, not SOC');
assert.ok(method('_rangeBurnView').includes('this._rangeBurnForecast(') && method('_rangeBurnForecast').includes('allTimeAvg100') && method('_rangeBurnForecast').includes('carRemain') && html.includes('rangeBurnForecast') && html.includes('rangeBurnRemaining'), 'remaining follows all-time history or the car estimate');
assert.ok(!html.includes('focusedRangeBurnVLineRefPath'), 'clean chart has no unexplained vertical reference line');
assert.ok(html.includes('focusedRangeBurnUnitLo') && /diff-badge\.better[^{]*\{[^}]*background:\s*#22c55e/.test(html), 'C3 unit casing and solid badge match the mockup');
assert.ok(/kind: 'ev', flex: Math\.max\(evKm/.test(html), 'mix bar aggregates to EV|híbrido totals');
assert.ok(/\.hv-range-focus\.wide\s*\{[^}]*flex-direction:\s*row/.test(html), 'extended Autonomia keeps gauges left and opens Ciclo to the right');
assert.ok(/\.hv-range-focus\.wide\s*>\s*\.hv-range-2x2-body\s*\{[^}]*flex:\s*0 0 calc\(var\(--hv-pop-width/.test(html), 'compact gauges keep the compact frame width when extended');
assert.ok(!/\.hv-range-focus\.wide\s*>\s*\.hv-range-2x2-body\s*\{[^}]*display:\s*none/.test(html), 'extended Autonomia must not hide the original gauges');
assert.ok(method('_openFocusedCard').includes('this._forcePopupWide(type)') && method('_forcePopupWide').includes("h6_range_popup_wide") && method('_forcePopupWide').includes("h6_energy_popup_wide") && method('_forcePopupWide').includes("h6_climate_popup_wide"), 'range, consumo and clima popups open extended');
assert.ok(!method('_openFocusedCard').includes("h6_range_popup_wide', '0'"), 'opening Autonomia must not force the compact popup');
assert.ok(html.includes('h6_range_compact_face') && html.includes('>CONSUMO</button>') && html.includes('>GRÁFICO</button>'), 'compact popup and widget can show consumption info or the cycle chart');
assert.ok(html.includes('wg.rangeBurnYMax') && html.includes('class="hv-range-burn-chart"') && html.includes('wg.rangeBurnForecast') && html.includes('histórico por carga') && html.includes('EV / carga'), 'widget chart keeps the popup plot and the stats above it');
assert.ok(html.includes('stageRangeOpen') && html.includes("_setRangeCompactFace('info')") && html.includes("_setRangeDistanceUnit('km')") && html.includes('>Todos</small>') && method('_openRangeSettings').includes('rangeSettingsOpen: true'), 'holding a range widget edits the shared face and unit beside the card');
assert.ok(/role="button"[^>]*class="hv-range-card/.test(html), 'range widget is not a native button, so the card long-press still fires');
assert.ok(/focusedRangeWide/.test(html) && html.includes('sc-if value="{{ focusedRangeWide }}"'), 'Ciclo chart markup is gated behind the extended popup flag');
assert.ok(!html.includes('ciclo-only'), 'Ciclo is a right-hand panel, not a replacement card');
assert.ok(!html.includes('focusedRangeBurnRisePath'), 'rise tags were dropped from the C3d hero');
assert.ok(!html.includes('Curva de exemplo') && !html.includes('h6_range_demo_burn') && !/_setRangeDemoBurn\s*\(/.test(html), 'demo burn is automatic only — no settings toggle');
assert.ok(/\.hv-card-focus\s*>\s*\.hv-range-settings\s*\{[^}]*max-width:\s*none/.test(html), 'range settings overlay fills the popup like consumo');
assert.ok(/\.hv-range-settings\s*~\s*\.hv-range-focus\s*\{[^}]*display:\s*none/.test(html), 'range body hides while settings occupy the popup');
assert.ok(/histEvKmNum: !demo && hasHistEv/.test(method('_rangeTelemetry')), 'only a real history estimate may be reported, never demo or the OEM fallback');
assert.ok(!method('_rangeTelemetry').includes('this._powerSource()'), 'range freshness cannot inherit generic power flow');
console.log('range-card contracts: ok');

assert.doesNotMatch(rangeTelemetry.replace('SIMULADO', ''), RANGE_DEMO_LABEL, 'negative control: simulation must be explicit');
