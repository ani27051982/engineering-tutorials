/**
 * Helper that reads a generated demo JSON data file, products or orders, from
 * the data directory.
 *
 * @author Animesh Kumar Dubey
 */
import { readFileSync } from 'fs';
import { resolve } from 'path';

/**
 * Reads one of the generated demo files (`data/products.json`,
 * `data/orders.json`).
 *
 * The folder is resolved from the working directory (or `DATA_DIR`) rather
 * than from `__dirname`, because `__dirname` is `src/common` under ts-jest and
 * `dist/common` after a build; the project folder is the same in both.
 */
export function readDataFile<T>(name: 'products' | 'orders'): T {
  const dir = process.env.DATA_DIR ?? resolve(process.cwd(), 'data');
  return JSON.parse(readFileSync(resolve(dir, `${name}.json`), 'utf8')) as T;
}
