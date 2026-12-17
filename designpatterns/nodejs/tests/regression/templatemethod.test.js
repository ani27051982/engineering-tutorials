// Regression: fixtures/regression/templatemethod.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture, ERROR } from '../helpers/fixtures.js';
import { createExporter, ExportError } from '../../behavioral/templatemethod/data-exporter.js';

const fixture = loadFixture('templatemethod');

for (const c of fixture.cases) {
  test(`templatemethod: ${c.name}`, () => {
    let actual;
    try {
      const result = createExporter(c.format, c.columns).export(c.rows);
      actual = { lines: [...result.lines], steps: [...result.steps] };
    } catch (err) {
      assert.ok(err instanceof ExportError, String(err));
      actual = ERROR;
    }
    assert.deepEqual(actual, c.expected);
  });
}
