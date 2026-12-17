/**
 * Huffman coding with a canonical tie-break, so every language builds the same tree.
 *
 * @module algorithms/greedy/huffmancoding/huffman-coding
 *
 * @author Animesh Kumar Dubey
 */

/**
 * A tree node. Leaves carry a symbol; internal nodes carry two children.
 * `id` is the creation number: leaves 0..n-1 in input order, internal nodes n, n+1, ...
 * @typedef {object} HuffmanNode
 * @property {number} freq
 * @property {number} id
 * @property {string | null} symbol
 * @property {HuffmanNode | null} left
 * @property {HuffmanNode | null} right
 */

/**
 * Heap order: by frequency, then by creation number. That is a TOTAL order (ids are unique),
 * so the pops, and therefore the tree and the codes, never depend on heap internals.
 * @param {HuffmanNode} a
 * @param {HuffmanNode} b
 * @returns {boolean} true when `a` must be popped before `b`
 */
function before(a, b) {
  return a.freq < b.freq || (a.freq === b.freq && a.id < b.id);
}

/**
 * Minimal binary min-heap of nodes ordered by {@link before}. Private to this lesson:
 * the general heap lesson lives in `datastructures/heap/`.
 */
class NodeHeap {
  /** @type {HuffmanNode[]} */
  #items = [];

  /** @returns {number} */
  get size() {
    return this.#items.length;
  }

  /**
   * O(log n) sift-up.
   * @param {HuffmanNode} node
   */
  push(node) {
    const items = this.#items;
    items.push(node);
    let i = items.length - 1;
    while (i > 0) {
      const parent = (i - 1) >> 1;
      if (!before(items[i], items[parent])) break;
      [items[i], items[parent]] = [items[parent], items[i]];
      i = parent;
    }
  }

  /**
   * O(log n) sift-down. Callers check `size` first.
   * @returns {HuffmanNode}
   */
  pop() {
    const items = this.#items;
    const top = items[0];
    const last = /** @type {HuffmanNode} */ (items.pop());
    if (items.length > 0) {
      items[0] = last;
      let i = 0;
      for (;;) {
        const l = 2 * i + 1;
        const r = l + 1;
        let smallest = i;
        if (l < items.length && before(items[l], items[smallest])) smallest = l;
        if (r < items.length && before(items[r], items[smallest])) smallest = r;
        if (smallest === i) break;
        [items[i], items[smallest]] = [items[smallest], items[i]];
        i = smallest;
      }
    }
    return top;
  }
}

/**
 * Builds Huffman codes for `[symbol, frequency]` pairs.
 *
 * 1. Every symbol becomes a leaf with creation number = its input position.
 * 2. While more than one node is left: pop `x`, then `y` (smallest by `(freq, id)`), and push a
 *    new node with frequency `x.freq + y.freq`, the next creation number, `left = x` (bit `'0'`)
 *    and `right = y` (bit `'1'`).
 * 3. A symbol's code is its root-to-leaf path. A lone symbol gets `"0"` (a code must have a bit).
 *
 * Merging the two rarest nodes is safe (exchange argument): in some optimal tree they are
 * sibling leaves at the deepest level.
 *
 * Time O(n log n), space O(n).
 * @param {ReadonlyArray<readonly [string, number]>} freqs `[symbol, frequency]`, symbols unique, frequencies > 0
 * @returns {Array<[string, string]>} `[symbol, code]` in INPUT order; codes are prefix-free
 * @throws {RangeError} on an empty list, a frequency <= 0 or a duplicate symbol
 */
export function huffmanCodes(freqs) {
  if (freqs.length === 0) throw new RangeError('need at least one symbol');
  const seen = new Set();
  for (const [symbol, freq] of freqs) {
    if (freq <= 0) throw new RangeError(`frequency of ${JSON.stringify(symbol)} must be > 0, got ${freq}`);
    if (seen.has(symbol)) throw new RangeError(`duplicate symbol ${JSON.stringify(symbol)}`);
    seen.add(symbol);
  }
  if (freqs.length === 1) return [[freqs[0][0], '0']];

  const heap = new NodeHeap();
  freqs.forEach(([symbol, freq], id) => heap.push({ freq, id, symbol, left: null, right: null }));
  let nextId = freqs.length;
  while (heap.size > 1) {
    const x = heap.pop();
    const y = heap.pop();
    heap.push({ freq: x.freq + y.freq, id: nextId, symbol: null, left: x, right: y });
    nextId += 1;
  }

  /** @type {Map<string, string>} */
  const codes = new Map();
  // Iterative walk: a skewed tree (Fibonacci-like frequencies) can be n levels deep.
  /** @type {Array<[HuffmanNode, string]>} */
  const stack = [[heap.pop(), '']];
  while (stack.length > 0) {
    const [node, prefix] = /** @type {[HuffmanNode, string]} */ (stack.pop());
    if (node.symbol !== null) {
      codes.set(node.symbol, prefix);
    } else {
      stack.push([/** @type {HuffmanNode} */ (node.right), `${prefix}1`]);
      stack.push([/** @type {HuffmanNode} */ (node.left), `${prefix}0`]);
    }
  }
  return freqs.map(([symbol]) => [symbol, /** @type {string} */ (codes.get(symbol))]);
}

/**
 * Total length of the encoded message: sum of `frequency * code length` over all symbols.
 * This is the quantity Huffman coding minimises among prefix-free codes.
 * Time O(n log n), space O(n).
 * @param {ReadonlyArray<readonly [string, number]>} freqs same input as {@link huffmanCodes}
 * @returns {number}
 * @throws {RangeError} on the same inputs as {@link huffmanCodes}
 */
export function huffmanTotalBits(freqs) {
  const codes = huffmanCodes(freqs);
  return freqs.reduce((sum, [, freq], i) => sum + freq * codes[i][1].length, 0);
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link huffmanCodes} and {@link huffmanTotalBits}: codes for six symbols
 * (frequent symbols get short codes), the encoded size, a lone symbol and the errors.
 *
 * Run from `dsa/nodejs`: `node algorithms/greedy/huffmancoding/huffman-coding.js`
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

  console.log('== Huffman coding ==');
  const freqs = [['a', 45], ['b', 13], ['c', 12], ['d', 16], ['e', 9], ['f', 5]];
  // Repeatedly merge the two least frequent nodes; left edge = '0', right edge = '1'.
  for (const [symbol, code] of huffmanCodes(freqs)) {
    const freq = freqs.find(([s]) => s === symbol)?.[1];
    console.log(`  ${symbol} (freq ${freq}) -> ${code}`);
  }
  // 224 bits versus 300 for a fixed 3-bit code over the same 100 characters.
  run('huffmanTotalBits(same)', () => huffmanTotalBits(freqs));
  run('edge case: one symbol gets "0"', () => huffmanCodes([['x', 7]]));
  run('error: duplicate symbol', () => huffmanCodes([['a', 1], ['a', 2]]));
  run('error: empty list', () => huffmanCodes([]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
