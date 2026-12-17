/**
 * Trie (prefix tree) of strings.
 *
 * Every node stands for one prefix: the root is the empty prefix, and the child
 * reached by character `c` from the node for `p` stands for `p + c`. A node is
 * marked `isWord` when that prefix is itself a stored word. All words sharing a
 * prefix share its path, which makes prefix questions cheap: walk the prefix
 * once (O(L)), then everything below that node starts with it.
 *
 * Design choices:
 * - Children are a `Map` keyed by character, not an array of 26: words may hold
 *   any ASCII character (upper case included), and a Map only pays for the
 *   children that exist.
 * - Each node counts the stored words in its subtree (`wordCount`), so
 *   `countPrefix` is O(L) instead of a subtree walk, and `startsWith` is
 *   "the prefix node exists and has at least one word below it".
 * - `delete` PRUNES: after unmarking the word, every node that no longer lies
 *   on the path of a stored word is removed (bottom-up), so dead branches do
 *   not linger and `startsWith` stays truthful. The root is never removed.
 * - The empty string is a valid word, stored at the root.
 *
 * Invariant: `nodeCount() === 1 + number of distinct non-empty prefixes of the
 * stored words`.
 *
 * @module datastructures/trie/trie
 *
 * @author Animesh Kumar Dubey
 */

/** One trie node. */
class TrieNode {
  constructor() {
    /** @type {Map<string, TrieNode>} */
    this.children = new Map();
    /** True if the prefix ending here is a stored word. */
    this.isWord = false;
    /** Number of stored words in this node's subtree (itself included). */
    this.wordCount = 0;
  }
}

/**
 * Trie of strings. `L` = length of the word or prefix, `k` = size of the
 * subtree below the prefix.
 *
 * | operation                          | time        |
 * |------------------------------------|-------------|
 * | insert / search / startsWith       | O(L)        |
 * | countPrefix                        | O(L)        |
 * | delete (with pruning)              | O(L)        |
 * | autocomplete                       | O(L + k log k) (children sorted at each node) |
 * | size / nodeCount                   | O(1)        |
 */
export class Trie {
  #root = new TrieNode();
  #nodeCount = 1; // the root

  /**
   * Builds a trie holding the given words. O(total length).
   * @param {Iterable<string>} words
   * @returns {Trie}
   */
  static from(words) {
    const trie = new Trie();
    for (const word of words) trie.insert(word);
    return trie;
  }

  /**
   * Stores `word`. O(L).
   * @param {string} word
   * @returns {boolean} true if it was new, false if already stored
   */
  insert(word) {
    if (this.search(word)) return false; // walk first so the counters change only for new words
    let node = this.#root;
    node.wordCount += 1;
    for (const ch of word) {
      let child = node.children.get(ch);
      if (child === undefined) {
        child = new TrieNode();
        node.children.set(ch, child);
        this.#nodeCount += 1;
      }
      child.wordCount += 1;
      node = child;
    }
    node.isWord = true;
    return true;
  }

  /**
   * True if `word` itself is stored (a mere prefix of a stored word is not). O(L).
   * @param {string} word
   * @returns {boolean}
   */
  search(word) {
    const node = this.#nodeFor(word);
    return node !== undefined && node.isWord;
  }

  /**
   * True if SOME stored word starts with `prefix` (so an empty trie answers
   * false even for `""`). O(L).
   * @param {string} prefix
   * @returns {boolean}
   */
  startsWith(prefix) {
    return this.countPrefix(prefix) > 0;
  }

  /**
   * Number of stored words starting with `prefix` (`""` gives `size()`). O(L).
   * @param {string} prefix
   * @returns {number}
   */
  countPrefix(prefix) {
    return this.#nodeFor(prefix)?.wordCount ?? 0;
  }

  /**
   * Every stored word starting with `prefix` (the prefix itself included if
   * stored), sorted by character code: `"Band" < "b" < "ban"`. A depth-first
   * walk that visits children in ascending character order emits the words
   * already sorted, because a word comes before all its extensions.
   * O(L + k log k).
   * @param {string} prefix
   * @returns {string[]}
   */
  autocomplete(prefix) {
    const start = this.#nodeFor(prefix);
    /** @type {string[]} */
    const out = [];
    if (start === undefined) return out;
    // Iterative DFS (no recursion limit for very long words). The stack holds
    // [node, text]; children are pushed in DESCENDING order so the smallest pops first.
    /** @type {Array<[TrieNode, string]>} */
    const stack = [[start, prefix]];
    while (stack.length > 0) {
      const [node, text] = /** @type {[TrieNode, string]} */ (stack.pop());
      if (node.isWord) out.push(text);
      const keys = [...node.children.keys()].sort(Trie.#byCharCode);
      for (let i = keys.length - 1; i >= 0; i -= 1) {
        stack.push([/** @type {TrieNode} */ (node.children.get(keys[i])), text + keys[i]]);
      }
    }
    return out;
  }

  /**
   * Removes `word` and prunes every node that no longer lies on the path of a
   * stored word. Deleting "an" keeps "ant"; deleting "apply" (with "app"
   * stored) removes the nodes for "appl" and "apply". O(L).
   * @param {string} word
   * @returns {boolean} true if the word was stored
   */
  delete(word) {
    if (!this.search(word)) return false;
    // Walk down, decrementing the subtree counters, and remember the path.
    /** @type {Array<[TrieNode, string]>} parent and the character leading to the next node */
    const path = [];
    let node = this.#root;
    node.wordCount -= 1;
    for (const ch of word) {
      path.push([node, ch]);
      node = /** @type {TrieNode} */ (node.children.get(ch));
      node.wordCount -= 1;
    }
    node.isWord = false;
    // Prune bottom-up: a node with no word left in its subtree is dead.
    for (let i = path.length - 1; i >= 0; i -= 1) {
      const [parent, ch] = path[i];
      const child = /** @type {TrieNode} */ (parent.children.get(ch));
      if (child.wordCount > 0) break; // still on the path of a stored word
      parent.children.delete(ch);
      this.#nodeCount -= 1;
    }
    return true;
  }

  /**
   * Number of stored words. O(1).
   * @returns {number}
   */
  size() {
    return this.#root.wordCount;
  }

  /**
   * Nodes including the root. O(1).
   * @returns {number}
   */
  nodeCount() {
    return this.#nodeCount;
  }

  /**
   * Node for `prefix`, or undefined if no stored word path spells it. O(L).
   * @param {string} prefix
   * @returns {TrieNode|undefined}
   */
  #nodeFor(prefix) {
    /** @type {TrieNode|undefined} */
    let node = this.#root;
    for (const ch of prefix) {
      node = node.children.get(ch);
      if (node === undefined) return undefined;
    }
    return node;
  }

  /**
   * Orders characters by code unit (`"B" < "a"`), not by locale.
   * @param {string} a
   * @param {string} b
   * @returns {number}
   */
  static #byCharCode(a, b) {
    if (a < b) return -1;
    return a > b ? 1 : 0;
  }
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link Trie}: inserts sharing prefixes, search versus startsWith, prefix
 * counts, autocomplete, deleting with pruning, and the empty-prefix edge case.
 *
 * Run from `dsa/nodejs`: `node datastructures/trie/trie.js`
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

  console.log('== Trie ==');
  const trie = Trie.from(['car', 'cart', 'care', 'cat', 'dog']);
  // Shared prefixes share nodes: "car", "cart", "care" and "cat" all reuse c -> a.
  console.log(`from ["car", "cart", "care", "cat", "dog"] -> ${trie.size()} words, ${trie.nodeCount()} nodes`);
  run('insert("car") again', () => trie.insert('car'));
  // "ca" is a prefix of stored words but was never inserted as a word itself.
  run('search("ca"), startsWith("ca")', () => [trie.search('ca'), trie.startsWith('ca')]);
  run('countPrefix("car")', () => trie.countPrefix('car'));
  run('autocomplete("ca")', () => trie.autocomplete('ca'));
  // Deleting "cart" also prunes its now-useless "t" node; "car" stays.
  run('delete("cart")', () => trie.delete('cart'));
  console.log(`after delete -> ${trie.size()} words, ${trie.nodeCount()} nodes, autocomplete("car") ${show(trie.autocomplete('car'))}`);
  run('delete("ca") (a prefix, not a word)', () => trie.delete('ca'));
  run('edge case: autocomplete("") (every word)', () => trie.autocomplete(''));
  // There is no error path: absent words and prefixes are answered with false, 0 or [].
  run('autocomplete("x") (nothing matches)', () => trie.autocomplete('x'));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
