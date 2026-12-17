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
