// Shared helpers for the Node.js connect tests: which databases this run may use, and golden files.
//
// DBS (comma-separated, default all six) works exactly like the Python suite's: a test for a
// database that is not listed is SKIPPED, never failed, so a CI job per database can run
// `make test DBS=<that one>`. Golden files live with the Python ones in
// databases/tests/regression/golden/connect-nodejs-<db>.txt; GOLDEN_UPDATE=1 rewrites them.
//
// Author: Animesh Kumar Dubey

import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { collector } from '../books.js';

export const ALL_DBS = ['postgresql', 'mysql', 'oracle', 'sqlserver', 'mongodb', 'redis'];
export const GOLDEN_DIR = join(dirname(fileURLToPath(import.meta.url)), '..', '..', '..', 'tests', 'regression', 'golden');

export function selectedDbs(env = process.env) {
  return (env.DBS ?? ALL_DBS.join(',')).split(',').map((d) => d.trim()).filter(Boolean);
}

/** For node:test's `skip` option: false when the database is selected, otherwise the reason. */
export const skipUnless = (db) => (selectedDbs().includes(db) ? false : `${db} not in DBS`);

/** Run demo(out) and return everything it printed. */
export async function capture(demo) {
  const out = collector();
  await demo(out);
  return out.text();
}

export function assertGolden(name, actual) {
  const file = join(GOLDEN_DIR, `${name}.txt`);
  if (process.env.GOLDEN_UPDATE === '1') {
    mkdirSync(GOLDEN_DIR, { recursive: true });
    writeFileSync(file, actual);
    return;
  }
  assert.ok(existsSync(file), `missing golden file ${file} (run \`make golden\`)`);
  assert.equal(actual, readFileSync(file, 'utf8'), `output drifted from ${file} (run \`make golden\` if intended)`);
}
