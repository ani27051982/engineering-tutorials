/**
 * Mutable string builder: a character buffer with an explicit capacity.
 *
 * JavaScript strings are IMMUTABLE: `s += c` in a loop may copy the whole
 * string every time, O(n^2) in the worst case (engines optimise the common
 * append-only case with "ropes", but insert/delete/reverse in the middle still
 * copy). A builder keeps a growable array of characters instead, the same
 * design as Java's StringBuilder or a dynamic array:
 *
 * - The buffer has room for `capacity` characters, starting at 16.
 * - When `length + k` would exceed it, the capacity DOUBLES (repeatedly, until
 *   the k new characters fit). Doubling makes appends amortized O(1) per
 *   character. Insert grows the same way: checking only in `append` is a bug.
 * - It never shrinks; `clear` keeps the capacity, so the buffer can be reused.
 *
 * Invariant: `0 <= length <= capacity`; characters live in `buffer[0 .. length-1]`.
 *
 * @module datastructures/string/string-builder
 *
 * @author Animesh Kumar Dubey
 */

/** Capacity of a brand-new builder. */
export const INITIAL_STRING_BUILDER_CAPACITY = 16;

/**
 * Growable character buffer. `n` = current length, `k` = length of the argument.
 *
 * | operation                | time                |
 * |--------------------------|---------------------|
 * | append                   | O(k) amortized      |
 * | insert / delete          | O(n + k)            |
 * | charAt / length / capacity | O(1)              |
 * | reverse / toString       | O(n)                |
 * | clear                    | O(1)                |
 */
export class StringBuilder {
  /** @type {string[]} one character per slot; slots >= length are unused */
  #buffer = new Array(INITIAL_STRING_BUILDER_CAPACITY);
  #length = 0;

  /**
   * Appends `text` at the end. O(k) amortized.
   * @param {string} text
   * @returns {void}
   */
  append(text) {
    const chars = StringBuilder.#chars(text);
    this.#reserve(chars.length);
    for (const ch of chars) {
      this.#buffer[this.#length] = ch;
      this.#length += 1;
    }
  }

  /**
   * Inserts `text` before index `index`; `index === length` appends. O(n + k).
   * @param {number} index
   * @param {string} text
   * @returns {void}
   * @throws {RangeError} unless `0 <= index <= length`
   */
  insert(index, text) {
    if (!Number.isInteger(index) || index < 0 || index > this.#length) {
      throw new RangeError(`insert index ${index} out of range [0, ${this.#length}]`);
    }
    const chars = StringBuilder.#chars(text);
    const k = chars.length;
    this.#reserve(k); // grow BEFORE shifting, or the shift writes past the capacity
    // Shift the tail right by k, starting from the end so nothing is overwritten.
    for (let i = this.#length - 1; i >= index; i -= 1) this.#buffer[i + k] = this.#buffer[i];
    for (let j = 0; j < k; j += 1) this.#buffer[index + j] = chars[j];
    this.#length += k;
  }

  /**
   * Removes the characters in the HALF-OPEN range `[start, end)`. O(n).
   * @param {number} start
   * @param {number} end
   * @returns {void}
   * @throws {RangeError} unless `0 <= start <= end <= length`
   */
  delete(start, end) {
    if (!Number.isInteger(start) || !Number.isInteger(end) || start < 0 || start > end || end > this.#length) {
      throw new RangeError(`delete range [${start}, ${end}) invalid for length ${this.#length}`);
    }
    const removed = end - start;
    for (let i = end; i < this.#length; i += 1) this.#buffer[i - removed] = this.#buffer[i];
    this.#length -= removed;
  }

  /**
   * Character at `index` as a one-character string. O(1).
   * @param {number} index
   * @returns {string}
   * @throws {RangeError} unless `0 <= index < length`
   */
  charAt(index) {
    if (!Number.isInteger(index) || index < 0 || index >= this.#length) {
      throw new RangeError(`index ${index} out of range [0, ${this.#length})`);
    }
    return this.#buffer[index];
  }

  /**
   * Reverses the text in place with two pointers swapping towards the middle.
   * O(n) time, O(1) extra space.
   * @returns {void}
   */
  reverse() {
    for (let i = 0, j = this.#length - 1; i < j; i += 1, j -= 1) {
      [this.#buffer[i], this.#buffer[j]] = [this.#buffer[j], this.#buffer[i]];
    }
  }

  /**
   * Empties the builder; the capacity is kept for reuse. O(1).
   * @returns {void}
   */
  clear() {
    this.#length = 0;
  }

  /**
   * Number of characters. O(1).
   * @returns {number}
   */
  length() {
    return this.#length;
  }

  /**
   * Characters the buffer can hold before it must grow. O(1).
   * @returns {number}
   */
  capacity() {
    return this.#buffer.length;
  }

  /**
   * The text built so far. O(n).
   * @returns {string}
   */
  toString() {
    return this.#buffer.slice(0, this.#length).join('');
  }

  /**
   * Makes room for `extra` more characters, doubling until they fit.
   * @param {number} extra
   */
  #reserve(extra) {
    let capacity = this.#buffer.length;
    if (this.#length + extra <= capacity) return;
    while (this.#length + extra > capacity) capacity *= 2;
    const bigger = new Array(capacity);
    for (let i = 0; i < this.#length; i += 1) bigger[i] = this.#buffer[i];
    this.#buffer = bigger;
  }

  /**
   * Splits `text` into UTF-16 code units (one per ASCII character).
   * @param {string} text
   * @returns {string[]}
   * @throws {TypeError} if `text` is not a string
   */
  static #chars(text) {
    if (typeof text !== 'string') throw new TypeError(`expected a string, got ${typeof text}`);
    return text.split('');
  }
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link StringBuilder} and the string functions in this folder
 * (`reverseWords`, `isAnagram`, `rleEncode`/`rleDecode`, `longestCommonPrefix`), with their
 * edge cases and errors.
 *
 * Run from `dsa/nodejs`: `node datastructures/string/string-builder.js`
 *
 * @returns {Promise<void>}
 */
async function main() {
  // Loaded lazily so importing string-builder.js never loads the other lesson file.
  const { reverseWords, isAnagram, rleEncode, rleDecode, longestCommonPrefix } = await import('./string-functions.js');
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

  console.log('== StringBuilder ==');
  const sb = new StringBuilder();
  // Appends write into a growable character buffer: no new string per append.
  for (const part of ['Hello', ', ', 'world']) sb.append(part);
  console.log(`append "Hello", ", ", "world" -> ${show(sb.toString())} (length ${sb.length()}, capacity ${sb.capacity()})`);
  sb.insert(5, ' there');
  console.log(`insert(5, " there") -> ${show(sb.toString())}`);
  sb.delete(0, 6);
  console.log(`delete(0, 6) (half-open) -> ${show(sb.toString())}`);
  run('charAt(0)', () => sb.charAt(0));
  sb.reverse();
  console.log(`reverse() -> ${show(sb.toString())}`);
  sb.clear();
  run('edge case: clear(), then toString()', () => sb.toString());
  run('charAt(0) on an empty builder', () => sb.charAt(0));

  console.log('== String functions ==');
  run('reverseWords("  the sky  is blue ")', () => reverseWords('  the sky  is blue '));
  run('isAnagram("listen", "silent"), isAnagram("rat", "car")', () => [isAnagram('listen', 'silent'), isAnagram('rat', 'car')]);
  run('rleEncode("aaabccdddd")', () => rleEncode('aaabccdddd'));
  // Count first, then the character: decoding the encoding gives the original back.
  run('rleDecode("3a1b2c4d")', () => rleDecode('3a1b2c4d'));
  run('longestCommonPrefix(["flower", "flow", "flight"])', () => longestCommonPrefix(['flower', 'flow', 'flight']));
  run('edge case: longestCommonPrefix([])', () => longestCommonPrefix([]));
  // A digit in the input would make the encoding ambiguous to decode, so it is rejected.
  run('rleEncode("a1")', () => rleEncode('a1'));
  run('rleDecode("a") (missing count)', () => rleDecode('a'));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
