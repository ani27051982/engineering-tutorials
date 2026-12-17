/**
 * Quickselect: the k-th smallest value by partitioning, recursing into one side only.
 *
 * @module algorithms/divideandconquer/quickselect/quickselect
 *
 * @author Animesh Kumar Dubey
 */

/**
 * The `k`-th smallest value of `items`, with **k 1-based** (k = 1 is the minimum, k = n the
 * maximum). Duplicates count separately, so the answer always equals `sorted(items)[k - 1]`.
 *
 * Works on a copy with an iterative loop. Each round Lomuto-partitions `a[lo..hi]` around the
 * pivot `a[hi]` (last element): values `< pivot` move left, the pivot lands at index `store`, its
 * final sorted position. If `store` is the target index we are done; otherwise continue in the one
 * side that contains the target, discarding the other side entirely.
 *
 * Invariant: the target index `k - 1` is always inside `[lo, hi]`, and every value left of `lo`
 * (right of `hi`) is <= (>=) every value inside.
 *
 * Time O(n) on average, O(n^2) worst case (e.g. sorted input with this last-element pivot; a
 * random pivot makes that unlikely, median-of-medians makes it O(n) guaranteed). Space O(n) for
 * the copy, O(1) besides it. Does not mutate `items`.
 * @param {readonly number[]} items
 * @param {number} k 1-based rank, `1 <= k <= items.length`
 * @returns {number}
 * @throws {RangeError} if `k` is not an integer in `[1, items.length]` (so `[]` always throws)
 */
export function quickselect(items, k) {
  if (!Number.isInteger(k) || k < 1 || k > items.length) {
    throw new RangeError(`k must be an integer in [1, ${items.length}], got ${k}`);
  }
  const a = [...items];
  const target = k - 1;
  let lo = 0;
  let hi = a.length - 1;
  for (;;) {
    const pivot = a[hi];
    let store = lo;
    for (let i = lo; i < hi; i += 1) {
      if (a[i] < pivot) {
        [a[i], a[store]] = [a[store], a[i]];
        store += 1;
      }
    }
    [a[store], a[hi]] = [a[hi], a[store]]; // the pivot is now in its final sorted position
    if (store === target) return a[store];
    if (store < target) lo = store + 1;
    else hi = store - 1;
  }
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link quickselect}: the k-th smallest for several k (1-based), duplicates,
 * a one-element array and the errors for k out of range.
 *
 * Run from `dsa/nodejs`: `node algorithms/divideandconquer/quickselect/quickselect.js`
 *
 * @returns {void}
 */
function main() {
  /** @param {unknown} v @returns {string} one-line, readable form of a demo value */
  const show = (v) =>
    Array.isArray(v)
      ? `[${v.map(show).join(', ')}]`
      : v !== null && typeof v === 'object'
        ? `{ ${Object.entries(v).map(([k, x]) => `${k}: ${show(x)}`).join(', ')} }`
        : typeof v === 'number' ? String(v) : (JSON.stringify(v) ?? String(v));
  /**
   * Prints `label -> result`, or `label -> error: <name>: <message>` when the call throws,
   * so the demo can show error paths without stopping.
   * @param {string} label
   * @param {() => unknown} fn
   */
  const run = (label, fn) => {
    try {
      console.log(`${label} -> ${show(fn())}`);
    } catch (err) {
      console.log(`${label} -> error: ${err instanceof Error ? `${err.name}: ${err.message}` : String(err)}`);
    }
  };

  console.log('== Quickselect (k-th smallest) ==');
  const items = [7, 10, 4, 3, 20, 15];
  // Partition once, then continue only in the side that holds index k - 1.
  for (const k of [1, 3, 6]) run(`quickselect(${show(items)}, ${k})`, () => quickselect(items, k));
  console.log(`input afterwards -> ${show(items)} (not mutated)`);
  run('quickselect([5, 1, 5, 1], 3) (duplicates count separately)', () => quickselect([5, 1, 5, 1], 3));
  run('edge case: quickselect([42], 1)', () => quickselect([42], 1));
  run('error: k = 0 (k is 1-based)', () => quickselect(items, 0));
  run('error: empty array', () => quickselect([], 1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
