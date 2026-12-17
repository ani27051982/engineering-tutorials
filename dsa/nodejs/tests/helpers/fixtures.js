/**
 * Shared regression helpers: read the shared JSON fixtures, replay
 * "operation script" fixtures against a data structure, and run the sorting
 * fixture against any sort.
 *
 * Later lessons READ this file; they should never need to edit it. Every
 * per-lesson difference is a parameter (the fixture path, a factory, the error
 * classes that count as an expected `"error"`).
 *
 * Not a test file itself (its name does not end in `.test.js`), so the
 * test runner never executes it directly.
 *
 * @module tests/helpers/fixtures
 *
 * @author Animesh Kumar Dubey
 */
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { EmptyCollectionError } from '../../datastructures/errors.js';

/** Absolute path of this language folder (dsa/nodejs), independent of the cwd. */
export const LANGUAGE_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');

/** Absolute path of the shared `dsa/fixtures/regression` folder. */
export const FIXTURES_ROOT = path.join(LANGUAGE_ROOT, '..', 'fixtures', 'regression');

/**
 * Error classes that, by default, a fixture value `"error"` stands for.
 * Pass your own list to {@link runScript} if a structure throws something else on purpose.
 * @type {ReadonlyArray<new (...args: any[]) => Error>}
 */
export const DEFAULT_EXPECTED_ERRORS = Object.freeze([RangeError, EmptyCollectionError]);

/**
 * Reads and parses a shared fixture file.
 * @param {string} relativePath path relative to `dsa/fixtures/regression`, with extension,
 *   e.g. `"algorithms/sorting.json"` or `"datastructures/array.json"`
 * @returns {any} parsed JSON
 * @throws {Error} if the file is missing or not valid JSON
 */
export function loadFixture(relativePath) {
  return JSON.parse(readFileSync(path.join(FIXTURES_ROOT, relativePath), 'utf8'));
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
 * @typedef {object} ScriptOptions
 * @property {ReadonlyArray<new (...args: any[]) => Error>} [expectedErrors]
 *   error classes that become the fixture value `"error"` (default {@link DEFAULT_EXPECTED_ERRORS})
 * @property {Record<string, string>} [methodNames]
 *   explicit fixture-op → method-name overrides when camelCase is not enough
 */

/**
 * Applies `ops` to `target` and returns one result per op, using the fixture
 * encoding: `null` for "returns nothing", `"error"` for an expected failure.
 *
 * Only the errors listed in `expectedErrors` become `"error"`. Anything else
 * (a TypeError from a misspelt method, say) is a real bug and is re-thrown so
 * the test fails loudly instead of "passing".
 *
 * @param {object} target freshly created data structure
 * @param {Array<[string, ...unknown[]]>} ops
 * @param {ScriptOptions} [options]
 * @returns {unknown[]}
 * @throws {TypeError} if an op has no matching method
 */
export function runScript(target, ops, { expectedErrors = DEFAULT_EXPECTED_ERRORS, methodNames = {} } = {}) {
  return ops.map(([op, ...args]) => {
    const name = methodNames[op] ?? toCamelCase(op);
    const method = /** @type {Record<string, unknown>} */ (target)[name];
    if (typeof method !== 'function') throw new TypeError(`no method ${name} for op ${op}`);
    try {
      const result = method.apply(target, args);
      return result === undefined ? null : result;
    } catch (error) {
      if (expectedErrors.some((ErrorClass) => error instanceof ErrorClass)) return 'error';
      throw error;
    }
  });
}

/**
 * Declares one `describe` block that replays every case of an operation-script
 * fixture (`{ cases: [{ name, ops, expected }] }`) against a fresh object.
 *
 * @param {string} relativePath e.g. `"datastructures/stack.json"`
 * @param {() => object} create factory returning a NEW, empty structure per case
 * @param {ScriptOptions} [options] forwarded to {@link runScript}
 * @returns {void}
 */
export function describeOpScriptFixture(relativePath, create, options) {
  describe(`fixture ${relativePath}`, () => {
    const { cases } = loadFixture(relativePath);
    it('has cases', () => assert.ok(cases.length > 0));
    for (const { name, ops, expected } of cases) {
      it(name, () => {
        assert.deepEqual(runScript(create(), ops, options), expected);
      });
    }
  });
}

/**
 * Declares one `describe` block that runs every case of
 * `algorithms/sorting.json` against `sort`, and checks the input is not mutated.
 *
 * @param {string} sortName shown in the test name, e.g. `"bubbleSort"`
 * @param {(input: readonly number[]) => number[]} sort
 * @returns {void}
 */
export function describeSortingFixture(sortName, sort) {
  describe(`fixture algorithms/sorting.json via ${sortName}`, () => {
    const { cases } = loadFixture('algorithms/sorting.json');
    it('has cases', () => assert.ok(cases.length > 0));
    for (const { name, input, expected } of cases) {
      it(name, () => {
        const before = [...input];
        assert.deepEqual(sort(input), expected);
        assert.deepEqual(input, before, 'input must not be mutated');
      });
    }
  });
}
