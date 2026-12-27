/**
 * Prints every worked example and checks what the README claims about it. `make run-all` runs this first.
 *
 *   node scripts/run-scenarios.js
 *
 * @author Animesh Kumar Dubey
 */

import { CLAIMS } from './claims.js';
import { SCENARIOS } from './scenarios.js';
import { TABLES, build } from './tables.js';

const results = {};
let broken = 0;
for (const [title, name] of [
  ['1. One request, and those that must not get through', 'one_request'], ['2. Shared, own, or mixed', 'three_models'], ['3. Packing by size', 'packing'], ['4. What size to plan for', 'sizing'], ['5. The noisy neighbour', 'noisy_neighbour'],
  ['6. Moving somebody who has outgrown their place', 'moving'], ['7. A new plan, or a few good moves', 'repacking'], ['8. Too big for any server', 'too_big'], ['9. Room for the customers of a dead server', 'spare_room'], ['10. Capacity', 'capacity'],
]) {
  console.log(`\n== ${title}`);
  results[name] = await SCENARIOS[name]();
  for (const [t, [file]] of Object.entries(TABLES)) if (file === name) console.log(`\n${build(t, results[name])}`);
  for (const [claim, holds] of CLAIMS[name] ?? []) {
    const ok = holds(results[name]);
    if (!ok) broken++;
    console.log(`${ok ? 'ok    ' : 'BROKEN'} ${claim}`);
  }
}
if (broken > 0) {
  console.error(`\n${broken} claims do not hold`);
  process.exit(1);
}
console.log('\nOK: every worked example ran, and every claim holds');
