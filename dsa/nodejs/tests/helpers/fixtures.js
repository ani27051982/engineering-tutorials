/**
 * Helpers for reading the shared regression fixtures and replaying
 * "operation script" fixtures against a data structure.
 *
 * Not a test file itself (its name does not end in `.test.js`), so the
 * test runner never executes it directly.
 *
 * @module tests/helpers/fixtures
 */
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { EmptyCollectionError } from '../../datastructures/errors.js';

/** Absolute path of this language folder (dsa/nodejs), independent of the cwd. */
export const LANGUAGE_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');

/**
 * Reads `../fixtures/regression/<name>.json` relative to the language folder.
 * @param {string} name file name without extension, e.g. `"array"`
 * @returns {any} parsed JSON
 */
export function loadFixture(name) {
  const file = path.join(LANGUAGE_ROOT, '..', 'fixtures', 'regression', `${name}.json`);
  return JSON.parse(readFileSync(file, 'utf8'));
}

/**
 * Converts a fixture operation name to the JavaScript method name: `index_of` → `indexOf`.
 * @param {string} name
 * @returns {string}
 */
export function toCamelCase(name) {
  return name.replace(/_([a-z])/g, (_, letter) => letter.toUpperCase());
}

/**
 * Applies `ops` to `target` and returns one result per op, using the fixture
 * encoding: `null` for "returns nothing", `"error"` for an expected failure.
 *
 * Only the errors our structures throw on purpose (RangeError, EmptyCollectionError)
 * become `"error"`. Anything else (a TypeError from a misspelt method, say) is a
 * real bug and is re-thrown so the test fails loudly instead of "passing".
 *
 * @param {object} target freshly created data structure
 * @param {Array<[string, ...unknown[]]>} ops
 * @returns {unknown[]}
 */
export function runScript(target, ops) {
  return ops.map(([op, ...args]) => {
    const method = /** @type {Record<string, unknown>} */ (target)[toCamelCase(op)];
    if (typeof method !== 'function') throw new TypeError(`no method ${toCamelCase(op)} for op ${op}`);
    try {
      const result = method.apply(target, args);
      return result === undefined ? null : result;
    } catch (error) {
      if (error instanceof RangeError || error instanceof EmptyCollectionError) return 'error';
      throw error;
    }
  });
}
