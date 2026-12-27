/**
 * Distributed tracing: follow one request through many services.
 *
 * Every unit of work is a *span* (trace id, span id, parent id, name,
 * service, start/end time, attributes, status). All spans of one request
 * share a *trace id*; each span points at its parent, so together they form a
 * tree. Services pass their position in that tree to each other in the W3C
 * `traceparent` header: `00-<32 hex trace id>-<16 hex span id>-<2 hex flags>`.
 *
 * Finished spans are exported to a {@link SpanCollector}; {@link buildTrace}
 * puts one trace back together with durations and the critical path (the
 * chain of calls that finished last).
 *
 * Time comes from an injected `clock()` (integer milliseconds) and ids from
 * an injected generator, so every test is deterministic. Behaviour matches
 * `fixtures/regression/distributedtracing.json`.
 *
 * @module microservices/distributedtracing/distributed-tracing
 *
 * @author Animesh Kumar Dubey
 */

/** Name of the W3C trace-context header (looked up case-insensitively). */
export const TRACEPARENT_HEADER = 'traceparent';

/** Span outcomes. A new span is UNSET until the code decides. */
export const SpanStatus = Object.freeze({
  UNSET: 'UNSET',
  OK: 'OK',
  ERROR: 'ERROR',
});

const LOWER_HEX = /^[0-9a-f]+$/;
const ZERO_TRACE = '0'.repeat(32);
const ZERO_SPAN = '0'.repeat(16);

/**
 * @typedef {object} SpanContext
 * @property {string} traceId 32 lower-case hex characters
 * @property {string} spanId 16 lower-case hex characters
 * @property {boolean} sampled whether spans of this trace are recorded
 */

/**
 * @typedef {object} IdGenerator
 * @property {() => string} nextTraceId 32 lower-case hex characters, not all zero
 * @property {() => string} nextSpanId 16 lower-case hex characters, not all zero
 */

/**
 * Deterministic ids: trace ids 1, 2, ... as 32 hex digits and span ids 1, 2,
 * ... as 16, from two independent counters. Starting at 1 matters: an
 * all-zero id is invalid in `traceparent`.
 * @implements {IdGenerator}
 */
export class SequentialIdGenerator {
  #traces = 0n;
  #spans = 0n;

  /** @returns {string} the next trace id */
  nextTraceId() {
    this.#traces += 1n;
    return this.#traces.toString(16).padStart(32, '0');
  }

  /** @returns {string} the next span id */
  nextSpanId() {
    this.#spans += 1n;
    return this.#spans.toString(16).padStart(16, '0');
  }
}

/** Thrown when a finished span is changed or ended again. */
export class SpanEndedError extends Error {
  /** @param {string} name the span's name */
  constructor(name) {
    super(`span already ended: ${name}`);
    this.name = 'SpanEndedError';
  }
}

/**
 * An immutable, finished span: what a collector stores.
 * @typedef {object} SpanData
 * @property {string} traceId
 * @property {string} spanId
 * @property {string | null} parentId null for a root span
 * @property {string} name
 * @property {string} service
 * @property {number} startMs
 * @property {number} endMs
 * @property {string} status one of {@link SpanStatus}
 * @property {Record<string, string>} attributes
 */

/**
 * Builds a frozen {@link SpanData}.
 * @param {Omit<SpanData, 'attributes' | 'status'> & {status?: string, attributes?: Record<string, string>}} fields
 * @returns {Readonly<SpanData>}
 */
export function spanData({ traceId, spanId, parentId = null, name, service, startMs, endMs, status = SpanStatus.UNSET, attributes = {} }) {
  return Object.freeze({ traceId, spanId, parentId, name, service, startMs, endMs, status, attributes: Object.freeze({ ...attributes }) });
}

/**
 * End minus start.
 * @param {SpanData} span
 * @returns {number} milliseconds
 */
export function durationMs(span) {
  return span.endMs - span.startMs;
}

/** In-memory stand-in for a tracing back end (Jaeger, Zipkin, Tempo...). */
export class SpanCollector {
  /** @type {SpanData[]} */
  #spans = [];

  /** @param {SpanData} span one finished span */
  export(span) {
    this.#spans.push(span);
  }

  /** @returns {SpanData[]} every span, in arrival order (children usually first) */
  spans() {
    return [...this.#spans];
  }

  /**
   * @param {string} traceId
   * @returns {SpanData[]} the spans of one trace, in arrival order
   */
  trace(traceId) {
    return this.#spans.filter((s) => s.traceId === traceId);
  }

  /** @returns {string[]} distinct trace ids in first-seen order */
  traceIds() {
    return [...new Set(this.#spans.map((s) => s.traceId))];
  }
}

/** A span in progress. Create it with {@link Tracer#startSpan}. */
export class Span {
  #context;
  #clock;
  #collector;
  /** @type {number | null} */
  #endMs = null;
  /** @type {Record<string, string>} */
  #attributes = {};
  #status = SpanStatus.UNSET;

  /**
   * Internal: use {@link Tracer} instead.
   * @param {{context: SpanContext, parentId: string | null, name: string, service: string, clock: () => number, collector: SpanCollector}} init
   */
  constructor({ context, parentId, name, service, clock, collector }) {
    this.#context = Object.freeze({ ...context });
    /** @readonly */
    this.parentId = parentId;
    /** @readonly */
    this.name = name;
    /** @readonly */
    this.service = service;
    this.#clock = clock;
    this.#collector = collector;
    /** @readonly */
    this.startMs = clock();
  }

  /** @returns {string} the trace this span belongs to */
  get traceId() {
    return this.#context.traceId;
  }

  /** @returns {string} this span's own id */
  get spanId() {
    return this.#context.spanId;
  }

  /** @returns {string} current status */
  get status() {
    return this.#status;
  }

  /** @returns {Readonly<SpanContext>} what to propagate to a child or another service */
  context() {
    return this.#context;
  }

  #checkOpen() {
    if (this.#endMs !== null) throw new SpanEndedError(this.name);
  }

  /**
   * Attaches `key=value`, replacing an earlier value.
   * @param {string} key
   * @param {string} value
   * @throws {SpanEndedError} once the span has ended
   */
  setAttribute(key, value) {
    this.#checkOpen();
    this.#attributes[key] = String(value);
  }

  /**
   * @param {string} status UNSET, OK or ERROR
   * @throws {SpanEndedError} once the span has ended
   * @throws {RangeError} for any other status
   */
  setStatus(status) {
    this.#checkOpen();
    if (!Object.hasOwn(SpanStatus, status)) throw new RangeError(`unknown span status: ${status}`);
    this.#status = status;
  }

  /**
   * Finishes the span and exports it unless the trace is not sampled. An
   * unsampled span still propagates its context, so downstream services make
   * the same decision; it is just never stored.
   * @returns {Readonly<SpanData>}
   * @throws {SpanEndedError} when called twice
   */
  end() {
    this.#checkOpen();
    this.#endMs = this.#clock();
    const data = spanData({
      traceId: this.traceId, spanId: this.spanId, parentId: this.parentId, name: this.name, service: this.service,
      startMs: this.startMs, endMs: this.#endMs, status: this.#status, attributes: this.#attributes,
    });
    if (this.#context.sampled) this.#collector.export(data);
    return data;
  }
}

/** Starts spans for one service. */
export class Tracer {
  #clock;
  #ids;
  #collector;

  /**
   * @param {{service: string, clock: () => number, ids: IdGenerator, collector: SpanCollector}} options
   */
  constructor({ service, clock, ids, collector }) {
    /** @readonly */
    this.service = service;
    this.#clock = clock;
    this.#ids = ids;
    this.#collector = collector;
  }

  /**
   * Starts a child of `parent`, or the root of a new sampled trace.
   * @param {string} name operation name
   * @param {SpanContext | null} [parent]
   * @returns {Span}
   */
  startSpan(name, parent = null) {
    // The trace id is drawn before the span id (the contract fixes the order).
    const traceId = parent ? parent.traceId : this.#ids.nextTraceId();
    const context = { traceId, spanId: this.#ids.nextSpanId(), sampled: parent ? parent.sampled : true };
    return new Span({
      context, parentId: parent ? parent.spanId : null, name, service: this.service,
      clock: this.#clock, collector: this.#collector,
    });
  }

  /**
   * Continues the trace in `headers`; a missing or invalid header starts a new
   * trace. Never throws for a bad header: a broken caller must not break us.
   * @param {string} name
   * @param {Record<string, string>} headers
   * @returns {Span}
   */
  startSpanFromHeaders(name, headers) {
    return this.startSpan(name, extract(headers));
  }
}

/**
 * @param {SpanContext} context
 * @returns {string} `00-<trace>-<span>-<01 | 00>`
 */
export function formatTraceparent(context) {
  return `00-${context.traceId}-${context.spanId}-${context.sampled ? '01' : '00'}`;
}

/**
 * Parses a version-00 header. Strict on purpose: upper-case hex, all-zero
 * ids, unknown versions and surrounding whitespace are rejected, so a garbled
 * header starts a fresh trace instead of gluing requests together.
 * @param {string} text
 * @returns {SpanContext | null}
 */
export function parseTraceparent(text) {
  if (typeof text !== 'string' || text.length !== 55) return null;
  const parts = text.split('-');
  if (parts.length !== 4 || parts.map((p) => p.length).join() !== '2,32,16,2') return null;
  if (!parts.every((p) => LOWER_HEX.test(p))) return null;
  const [version, traceId, spanId, flags] = parts;
  if (version !== '00' || traceId === ZERO_TRACE || spanId === ZERO_SPAN) return null;
  return { traceId, spanId, sampled: (Number.parseInt(flags, 16) & 0x01) === 1 };
}

/**
 * Writes `traceparent` into `headers` (dropping other-cased copies so the
 * receiver sees one value) and returns the same object.
 * @param {SpanContext} context
 * @param {Record<string, string>} headers
 * @returns {Record<string, string>}
 */
export function inject(context, headers) {
  for (const key of Object.keys(headers)) {
    if (key.toLowerCase() === TRACEPARENT_HEADER) delete headers[key];
  }
  headers[TRACEPARENT_HEADER] = formatTraceparent(context);
  return headers;
}

/**
 * Reads `traceparent`; header names are case-insensitive.
 * @param {Record<string, string>} headers
 * @returns {SpanContext | null}
 */
export function extract(headers) {
  for (const [key, value] of Object.entries(headers ?? {})) {
    if (key.toLowerCase() === TRACEPARENT_HEADER) return parseTraceparent(value);
  }
  return null;
}

/** The spans do not form one trace: empty, mixed, duplicated or cyclic. */
export class TraceError extends Error {
  /** @param {string} message */
  constructor(message) {
    super(message);
    this.name = 'TraceError';
  }
}

/**
 * @typedef {object} TraceNode
 * @property {SpanData} span
 * @property {TraceNode[]} children ordered by start time, then span id
 * @property {number} durationMs
 */

/**
 * Start time first; the span id makes the order total so every language agrees.
 * @param {SpanData} a
 * @param {SpanData} b
 */
function byStart(a, b) {
  if (a.startMs !== b.startMs) return a.startMs - b.startMs;
  return a.spanId < b.spanId ? -1 : a.spanId > b.spanId ? 1 : 0;
}

/** A trace rebuilt from its spans. Create it with {@link buildTrace}. */
export class TraceTree {
  #roots;

  /** @param {TraceNode[]} roots internal: use {@link buildTrace} */
  constructor(roots) {
    this.#roots = roots;
  }

  /** @returns {TraceNode[]} the real root plus any orphans, in start order */
  roots() {
    return [...this.#roots];
  }

  /** @returns {string[]} a text waterfall: `service:name 12ms`, two spaces per level */
  render() {
    const lines = [];
    const walk = (node, depth) => {
      const suffix = node.span.status === SpanStatus.ERROR ? ' ERROR' : '';
      lines.push(`${'  '.repeat(depth)}${node.span.service}:${node.span.name} ${node.durationMs}ms${suffix}`);
      for (const child of node.children) walk(child, depth + 1);
    };
    for (const root of this.#roots) walk(root, 0);
    return lines;
  }

  /**
   * From the first root, follows the child that finished last until a leaf.
   * Of children that ran at the same time, that is the one the parent waited
   * for. Children that ran one after another all took their share, and this
   * simple path names only the last. Ties keep the earlier child.
   * @returns {TraceNode[]}
   */
  criticalPath() {
    const path = [this.#roots[0]];
    for (let node = this.#roots[0]; node.children.length > 0; ) {
      let best = node.children[0];
      for (const child of node.children) {
        if (child.span.endMs > best.span.endMs) best = child;
      }
      path.push(best);
      node = best;
    }
    return path;
  }
}

/**
 * Rebuilds the tree of one trace. A span whose parent is not among `spans`
 * becomes an extra root: its parent's service may not have reported yet.
 * @param {SpanData[]} spans
 * @returns {TraceTree}
 * @throws {TraceError} for no spans, several traces, a duplicated span id or a cycle
 */
export function buildTrace(spans) {
  if (spans.length === 0) throw new TraceError('no spans');
  if (new Set(spans.map((s) => s.traceId)).size !== 1) throw new TraceError('spans belong to more than one trace');
  const ids = new Set(spans.map((s) => s.spanId));
  if (ids.size !== spans.length) throw new TraceError('duplicate span id');
  /** @type {Map<string, SpanData[]>} */
  const children = new Map();
  const roots = [];
  for (const span of spans) {
    if (span.parentId !== null && ids.has(span.parentId)) {
      if (!children.has(span.parentId)) children.set(span.parentId, []);
      children.get(span.parentId).push(span);
    } else {
      roots.push(span);
    }
  }
  let reached = 0;
  /** @returns {TraceNode} */
  const node = (span) => {
    reached += 1;
    const kids = [...(children.get(span.spanId) ?? [])].sort(byStart).map(node);
    return { span, children: kids, durationMs: durationMs(span) };
  };
  const tree = new TraceTree(roots.sort(byStart).map(node));
  // Every unreached span has a parent inside the set: they point at each other in a loop.
  if (reached !== spans.length) throw new TraceError('cycle in parent ids');
  return tree;
}

/**
 * Runnable demo: a checkout request crosses three services (gateway, orders,
 * payments). Each service starts its span from the `traceparent` header it
 * received, so all spans share one trace id and point at their parent. A
 * fake clock gives the spans fixed durations; the collected spans are then
 * rebuilt into a tree, rendered, and the critical path is printed. Also
 * shows a failed span, an invalid header (which starts a new trace) and
 * changing a span after it ended.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/distributedtracing/distributed-tracing.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Distributed Tracing: spans across three services ==');
  let now = 0;
  const clock = () => now;
  const collector = new SpanCollector();
  const ids = new SequentialIdGenerator();
  const tracer = (service) => new Tracer({ service, clock, ids, collector });
  const gateway = tracer('gateway');
  const orders = tracer('orders');
  const payments = tracer('payments');

  const root = gateway.startSpan('GET /checkout');
  // The context travels in the traceparent header of each outgoing call.
  const toOrders = inject(root.context(), { 'content-type': 'application/json' });
  console.log(`gateway -> orders headers ${JSON.stringify(toOrders)}`);
  now = 2;
  const orderSpan = orders.startSpanFromHeaders('POST /orders', toOrders);
  orderSpan.setAttribute('order.items', 3);
  now = 5;
  const lookup = orders.startSpan('SELECT stock', orderSpan.context());
  now = 9;
  lookup.end();
  const paySpan = payments.startSpanFromHeaders('POST /charge', inject(orderSpan.context(), {}));
  now = 25;
  paySpan.setStatus(SpanStatus.ERROR);
  paySpan.setAttribute('error', 'card declined');
  paySpan.end();
  now = 27;
  orderSpan.end();
  now = 30;
  root.end();

  console.log(`one trace id for all spans -> ${collector.traceIds().join(', ')} (${collector.spans().length} spans)`);
  const tree = buildTrace(collector.trace(root.traceId));
  console.log('buildTrace(...).render() ->');
  for (const line of tree.render()) console.log(`  ${line}`);
  // The critical path follows the child that finished last at each level.
  console.log(`criticalPath() -> ${tree.criticalPath().map((n) => `${n.span.service}:${n.span.name}`).join(' > ')}`);
  const failed = collector.spans().find((s) => s.status === SpanStatus.ERROR);
  console.log(`failed span -> ${failed.service}:${failed.name} ${durationMs(failed)} ms ${JSON.stringify(failed.attributes)}`);
  // A malformed header is ignored, so the callee starts a fresh trace.
  console.log(`parseTraceparent('00-xyz') -> ${parseTraceparent('00-xyz')}`);
  const orphan = orders.startSpanFromHeaders('GET /orders', { traceparent: 'garbage' });
  console.log(`span from a bad header -> new trace ${orphan.traceId !== root.traceId}, parentId ${orphan.parentId}`);
  try {
    root.setAttribute('late', true);
  } catch (err) {
    console.log(`root.setAttribute after end() -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
