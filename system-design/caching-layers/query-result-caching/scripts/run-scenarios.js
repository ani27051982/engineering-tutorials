/**
 * Prints every worked example (the code that writes the golden files), for
 * `make run-all` and `npm run scenarios`.
 *
 *   node scripts/run-scenarios.js
 *
 * @author Animesh Kumar Dubey
 */

import { SECTIONS } from './report.js';
import { SCENARIOS } from './scenarios.js';

for (const [title, name, lines] of SECTIONS) {
  console.log(`\n== ${title}`);
  for (const l of lines(await SCENARIOS[name]())) console.log(`  ${l}`);
}
console.log('\nOK: every worked example ran');
