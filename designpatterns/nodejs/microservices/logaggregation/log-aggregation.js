/**
 * Log aggregation: one searchable place for the logs of every service.
 *
 * Each service writes structured lines in its own format. This lesson has two:
 *
 * - JSON lines: `{"ts":1000,"level":"INFO","msg":"order created","order_id":"42"}`
 * - key=value text: `ts=1000 level=INFO msg="order created" order_id=42`
 *
 * The {@link Aggregator} receives every line together with the name of the
 * service that wrote it (a log shipper knows which container it tails),
 * parses both formats into one {@link LogRecord} shape, drops and counts lines
 * it cannot parse, and answers queries by service, minimum level, time range
 * and field values. Results are sorted by timestamp, then arrival order.
 *
 * Behaviour matches `fixtures/regression/logaggregation.json`; the grammar is
 * in `designpatterns/contracts/microservices_observability.md`.
 *
 * @module microservices/logaggregation/log-aggregation
 *
 * @author Animesh Kumar Dubey
 */

/** Levels in increasing severity; the index is the rank. */
export const LOG_LEVELS = Object.freeze(['DEBUG', 'INFO', 'WARN', 'ERROR']);

/**
 * Case-insensitive level lookup.
 * @param {string} text
 * @returns {string} the upper-case level
 * @throws {RangeError} for anything else, e.g. "warning" or "TRACE"
 */
export function parseLevel(text) {
  const upper = String(text).toUpperCase();
  if (!LOG_LEVELS.includes(upper)) throw new RangeError(`unknown log level: ${text}`);
  return upper;
}

/**
 * The one shape every line is parsed into.
 * @typedef {object} LogRecord
 * @property {number} timestampMs
 * @property {string} service
 * @property {string} level one of {@link LOG_LEVELS}
 * @property {string} message
 * @property {Record<string, string>} fields every other key, values as strings
 */

const RESERVED = ['ts', 'level', 'msg'];
const KEY = /^[A-Za-z_][A-Za-z0-9_.]*$/;
const TIMESTAMP = /^[0-9]{1,18}$/;
const INTEGER = /^-?(0|[1-9][0-9]*)$/;
const MAX_INT_DIGITS = 18; // fits a signed 64-bit integer in every language of the repo

/**
 * @param {string} service
 * @param {Map<string, string>} values
 * @returns {LogRecord | null}
 */
function toRecord(service, values) {
  if (!RESERVED.every((k) => values.has(k))) return null;
  if (!TIMESTAMP.test(values.get('ts'))) return null;
  const level = values.get('level').toUpperCase();
  if (!LOG_LEVELS.includes(level)) return null;
  const fields = {};
  for (const [k, v] of values) if (!RESERVED.includes(k)) fields[k] = v;
  return Object.freeze({
    timestampMs: Number(values.get('ts')), service, level, message: values.get('msg'), fields: Object.freeze(fields),
  });
}

/** A JSON value seen by the reviver: its text and kind, or why it is not allowed. */
class Tagged {
  /** @param {'str' | 'int' | 'bool' | 'bad'} kind @param {string} text */
  constructor(kind, text) {
    this.kind = kind;
    this.text = text;
  }
}

/**
 * Parses one JSON object line.
 * @param {string} service
 * @param {string} line
 * @returns {LogRecord | null} null if it breaks any rule of the contract
 */
export function parseJsonLine(service, line) {
  let obj;
  try {
    // The reviver's third argument carries the source text of a number, so
    // "1.0" and 1e3 are rejected and big integers keep every digit.
    obj = JSON.parse(line, function revive(key, value, context) {
      if (typeof value === 'string') return new Tagged('str', value);
      if (typeof value === 'boolean') return new Tagged('bool', String(value));
      if (typeof value === 'number') {
        const src = context.source;
        const ok = INTEGER.test(src) && src.replace('-', '').length <= MAX_INT_DIGITS;
        return new Tagged(ok ? 'int' : 'bad', src);
      }
      if (value === null) return new Tagged('bad', 'null');
      return value;
    });
  } catch {
    return null;
  }
  if (obj === null || typeof obj !== 'object' || Array.isArray(obj) || obj instanceof Tagged) return null;
  const values = new Map();
  for (const [key, value] of Object.entries(obj)) {
    // Nested objects and arrays are plain objects here, not Tagged values.
    if (!(value instanceof Tagged) || value.kind === 'bad') return null;
    values.set(key, value);
  }
  // "ts":"1000" is a string, not a timestamp; "msg":42 is not a message.
  const kinds = { ts: 'int', level: 'str', msg: 'str' };
  for (const [key, kind] of Object.entries(kinds)) {
    if (values.has(key) && values.get(key).kind !== kind) return null;
  }
  return toRecord(service, new Map([...values].map(([k, v]) => [k, v.text])));
}

/**
 * Parses `key=value` tokens separated by spaces.
 * @param {string} service
 * @param {string} line
 * @returns {LogRecord | null} null on any syntax error
 */
export function parseKeyValueLine(service, line) {
  const values = new Map();
  let i = 0;
  const n = line.length;
  while (i < n) {
    if (line[i] === ' ') {
      i += 1;
      continue;
    }
    const eq = line.indexOf('=', i);
    const space = line.indexOf(' ', i);
    if (eq === -1 || (space !== -1 && space < eq)) return null; // a token without '='
    const key = line.slice(i, eq);
    if (!KEY.test(key)) return null;
    i = eq + 1;
    if (line[i] === '"') {
      let value = '';
      i += 1;
      for (;;) {
        if (i >= n) return null; // missing closing quote
        const ch = line[i];
        if (ch === '"') {
          i += 1;
          break;
        }
        if (ch === '\\') {
          const next = line[i + 1];
          const hex = line.slice(i + 2, i + 6);
          if (next === 'u' && /^[0-9A-Fa-f]{4}$/.test(hex)) {
            const code = Number.parseInt(hex, 16);
            if (code >= 0xd800 && code <= 0xdfff) return null; // half of a surrogate pair is not a character
            value += String.fromCharCode(code);
            i += 6;
            continue;
          }
          if (next !== '"' && next !== '\\' && next !== 'n' && next !== 'r') return null;
          value += next === 'n' ? '\n' : next === 'r' ? '\r' : next;
          i += 2;
          continue;
        }
        value += ch;
        i += 1;
      }
      if (i < n && line[i] !== ' ') return null; // msg="a"b is ambiguous: refuse it
      values.set(key, value);
    } else {
      let end = line.indexOf(' ', i);
      if (end === -1) end = n;
      const value = line.slice(i, end);
      if (value.includes('"')) return null;
      values.set(key, value);
      i = end;
    }
  }
  return toRecord(service, values);
}

/**
 * Detects the format (`{` means JSON) and parses one line.
 * @param {string} service
 * @param {string} line
 * @returns {LogRecord | null}
 */
export function parseLine(service, line) {
  const trimmed = line.replace(/^[ \t\r\n]+|[ \t\r\n]+$/g, '');
  if (trimmed === '') return null;
  return trimmed.startsWith('{') ? parseJsonLine(service, trimmed) : parseKeyValueLine(service, trimmed);
}

// Characters that end a line, or steer a terminal (ESC), for some reader of the log.
const CONTROL = /[\x00-\x1f\x7f-\x9f\u2028\u2029]/g;
const NEEDS_QUOTES = /[ "=\\\x00-\x1f\x7f-\x9f\u2028\u2029]/;

/** @param {string} ch @returns {string} */
const unicodeEscape = (ch) => `\\u${ch.charCodeAt(0).toString(16).padStart(4, '0')}`;

/** @param {string} text @returns {string} */
function jsonString(text) {
  let out = '"';
  for (const ch of text) {
    if (ch === '"') out += '\\"';
    else if (ch === '\\') out += '\\\\';
    else if (ch === '\n') out += '\\n';
    else if (ch === '\r') out += '\\r';
    else if (ch === '\t') out += '\\t';
    else if (ch.search(CONTROL) === 0) out += unicodeEscape(ch);
    else out += ch;
  }
  return `${out}"`;
}

/** Quotes only when a bare value would be misread. @param {string} text @returns {string} */
function kvValue(text) {
  if (text !== '' && !NEEDS_QUOTES.test(text)) return text;
  const escaped = text.replaceAll('\\', '\\\\').replaceAll('"', '\\"').replaceAll('\n', '\\n').replaceAll('\r', '\\r');
  return `"${escaped.replace(CONTROL, (c) => (c === '\t' ? c : unicodeEscape(c)))}"`;
}

/** @param {Record<string, string>} fields @returns {[string, string][]} */
function sortedEntries(fields) {
  return Object.entries(fields).sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
}

/**
 * `ts`, `level`, `msg`, then fields sorted by key, as one compact JSON object.
 * @param {number} ts @param {string} level @param {string} message @param {Record<string, string>} fields
 * @returns {string}
 */
export function formatJsonLine(ts, level, message, fields = {}) {
  const parts = [`"ts":${ts}`, `"level":${jsonString(parseLevel(level))}`, `"msg":${jsonString(message)}`];
  for (const [k, v] of sortedEntries(fields)) parts.push(`${jsonString(k)}:${jsonString(v)}`);
  return `{${parts.join(',')}}`;
}

/**
 * `ts=.. level=.. msg=..` then fields sorted by key, quoting where needed.
 * @param {number} ts @param {string} level @param {string} message @param {Record<string, string>} fields
 * @returns {string}
 */
export function formatKeyValueLine(ts, level, message, fields = {}) {
  const parts = [`ts=${ts}`, `level=${parseLevel(level)}`, `msg=${kvValue(message)}`];
  for (const [k, v] of sortedEntries(fields)) parts.push(`${k}=${kvValue(v)}`);
  return parts.join(' ');
}

/** What a service uses to write structured lines in its chosen format. */
export class ServiceLogger {
  #format;
  #clock;
  #sink;

  /**
   * @param {{service: string, format: 'json' | 'kv', clock: () => number, sink: (service: string, line: string) => unknown}} options
   */
  constructor({ service, format, clock, sink }) {
    if (format !== 'json' && format !== 'kv') throw new RangeError(`unknown log format: ${format}`);
    /** @readonly */
    this.service = service;
    this.#format = format === 'json' ? formatJsonLine : formatKeyValueLine;
    this.#clock = clock;
    this.#sink = sink;
  }

  /**
   * Formats one line, hands it to the sink and returns it.
   * @param {string} level @param {string} message @param {Record<string, string>} [fields]
   * @returns {string}
   */
  log(level, message, fields = {}) {
    const line = this.#format(this.#clock(), level, message, fields);
    this.#sink(this.service, line);
    return line;
  }
}

/**
 * Filters combined with AND; a missing part means "do not filter on this".
 * `fromTs` is inclusive and `toTs` exclusive, so adjacent windows never count
 * a line twice.
 * @typedef {object} LogQuery
 * @property {string} [service]
 * @property {string} [minLevel]
 * @property {number} [fromTs]
 * @property {number} [toTs]
 * @property {Record<string, string>} [fields]
 */

/** Collects lines from many services and answers queries. */
export class Aggregator {
  /** @type {LogRecord[]} */
  #records = [];
  #dropped = 0;

  /**
   * Parses and stores one line. Never throws: one malformed line must not
   * stop the pipeline.
   * @param {string} service the service the line came from
   * @param {string} line
   * @returns {boolean} false (and counted as dropped) when unparseable
   */
  ingest(service, line) {
    const record = parseLine(service, line);
    if (record === null) {
      this.#dropped += 1;
      return false;
    }
    this.#records.push(record);
    return true;
  }

  /** @returns {LogRecord[]} every record, in arrival order */
  records() {
    return [...this.#records];
  }

  /** @returns {number} how many lines could not be parsed */
  droppedCount() {
    return this.#dropped;
  }

  /**
   * Matching records sorted by timestamp, then arrival order.
   * @param {LogQuery} [q]
   * @returns {LogRecord[]}
   * @throws {RangeError} for an unknown `minLevel` or `fromTs > toTs`
   */
  query(q = {}) {
    const minRank = q.minLevel === undefined ? -1 : LOG_LEVELS.indexOf(parseLevel(q.minLevel));
    if (q.fromTs !== undefined && q.toTs !== undefined && q.fromTs > q.toTs) {
      throw new RangeError('fromTs must not be after toTs');
    }
    const fields = Object.entries(q.fields ?? {});
    const hits = this.#records.filter((r) =>
      (q.service === undefined || r.service === q.service)
      && LOG_LEVELS.indexOf(r.level) >= minRank
      && (q.fromTs === undefined || r.timestampMs >= q.fromTs)
      && (q.toTs === undefined || r.timestampMs < q.toTs)
      && fields.every(([k, v]) => r.fields[k] === v));
    // Array.prototype.sort is stable (ES2019), so equal timestamps keep arrival order.
    return hits.sort((a, b) => a.timestampMs - b.timestampMs);
  }

  /**
   * Matching records per level; every level is present, zero included.
   * @param {LogQuery} [q]
   * @returns {Record<string, number>}
   */
  countByLevel(q = {}) {
    const counts = Object.fromEntries(LOG_LEVELS.map((l) => [l, 0]));
    for (const r of this.query(q)) counts[r.level] += 1;
    return counts;
  }
}

/**
 * Runnable demo: two services log in different formats (orders writes JSON
 * lines, payments writes key=value lines) into one aggregator, which parses
 * both into the same record shape. A line it cannot parse is counted as
 * dropped instead of crashing ingestion. Then the aggregated logs are
 * queried by service, minimum level, time range and field, and counted by
 * level. A fake clock gives fixed timestamps. Ends with an invalid query.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/logaggregation/log-aggregation.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Log Aggregation: two formats, one searchable store ==');
  let now = 1000;
  const logs = new Aggregator();
  const sink = (service, line) => logs.ingest(service, line);
  const orders = new ServiceLogger({ service: 'orders', format: 'json', clock: () => now, sink });
  const payments = new ServiceLogger({ service: 'payments', format: 'kv', clock: () => now, sink });
  console.log(`orders.log(INFO) wrote -> ${orders.log('INFO', 'order created', { order_id: '42' })}`);
  now = 1010;
  console.log(`payments.log(ERROR) wrote -> ${payments.log('ERROR', 'card declined', { order_id: '42', code: 'insufficient_funds' })}`);
  now = 1020;
  orders.log('WARN', 'payment failed, order on hold', { order_id: '42' });
  now = 1030;
  orders.log('DEBUG', 'cache miss', { key: 'user:7' });
  orders.log('INFO', 'order created', { order_id: '43' });
  // Malformed input is skipped and counted, never fatal for the pipeline.
  console.log(`ingest('payments', 'not a log line') -> ${logs.ingest('payments', 'not a log line')}; droppedCount ${logs.droppedCount()}`);
  const show = (records) => records.map((r) => `${r.timestampMs} ${r.service} ${r.level} "${r.message}"`).join(' | ') || 'none';
  console.log(`records() -> ${logs.records().length} parsed`);
  console.log(`query({ fields: { order_id: '42' } }) -> ${show(logs.query({ fields: { order_id: '42' } }))}`);
  console.log(`query({ minLevel: 'WARN' }) -> ${show(logs.query({ minLevel: 'WARN' }))}`);
  console.log(`query({ service: 'orders', fromTs: 1020, toTs: 1030 }) -> ${show(logs.query({ service: 'orders', fromTs: 1020, toTs: 1030 }))}`);
  console.log(`query({ service: 'shipping' }) -> ${show(logs.query({ service: 'shipping' }))}`);
  console.log(`countByLevel() -> ${JSON.stringify(logs.countByLevel())}`);
  try {
    logs.query({ minLevel: 'FATAL' });
  } catch (err) {
    console.log(`query({ minLevel: 'FATAL' }) -> error: ${err.name}: ${err.message}`);
  }
  try {
    logs.query({ fromTs: 2000, toTs: 1000 });
  } catch (err) {
    console.log(`query({ fromTs: 2000, toTs: 1000 }) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
