/**
 * Regression helpers for the data-structure fixtures that the shared
 * `tests/helpers/fixtures.js` does not cover: fixture files with SEVERAL keys
 * (e.g. `heap.json` has `minheap`, `maxheap`, `priorityqueue`), operation
 * scripts whose cases carry constructor `args`, and "function cases"
 * (`{ <input fields>, expected }`, no `ops`).
 *
 * Built on `runScript` from the shared helper so the error policy is the same:
 * only the listed error classes become `"error"`, anything else is re-thrown.
 *
 * Not a test file (no `.test.js` suffix), so the runner never executes it directly.
 *
 * @module tests/regression/support/datastructures-ds-fixtures
 *
 * @author Animesh Kumar Dubey
 */
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { DEFAULT_EXPECTED_ERRORS, loadFixture, runScript } from '../../helpers/fixtures.js';

/**
 * Declares one `describe` block replaying every operation-script case of
 * `relativePath` → `key`. Each case gets a FRESH object built by
 * `create(...case.args)` (no `args` key means no arguments).
 *
 * @param {string} relativePath e.g. `"datastructures/heap.json"`
 * @param {string} key e.g. `"minheap"`
 * @param {(...args: any[]) => object} create factory
 * @param {import('../../helpers/fixtures.js').ScriptOptions} [options] forwarded to `runScript`
 * @returns {void}
 */
export function describeKeyedOpScripts(relativePath, key, create, options) {
  describe(`fixture ${relativePath} key ${key}`, () => {
    const cases = loadFixture(relativePath)[key];
    it('has cases', () => assert.ok(Array.isArray(cases) && cases.length > 0));
    for (const { name, args = [], ops, expected } of cases) {
      it(name, () => {
        assert.deepEqual(runScript(create(...args), ops, options), expected);
      });
    }
  });
}

/**
 * Calls `fn` and returns its result, or `"error"` when it throws one of the
 * expected error classes (anything else is re-thrown: it is a real bug).
 *
 * @param {() => unknown} fn
 * @param {ReadonlyArray<new (...args: any[]) => Error>} [expectedErrors]
 * @returns {unknown}
 */
export function resultOrError(fn, expectedErrors = DEFAULT_EXPECTED_ERRORS) {
  try {
    return fn();
  } catch (error) {
    if (expectedErrors.some((ErrorClass) => error instanceof ErrorClass)) return 'error';
    throw error;
  }
}

/**
 * Declares one `describe` block running every function case of
 * `relativePath` → `key`. Function cases have no `name`, so each test is named
 * by its position and its inputs.
 *
 * @param {string} relativePath e.g. `"datastructures/string.json"`
 * @param {string} key e.g. `"reverse_words"`
 * @param {(fields: Record<string, any>) => unknown} call runs the function under test on one case
 * @param {ReadonlyArray<new (...args: any[]) => Error>} [expectedErrors]
 * @returns {void}
 */
export function describeFunctionCases(relativePath, key, call, expectedErrors) {
  describe(`fixture ${relativePath} key ${key}`, () => {
    const cases = loadFixture(relativePath)[key];
    it('has cases', () => assert.ok(Array.isArray(cases) && cases.length > 0));
    cases.forEach((testCase, index) => {
      const { expected, name, ...inputs } = testCase;
      const label = name ?? JSON.stringify(inputs);
      it(`#${index} ${label.length > 80 ? `${label.slice(0, 77)}...` : label}`, () => {
        // Hand the function a deep copy so a mutating implementation cannot
        // corrupt the fixture object (and is caught by the comparison below).
        const copy = structuredClone(inputs);
        assert.deepEqual(resultOrError(() => call(copy), expectedErrors), expected);
        assert.deepEqual(copy, inputs, 'inputs must not be mutated');
      });
    });
  });
}
