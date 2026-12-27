/**
 * `make golden`: writes tests/regression/golden/*.json again. Only when a change of the numbers is intended; look at
 * the diff afterwards. With names as arguments, only those.
 *
 * @author Animesh Kumar Dubey
 */

import { mkdir, writeFile } from 'node:fs/promises';
import { SCENARIOS } from './scenarios.js';

const dir = new URL('../tests/regression/golden/', import.meta.url);
await mkdir(dir, { recursive: true });
const wanted = process.argv.slice(2);
for (const [name, run] of Object.entries(SCENARIOS)) {
  if (wanted.length > 0 && !wanted.includes(name)) continue;
  await writeFile(new URL(`${name}.json`, dir), `${JSON.stringify(await run(), null, 1)}\n`);
  console.log(`wrote tests/regression/golden/${name}.json`);
}
