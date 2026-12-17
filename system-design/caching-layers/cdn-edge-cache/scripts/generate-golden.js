/**
 * `make golden`: regenerates tests/regression/golden/*.json from the worked
 * examples and the load simulation. Run it only when a change in the
 * numbers is intended, then review the diff.
 *
 *   node scripts/generate-golden.js
 *
 * @author Animesh Kumar Dubey
 */

import { mkdir, writeFile } from 'node:fs/promises';
import { runAll } from '../src/simulation.js';
import { SCENARIOS } from './scenarios.js';

const dir = new URL('../tests/regression/golden/', import.meta.url);
await mkdir(dir, { recursive: true });
const write = (name, value) => writeFile(new URL(`${name}.json`, dir), JSON.stringify(value, null, 2) + '\n');
for (const [name, fn] of Object.entries(SCENARIOS)) {
  await write(name, await fn());
  console.log(`wrote tests/regression/golden/${name}.json`);
}
await write('load_test', await runAll());
console.log('wrote tests/regression/golden/load_test.json');
