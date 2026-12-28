import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runBrowserTest } from './browser-test.mjs';

const html = readFileSync(new URL('../index.html', import.meta.url), 'utf8');

function cssFrom(source) {
  const page = source.match(/\.hv-desktop-page \{[^}]+\}[\s\S]*?body\.hv-desk-sliding \.hv-desktop-page\.slide-to \{[^}]+\}/);
  const map = source.match(/\.hv-widget-card > \.hv-map3d \{[\s\S]*?\.hv-widget-card\.hv-map-3d \.hv-map3d \{[^}]+\}/);
  assert.ok(page, 'desktop page visibility CSS');
  assert.ok(map, 'idle map visibility CSS');
  return page[0] + '\n' + map[0];
}

async function browserCheck(css) {
  const equal = (actual, expected, message) => {
    if (actual !== expected) throw new Error(message);
  };
  const style = document.createElement('style');
  style.textContent = css;
  document.head.appendChild(style);

  function mount(pageClass, cardReady) {
    const page = document.createElement('div');
    page.className = 'hv-desktop-page' + (pageClass ? ' ' + pageClass : '');
    const card = document.createElement('div');
    card.className = 'hv-widget-card' + (cardReady ? ' hv-map-3d' : '');
    const map = document.createElement('div');
    map.className = 'hv-map3d maplibregl-map';
    const canvas = document.createElement('canvas');
    canvas.className = 'maplibregl-canvas';
    map.appendChild(canvas);
    card.appendChild(map);
    page.appendChild(card);
    document.body.appendChild(page);
    return canvas;
  }

  const hidden = mount('', true);
  const active = mount('active', true);
  const pending = mount('active', false);
  equal(getComputedStyle(hidden).visibility, 'hidden', 'cached desktop hides a ready MAPA canvas');
  equal(getComputedStyle(active).visibility, 'visible', 'active desktop shows a ready MAPA canvas');
  equal(getComputedStyle(pending).visibility, 'hidden', 'unready MAPA stays hidden on the active desktop');

  document.body.classList.add('hv-desk-sliding');
  const from = mount('slide-from', true);
  const to = mount('slide-to', true);
  equal(getComputedStyle(from).visibility, 'visible', 'slide-from keeps the MAPA canvas visible');
  equal(getComputedStyle(to).visibility, 'visible', 'slide-to keeps the MAPA canvas visible');
  return {};
}

runBrowserTest(browserCheck, cssFrom(html));
assert.throws(
  () => runBrowserTest(browserCheck, cssFrom(html.replace(
    '.hv-widget-card.hv-map-3d .hv-map3d { visibility: inherit; }',
    '.hv-widget-card.hv-map-3d .hv-map3d { visibility: visible; }',
  ))),
  /cached desktop hides a ready MAPA canvas/,
  'negative control: visibility:visible leaks the cached map',
);
console.log('PASS idle MAPA hides with cached desktops, stays on during a slide + negative control');
