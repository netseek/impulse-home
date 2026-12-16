// Exercise the same Java formatter the native panel calls, without Android or a device.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';

const viewer = resolve(import.meta.dirname, '../app/src/main/java/com/havalh6/viewer');
const status = readFileSync(join(viewer, 'NativePanelStatus.java'), 'utf8');
assert.match(status, /return NativePanelData\.formatTirePressure\(bar\(i\), pressureUnit\);/);
const out = mkdtempSync(join(tmpdir(), 'tire-pressure-'));
try {
  const test = join(out, 'TirePressureTest.java');
  writeFileSync(test, `package com.havalh6.viewer;
class TirePressureTest {
    static void check(double bar, String unit, String expected) {
        String actual = NativePanelData.formatTirePressure(bar, unit);
        if (!expected.equals(actual))
            throw new AssertionError(bar + " bar in " + unit + ": expected " + expected + ", got " + actual);
    }

    public static void main(String[] args) {
        // 2.316 gives 33,5 if truncated after conversion or 33,4 if bar is rounded first.
        check(2.316, "psi", "33,6");
        check(2.282, "psi", "33,1");
        check(2.48922, "psi", "36,1");
        check(2.48922, "bar", "2,4");
        check(2.48922, "kpa", "248");
        check(Double.NaN, "psi", "—");
        check(Double.POSITIVE_INFINITY, "psi", "—");
    }
}
`);
  execFileSync('java', ['-m', 'jdk.compiler/com.sun.tools.javac.Main', '-encoding', 'UTF-8',
    '-d', out, join(viewer, 'NativePanelData.java'), test], { stdio: 'inherit' });
  execFileSync('java', ['-cp', out, 'com.havalh6.viewer.TirePressureTest'], { stdio: 'inherit' });
} finally {
  rmSync(out, { recursive: true, force: true });
}
console.log('tire-pressure-format: ok');
