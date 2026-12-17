/**
 * The diff engine behind shadow traffic. It compares the legacy answer
 * (what the user got) with the new service's answer to the same request
 * and says whether they differ in a way a client could notice.
 *
 * A byte-for-byte comparison is useless: every answer differs in
 * `generatedAt` and `servedBy`, the new service prints timestamps without
 * milliseconds, and it sorts order lines. Rules turn those into
 * non-differences, per route:
 *
 *   ignore      paths whose values never matter ('generatedAt', 'servedBy');
 *               '*' matches one segment, '**' any number
 *   timestamps  paths compared as instants, not strings
 *   unordered   arrays compared as multisets, keyed by a field ('lines' by 'sku')
 *
 * Everything else must be equal. A difference in status (200 against 500)
 * is reported as a status mismatch and the bodies are not compared.
 * @module diff
 *
 * @author Animesh Kumar Dubey
 */

/** Shadow rules per route. */
export const DEFAULT_RULES = Object.freeze({
  orders_get: { ignore: ['generatedAt', 'servedBy'], timestamps: ['createdAt'], unordered: { lines: 'sku' } },
  // A create allocates different ids and times on each side.
  orders_create: { ignore: ['generatedAt', 'servedBy', 'id', 'createdAt'], timestamps: [], unordered: { lines: 'sku' } },
  orders_cancel: { ignore: ['generatedAt', 'servedBy'], timestamps: ['createdAt'], unordered: { lines: 'sku' } },
  customers_get: { ignore: ['generatedAt', 'servedBy'], timestamps: [], unordered: {} },
  customers_update: { ignore: ['generatedAt', 'servedBy'], timestamps: [], unordered: {} },
});

/** No rules at all: the naive comparison. */
export const NO_RULES = Object.freeze({ ignore: [], timestamps: [], unordered: {} });

/**
 * @param {string} pattern like 'lines.*.sku' or '**.traceId'
 * @param {string} path like 'lines.0.sku'
 */
export function pathMatches(pattern, path) {
  const p = pattern.split('.');
  const s = path === '' ? [] : path.split('.');
  const go = (i, j) => {
    if (i === p.length) return j === s.length;
    if (p[i] === '**') return go(i + 1, j) || (j < s.length && go(i, j + 1));
    return j < s.length && (p[i] === '*' || p[i] === s[j]) && go(i + 1, j + 1);
  };
  return go(0, 0);
}

const isObj = (v) => v !== null && typeof v === 'object' && !Array.isArray(v);
const join = (path, k) => (path === '' ? String(k) : `${path}.${k}`);
/** Removes array indices: 'lines.3.sku' -> 'lines.sku', for rule lookups. */
const shape = (path) => path.split('.').filter((x) => !/^\d+$/.test(x)).join('.');

/** Canonical text of a value with sorted object keys (for multiset keys). */
export function canonical(v) {
  if (Array.isArray(v)) return `[${v.map(canonical).join(',')}]`;
  if (isObj(v)) return `{${Object.keys(v).sort().map((k) => `${JSON.stringify(k)}:${canonical(v[k])}`).join(',')}}`;
  return JSON.stringify(v);
}

/**
 * Structural diff of two JSON values under the rules.
 * @param {any} a legacy value
 * @param {any} b new value
 * @param {{ignore: string[], timestamps: string[], unordered: Record<string, string>}} [rules]
 * @returns {{path: string, legacy: any, new: any}[]} differences, paths like 'lines.0.priceCents'
 */
export function diffJson(a, b, rules = NO_RULES) {
  const out = [];
  const walk = (x, y, path) => {
    if (path !== '' && rules.ignore.some((p) => pathMatches(p, path))) return;
    const sp = shape(path);
    if (rules.timestamps.includes(sp) && typeof x === 'string' && typeof y === 'string') {
      if (Date.parse(x) !== Date.parse(y)) out.push({ path, legacy: x, new: y });
      return;
    }
    if (Array.isArray(x) && Array.isArray(y)) {
      const key = rules.unordered[sp];
      if (key !== undefined) {
        const order = (arr) => [...arr].sort((m, n) => {
          const km = canonical(isObj(m) ? m[key] : m);
          const kn = canonical(isObj(n) ? n[key] : n);
          return km < kn ? -1 : km > kn ? 1 : canonical(m) < canonical(n) ? -1 : 1;
        });
        x = order(x);
        y = order(y);
      }
      if (x.length !== y.length) out.push({ path: join(path, 'length'), legacy: x.length, new: y.length });
      for (let i = 0; i < Math.min(x.length, y.length); i++) walk(x[i], y[i], join(path, i));
      return;
    }
    if (isObj(x) && isObj(y)) {
      for (const k of new Set([...Object.keys(x), ...Object.keys(y)])) {
        const kp = join(path, k);
        if (!(k in y)) {
          if (!rules.ignore.some((p) => pathMatches(p, kp))) out.push({ path: kp, legacy: x[k], new: undefined });
        } else if (!(k in x)) {
          if (!rules.ignore.some((p) => pathMatches(p, kp))) out.push({ path: kp, legacy: undefined, new: y[k] });
        } else walk(x[k], y[k], kp);
      }
      return;
    }
    if (x !== y && !(Number.isNaN(x) && Number.isNaN(y))) out.push({ path, legacy: x, new: y });
  };
  walk(a, b, '');
  return out;
}

/**
 * Compares two backend answers.
 * @param {{status: number, body: any}} legacy
 * @param {{status: number, body: any}} fresh the new service's answer
 * @param {object} [rules]
 * @returns {{match: boolean, kind: 'match'|'status'|'body', diffs: {path: string, legacy: any, new: any}[]}}
 */
export function compareResponses(legacy, fresh, rules = NO_RULES) {
  if (legacy.status !== fresh.status) {
    return { match: false, kind: 'status', diffs: [{ path: '$status', legacy: legacy.status, new: fresh.status }] };
  }
  const diffs = diffJson(legacy.body, fresh.body, rules);
  return { match: diffs.length === 0, kind: diffs.length === 0 ? 'match' : 'body', diffs };
}
