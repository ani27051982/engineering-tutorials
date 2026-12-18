// Golden-file assertions. GOLDEN_UPDATE=1 rewrites the files from current behaviour (review the
// diff before committing); without it a missing or different file fails the test.
//
// Author: Animesh Kumar Dubey
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const GOLDEN_DIR = fileURLToPath(new URL('../regression/golden/', import.meta.url));

export function expectGolden(name: string, actual: unknown): void {
  const file = `${GOLDEN_DIR}${name}.json`;
  // Round-trip through JSON so undefined fields and class instances compare like the file does.
  const normalised: unknown = JSON.parse(JSON.stringify(actual));
  if (process.env.GOLDEN_UPDATE === '1') {
    mkdirSync(GOLDEN_DIR, { recursive: true });
    writeFileSync(file, `${JSON.stringify(normalised, null, 2)}\n`);
    return;
  }
  assert.ok(existsSync(file), `missing golden file ${name}.json (run: make golden)`);
  assert.deepEqual(normalised, JSON.parse(readFileSync(file, 'utf8')), `output differs from golden/${name}.json`);
}
