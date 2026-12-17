/**
 * Regenerates tests/regression/golden/*.json from scripts/scenarios.js.
 *
 *   node scripts/generate-golden.js     (or: make golden)
 *
 * Run it only when a behaviour change is intended, and review the diff.
 *
 * @author Animesh Kumar Dubey
 */

import { mkdir, writeFile } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { all } from './scenarios.js';

const outDir = join(dirname(fileURLToPath(import.meta.url)), '..', 'tests', 'regression', 'golden');
await mkdir(outDir, { recursive: true });
const golden = await all();
for (const name of Object.keys(golden).sort()) {
  const path = join(outDir, `${name}.json`);
  await writeFile(path, JSON.stringify(golden[name], null, 2) + '\n');
  console.log(`wrote ${path}`);
}
