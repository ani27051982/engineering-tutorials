/**
 * Loads the shared regression fixtures that every language reads.
 *
 * The path is resolved relative to the language folder
 * (`designpatterns/nodejs`), i.e. `../fixtures/regression/<name>.json`,
 * independent of the directory `node --test` was started from.
 *
 * @module tests/helpers/fixtures
 *
 * @author Animesh Kumar Dubey
 */
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

/** Absolute path of designpatterns/nodejs. */
export const LANGUAGE_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');

/** Absolute path of designpatterns/fixtures/regression. */
export const FIXTURE_DIR = path.join(LANGUAGE_ROOT, '..', 'fixtures', 'regression');

/**
 * Reads and parses one fixture file.
 * @param {string} name file name without ".json", e.g. "strategy"
 * @returns {any} parsed JSON
 */
export function loadFixture(name) {
  return JSON.parse(readFileSync(path.join(FIXTURE_DIR, `${name}.json`), 'utf8'));
}

/** The fixture encoding for "this operation must fail". */
export const ERROR = 'error';
