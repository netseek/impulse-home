#!/usr/bin/env node
/*
 * Idle media and navigation cards launch a saved default app.
 * With none saved, the tap opens the installed-app list; the same list is
 * the ⋯ row while the rail is in card edit.
 *
 * A linked Android Auto phone is not a track until this process has heard it,
 * so the idle card — and the default app on it — is what boot shows.
 *
 * Run: node scripts/test-default-app.mjs
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(fileURLToPath(new URL('..', import.meta.url)));
const html = readFileSync(resolve(root, 'index.html'), 'utf8').replace(/\r\n/g, '\n');
const java = readFileSync(
  resolve(root, 'app/src/main/java/com/havalh6/viewer/MainActivity.java'), 'utf8',
).replace(/\r\n/g, '\n');
const nowPlaying = readFileSync(
  resolve(root, 'app/src/main/java/com/havalh6/viewer/MediaNowPlaying.java'), 'utf8',
).replace(/\r\n/g, '\n');

function blockFrom(source, token, label = token) {
  const start = source.indexOf(token);
  assert.ok(start >= 0, `missing ${label}`);
  const brace = source.indexOf('{', start);
  let depth = 0;
  for (let i = brace; i < source.length; i++) {
    if (source[i] === '{') depth++;
    if (source[i] === '}' && --depth === 0) return source.slice(start, i + 1);
  }
  throw new Error(`unterminated ${label}`);
}

const openMedia = blockFrom(html, '  _openMediaApp(ev) {', 'media opener');
assert.match(openMedia, /s\.mediaCanLaunch && s\.mediaPackageName/,
  'a launchable session still opens the playing app');
assert.match(openMedia, /this\._launchPackage\(s\.mediaPackageName\)/,
  'the playing package is what gets launched');
assert.doesNotMatch(openMedia, /_openFocusedCard/,
  'a visible track that cannot be launched opens nothing: there is no MEDIA popup');
// The default is for an idle card only: every sign of an active player must return before it.
const defaultAt = openMedia.indexOf("this._launchDefaultOrPick('media')");
const guard = openMedia.slice(0, defaultAt);
for (const sign of ['s.mediaHasTrack', 's.mediaPlaying', 's.mediaTitle']) {
  assert.ok(guard.includes(sign), `${sign} must keep the saved default from opening`);
}
assert.ok(!guard.includes('s.mediaPackageName') || guard.indexOf('const active') < guard.indexOf('s.mediaPackageName'),
  'a bare package (an idle Bluetooth session) must not count as a player');
assert.match(openMedia, /this\._launchDefaultOrPick\('media'\)/,
  'an idle media card launches the saved default or asks for one');

const openNav = blockFrom(html, '  _openNavigationApp() {', 'navigation opener');
// Run the real opener and the projection choice it shares with the card's label.
const navProjection = blockFrom(html, '  _navProjection() {', 'navigation projection');
function tapNavigation(session, bridge = ['launchProjection', 'launchAppInPopup'], opener = openNav) {
  const calls = [];
  const B = Object.fromEntries(bridge.map((name) => [name, (arg) => calls.push(`${name}:${arg}`)]));
  const app = new Function('window', 'CAR_AA_PACKAGE',
    `return new (class {\n${navProjection}\n${opener}\n})();`)({ AppLauncherBridge: B }, 'aa.package');
  Object.assign(app, session, { _launchDefaultOrPick: (kind) => calls.push(`default:${kind}`) });
  app._openNavigationApp();
  return calls.join();
}
assert.equal(tapNavigation({ _aaSession: 'active' }), 'launchProjection:AA',
  'a live Android Auto session still raises projection, not a saved app');
assert.equal(tapNavigation({ _cpSession: 'active' }), 'launchProjection:CP',
  'a live CarPlay session raises CarPlay');
assert.equal(tapNavigation({ _aaSession: 'active', _cpSession: 'active' }), 'launchProjection:AA',
  'with both linked, Android Auto wins');
assert.equal(tapNavigation({ _navLive: { active: true } }), 'launchProjection:AA',
  'guidance on screen raises the projection');
assert.equal(tapNavigation({ _cpSession: 'active' }, ['launchAppInPopup']), 'launchAppInPopup:com.ts.carplay.app',
  'an older shell still opens the projection package');
assert.equal(tapNavigation({}), 'default:navigation', 'an idle card goes to the saved default');
assert.equal(tapNavigation({}, []), 'default:navigation', 'a missing bridge must not swallow the idle tap');
assert.notEqual(tapNavigation({ _aaSession: 'active' }, undefined, openNav.replace('      return;\n', '')),
  'launchProjection:AA', 'negative control: falling through would also open the saved default');
assert.match(openNav, /this\._launchDefaultOrPick\('navigation'\)/,
  'an idle navigation card launches the saved default or asks for one');
assert.ok(!openNav.includes('CAR_NAV_PACKAGE'),
  'the idle navigation card must not launch the fake navigation package');

const picker = blockFrom(html, '  _launchDefaultOrPick(kind) {', 'default launch');
assert.match(picker, /this\._launchPackage\(saved\.packageName\)/,
  'a saved default is launched');
assert.match(picker, /this\._openDefaultAppPicker\(kind, true\)/,
  'with nothing saved, the tap opens the list and will launch the pick');

const fromMenu = blockFrom(html, '  dockCommand(cmd) {', 'dock command');
assert.match(fromMenu, /case 'pickDefaultApp:media':\s*this\._openDefaultAppPicker\('media', false\)/,
  'the media ⋯ row opens the list without launching');
assert.match(fromMenu, /case 'pickDefaultApp:navigation':\s*this\._openDefaultAppPicker\('navigation', false\)/,
  'the navigation ⋯ row opens the list without launching');

const menu = blockFrom(html, '  _railEditMenuRows(cardId) {', 'rail edit menu');
assert.match(menu, /cardId === 'media' \|\| cardId === 'navigation'/,
  'only media and navigation offer a default app');
assert.match(menu, /command: 'pickDefaultApp:' \+ cardId/,
  'the ⋯ row names the card whose default it edits');

assert.match(html, /localStorage\.getItem\('h6_default_apps'\)/,
  'the choice is read back from the launcher preferences');
assert.match(html, /localStorage\.setItem\('h6_default_apps'/,
  'the choice is written where PersistBackup already mirrors localStorage');
assert.match(html, /APP PADRÃO · MÍDIA/, 'the media list names itself');
assert.match(html, /APP PADRÃO · NAVEGAÇÃO/, 'the navigation list names itself');
const choices = blockFrom(html, '  _defaultAppChoices(kind, catalog) {', 'default app choices');
assert.match(choices, /kind !== 'navigation'\) return list/,
  'the media list is the installed-app catalog unchanged');
const pinnedAt = choices.indexOf('const pinned = [');
const carPlayAt = choices.indexOf("label: 'CarPlay'");
const aaAt = choices.indexOf("label: 'Android Auto'");
assert.ok(pinnedAt >= 0 && carPlayAt > pinnedAt && aaAt > carPlayAt,
  'navigation leads with CarPlay, then Android Auto');
assert.match(choices, /packageName: 'com\.ts\.carplay\.app'/,
  'CarPlay is the projection package, not a guessed launcher entry');
assert.match(choices, /packageName: CAR_AA_PACKAGE/,
  'Android Auto uses the same package the live session already launches');
assert.match(html, /class="hv-default-app-pop"/, 'the list is the default-app popup');

const mediaView = blockFrom(html, '  _mediaWidgetView(item) {', 'media view');
assert.match(mediaView, /this\._defaultApp\('media'\)/,
  'an idle media widget must read the saved default app');
assert.match(mediaView, /mediaShowIdleIcon/,
  'an idle split widget must be able to show that app\'s icon');
assert.match(mediaView, /idleName \|\| 'Nada tocando'/,
  'with a saved app the idle title is its name; without one it stays Nada tocando');
assert.match(html, /class="hv-media-idle-icon"/, 'the idle icon is an img, not the disc');
assert.match(html, /defaultPackage: \(this\._defaultApp\('media'\) \|\| \{\}\)\.packageName/,
  'the rail payload carries the saved package');
assert.match(html, /defaultLabel: \(this\._defaultApp\('media'\) \|\| \{\}\)\.label/,
  'the rail payload carries the saved label');
assert.match(java, /optString\("defaultPackage"/,
  'native must read the saved package off the media card');
assert.match(java, /getApplicationIcon\(quickMediaDefaultPackage\)/,
  'the idle rail icon must be that package\'s own icon');
assert.match(java, /callViewerDock\(bodyCommand\)/,
  'an idle rail tap must run the card command, which opens the saved default');
assert.match(java, /!hasTrack && !needsListener && !quickMediaDefaultLabel\.isEmpty\(\)/,
  'with nothing playing the rail title is the saved app, not a leftover session name');
assert.match(java, /\? quickMediaDefaultLabel/,
  'the saved label is what the idle rail actually draws');

// A linked Android Auto phone keeps yesterday's title. That must not occupy
// the card — and therefore must not hide the default app — until this process
// has heard it. The latch is what lets a later pause stay on the card.
const winner = blockFrom(nowPlaying, '    MediaTrack winner() {', 'winner');
assert.match(winner, /if \(!countsAsNowPlaying\(t\)\) continue;/,
  'the winner must drop a snapshot the gate rejects');
assert.match(winner, /!isAndroidAutoTrack\(sessionTrack\) \|\| androidAutoHeard/,
  'a metadata-less Android Auto session must not name itself on the rail');
const gate = blockFrom(nowPlaying, '    private boolean countsAsNowPlaying(MediaTrack t) {', 'now-playing gate');
const otherSources = gate.indexOf('if (!isAndroidAutoTrack(t)) return true;');
const alreadyHeard = gate.indexOf('if (androidAutoHeard) return true;');
assert.ok(otherSources >= 0 && alreadyHeard > otherSources,
  'only Android Auto waits to be heard; every other source still counts');
assert.doesNotMatch(gate, /androidAutoHeard = true;/,
  'the position tick also calls winner(), so the gate itself must not latch');
assert.match(blockFrom(nowPlaying, '    private void emit() {', 'emit'),
  /if \(winner != null && isAndroidAutoTrack\(winner\)\) androidAutoHeard = true;/,
  'hearing Android Auto must latch when the card publishes it, so a later pause still shows the song');
const audible = blockFrom(nowPlaying, '    private boolean androidAutoAudible(MediaTrack track) {', 'audible test');
assert.match(audible, /track\.playing/,
  'a playing Android Auto state is enough to hear it');
assert.match(audible, /musicStreamActive\(\)/,
  'a paused flag still counts when the music stream is the thing that is audible');
assert.match(blockFrom(nowPlaying, '    private boolean musicStreamActive() {', 'music stream'),
  /isMusicActive\(\)/,
  'the stream check must be AudioManager.isMusicActive, not the play-state bit Android Auto gets wrong');
assert.match(nowPlaying, /musicStreamCachedAt != 0 && now - musicStreamCachedAt < 1000/,
  'the stream check is a binder call and winner() runs on the position tick, so it must be cached');
assert.match(audible, /sessionTrack\.playing/,
  'the music stream must not be credited to Android Auto while another session is playing');
assert.match(audible, /carPlayTrack\.playing/,
  'the music stream must not be credited to Android Auto while CarPlay is playing');
assert.match(gate, /return androidAutoAudible\(t\);/,
  'an unheard Android Auto track counts only while it is actually audible');
assert.doesNotMatch(gate.replace('return androidAutoAudible(t);', 'return true;'),
  /return androidAutoAudible\(t\);/,
  'negative control: skipping the audible test would accept a silent leftover');

assert.match(java, /private boolean isDefaultAppCommand\(String command\)/,
  'native must recognise the default-app command');
assert.match(java, /"pickDefaultApp:media"\.equals\(command\)/,
  'native relays the media row');
assert.match(java, /"pickDefaultApp:navigation"\.equals\(command\)/,
  'native relays the navigation row');
assert.match(java, /!isDefaultAppCommand\(command\)\) continue/,
  'a row native does not recognise is still dropped');

console.log('default-app contracts: ok');
