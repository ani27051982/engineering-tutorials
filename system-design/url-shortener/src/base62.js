/**
 * Base62 encoding: turns a non-negative integer ID into a short string made
 * of [0-9a-zA-Z], and back.
 *
 * Why base62 and not base64: '+' and '/' (or '-' and '_') are awkward in
 * URLs and easy to mangle when people copy links. 62 URL-safe characters
 * still pack ~5.95 bits per character: 7 characters cover 62^7 ≈ 3.5
 * trillion codes, 11 characters cover the full 64-bit Snowflake range.
 *
 * Everything works on BigInt so 64-bit IDs survive intact: JavaScript
 * numbers lose precision above 2^53 (9,007,199,254,740,991), and Snowflake
 * IDs pass that about 25 days after their epoch (2^53 / 2^22 ms).
 * @module base62
 *
 * @author Animesh Kumar Dubey
 */

/** The alphabet, in value order: '0' is 0, 'a' is 10, 'A' is 36. */
export const ALPHABET = '0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ';

const BASE = 62n;
const VALUE = new Map([...ALPHABET].map((ch, i) => [ch, BigInt(i)]));

/**
 * Encodes a non-negative integer.
 * @param {bigint|number} value a BigInt, or a safe non-negative integer Number
 * @returns {string} the base62 representation ("0" for zero)
 * @throws {RangeError} on negative values or unsafe/non-integer numbers
 */
export function encode(value) {
  let n = toBigInt(value);
  if (n < 0n) throw new RangeError('base62.encode: value must be non-negative');
  // Zero would otherwise produce the empty string, which is not a valid code.
  if (n === 0n) return '0';
  const out = [];
  while (n > 0n) {
    out.push(ALPHABET[Number(n % BASE)]);
    n /= BASE;
  }
  return out.reverse().join('');
}

/**
 * Decodes a base62 string.
 * @param {string} text
 * @returns {bigint}
 * @throws {TypeError} on an empty string or a character outside the alphabet
 */
export function decode(text) {
  if (typeof text !== 'string' || text.length === 0) {
    throw new TypeError('base62.decode: expected a non-empty string');
  }
  let n = 0n;
  for (const ch of text) {
    const v = VALUE.get(ch);
    if (v === undefined) throw new TypeError(`base62.decode: invalid character ${JSON.stringify(ch)}`);
    n = n * BASE + v;
  }
  return n;
}

/**
 * Reports whether a string is a syntactically valid code (used to reject
 * junk paths before touching storage).
 * @param {string} text
 * @param {number} [maxLength=11] 11 characters hold any 64-bit value
 * @returns {boolean}
 */
export function isValid(text, maxLength = 11) {
  return typeof text === 'string' && text.length > 0 && text.length <= maxLength && [...text].every((ch) => VALUE.has(ch));
}

function toBigInt(value) {
  if (typeof value === 'bigint') return value;
  if (typeof value === 'number' && Number.isSafeInteger(value)) return BigInt(value);
  throw new RangeError('base62.encode: expected a BigInt or a safe integer');
}
