/**
 * Loads a shared regression fixture from frontend/fixtures/regression.
 *
 * Tests run with the project folder (frontend/<framework>/v<NN>) as the
 * working directory, so the fixtures are two levels up. Reading the file at
 * run time, instead of importing it, keeps every bundler and test runner out
 * of the picture.
 *
 * Generated from frontend/shared/tests: edit it there and run `make sync`.
 *
 * @author Animesh Kumar Dubey
 */
import { readFileSync } from 'fs';
import { resolve } from 'path';

export const ERROR = 'error';

export function loadFixture<T = any>(name: string): T {
  const file = resolve(process.cwd(), '..', '..', 'fixtures', 'regression', `${name}.json`);
  return JSON.parse(readFileSync(file, 'utf8')) as T;
}

/** Runs fn and returns its result, or "error" when it throws. */
export function orError<T>(fn: () => T): T | typeof ERROR {
  try {
    return fn();
  } catch {
    return ERROR;
  }
}
