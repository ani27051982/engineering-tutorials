/**
 * Edit (Levenshtein) distance with two rolling rows.
 *
 * @module algorithms/dynamicprogramming/editdistance/edit-distance
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Minimum number of single-character inserts, deletes and substitutions (each cost 1)
 * that turn `a` into `b`. Case-sensitive; no transpositions.
 *
 * `dist[i][j]` = distance between the first `i` chars of `a` and the first `j` chars of `b`:
 * - `dist[i][0] = i` (delete everything), `dist[0][j] = j` (insert everything);
 * - `dist[i][j] = min(dist[i-1][j] + 1, dist[i][j-1] + 1, dist[i-1][j-1] + (a[i-1] === b[j-1] ? 0 : 1))`.
 * Row `i` only reads row `i - 1`, so two rows of length `|b| + 1` suffice.
 *
 * Time O(|a| * |b|), space O(|b|).
 * @param {string} a
 * @param {string} b
 * @returns {number}
 */
export function editDistance(a, b) {
  // Row 0: turning "" into b[0..j) takes j inserts.
  let prev = Array.from({ length: b.length + 1 }, (_, j) => j);
  for (let i = 1; i <= a.length; i += 1) {
    const cur = new Array(b.length + 1);
    cur[0] = i; // turning a[0..i) into "" takes i deletes
    for (let j = 1; j <= b.length; j += 1) {
      const substitution = prev[j - 1] + (a[i - 1] === b[j - 1] ? 0 : 1);
      cur[j] = Math.min(prev[j] + 1, cur[j - 1] + 1, substitution);
    }
    prev = cur;
  }
  return prev[b.length];
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link editDistance}: the classic kitten/sitting pair, a mixed example,
 * identical strings, case sensitivity and an empty string.
 *
 * Run from `dsa/nodejs`: `node algorithms/dynamicprogramming/editdistance/edit-distance.js`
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

  console.log('== Edit distance (Levenshtein) ==');
  // kitten -> sitten (substitute) -> sittin (substitute) -> sitting (insert): 3 edits.
  run('editDistance("kitten", "sitting")', () => editDistance('kitten', 'sitting'));
  run('editDistance("horse", "ros")', () => editDistance('horse', 'ros'));
  run('editDistance("same", "same")', () => editDistance('same', 'same'));
  run('editDistance("a", "A") (case-sensitive)', () => editDistance('a', 'A'));
  // There is no error path: from "" every character must be inserted.
  run('edge case: editDistance("", "abc")', () => editDistance('', 'abc'));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
