/**
 * A small metrics library: counters, gauges and latency histograms with
 * labels, rendered in the Prometheus text exposition format for
 * `GET /metrics`.
 *
 * Histograms keep two things:
 * - cumulative bucket counts, which is what Prometheus scrapes (the server
 *   then computes quantiles across every instance with histogram_quantile);
 * - a bounded ring of the most recent raw samples, so this process can
 *   print exact p50 / p95 / p99 itself (load tests, /health) without a
 *   Prometheus server.
 * @module metrics
 *
 * Author: Animesh Kumar Dubey
 */

/** Default latency buckets in seconds: 0.5 ms to 2.5 s. */
export const DEFAULT_BUCKETS = [0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5];

const NAME = /^[a-zA-Z_:][a-zA-Z0-9_:]*$/;

/** Turns a labels object into a stable key and the `{a="b"}` text. */
function labelText(labels = {}) {
  const keys = Object.keys(labels).sort();
  if (keys.length === 0) return '';
  // Escape backslash, quote and newline, as the exposition format requires.
  const esc = (v) => String(v).replace(/\\/g, '\\\\').replace(/"/g, '\\"').replace(/\n/g, '\\n');
  return `{${keys.map((k) => `${k}="${esc(labels[k])}"`).join(',')}}`;
}

/** Formats a number the way Prometheus expects (+Inf, integers without ".0"). */
function num(v) {
  if (v === Infinity) return '+Inf';
  if (v === -Infinity) return '-Inf';
  return Number.isInteger(v) ? String(v) : String(Number(v.toPrecision(12)));
}

/**
 * Nearest-rank percentile of a list of numbers.
 * @param {number[]} values (any order)
 * @param {number} p 0..100
 * @returns {number} 0 for an empty list
 */
export function percentile(values, p) {
  if (values.length === 0) return 0;
  const sorted = Float64Array.from(values).sort();
  const rank = Math.max(1, Math.ceil((p / 100) * sorted.length));
  return sorted[Math.min(rank, sorted.length) - 1];
}

class Metric {
  constructor(name, help, type) {
    if (!NAME.test(name)) throw new TypeError(`invalid metric name: ${name}`);
    Object.assign(this, { name, help, type });
    this.series = new Map(); // label text -> state
  }

  _state(labels, make) {
    const key = labelText(labels);
    let s = this.series.get(key);
    if (!s) {
      s = make();
      this.series.set(key, s);
    }
    return s;
  }
}

/** A value that only goes up (requests, errors, cache hits). */
export class Counter extends Metric {
  constructor(name, help) {
    super(name, help, 'counter');
  }

  /** @param {object} [labels] @param {number} [n=1] must be >= 0 */
  inc(labels = {}, n = 1) {
    if (n < 0) throw new RangeError('a counter can only go up');
    this._state(labels, () => ({ value: 0 })).value += n;
  }

  /**
   * Copies a count kept by another component (cache hits, events sent)
   * into this counter at scrape time. The source must only ever grow.
   * @param {object} labels @param {number} value
   */
  sync(labels, value) {
    this._state(labels, () => ({ value: 0 })).value = value;
  }

  /** @param {object} [labels] @returns {number} */
  get(labels = {}) {
    return this.series.get(labelText(labels))?.value ?? 0;
  }

  /** @returns {number} sum over every label set */
  total() {
    let t = 0;
    for (const s of this.series.values()) t += s.value;
    return t;
  }

  lines() {
    return [...this.series].map(([l, s]) => `${this.name}${l} ${num(s.value)}`);
  }
}

/** A value that goes up and down (queue depth, cache size). */
export class Gauge extends Metric {
  constructor(name, help) {
    super(name, help, 'gauge');
  }

  /** @param {object} labels @param {number} value */
  set(labels, value) {
    this._state(labels, () => ({ value: 0 })).value = value;
  }

  /** @param {object} [labels] @param {number} [n=1] */
  inc(labels = {}, n = 1) {
    this._state(labels, () => ({ value: 0 })).value += n;
  }

  /** @param {object} [labels] @returns {number} */
  get(labels = {}) {
    return this.series.get(labelText(labels))?.value ?? 0;
  }

  lines() {
    return [...this.series].map(([l, s]) => `${this.name}${l} ${num(s.value)}`);
  }
}

/** A latency (or size) distribution. */
export class Histogram extends Metric {
  /**
   * @param {string} name
   * @param {string} help
   * @param {{buckets?: number[], maxSamples?: number}} [options]
   */
  constructor(name, help, { buckets = DEFAULT_BUCKETS, maxSamples = 10_000 } = {}) {
    super(name, help, 'histogram');
    this.buckets = [...buckets].sort((a, b) => a - b);
    this.maxSamples = maxSamples;
  }

  /** @param {object} labels @param {number} value */
  observe(labels, value) {
    const s = this._state(labels, () => ({ counts: new Array(this.buckets.length).fill(0), sum: 0, count: 0, samples: [], next: 0 }));
    for (let i = 0; i < this.buckets.length; i++) {
      if (value <= this.buckets[i]) {
        s.counts[i]++;
        break;
      }
    }
    s.sum += value;
    s.count++;
    // Ring buffer: memory stays bounded however long the process runs.
    if (s.samples.length < this.maxSamples) s.samples.push(value);
    else {
      s.samples[s.next] = value;
      s.next = (s.next + 1) % this.maxSamples;
    }
  }

  /**
   * Exact percentiles over the recent samples of one label set (or of all
   * label sets when `labels` is null).
   * @param {object|null} [labels]
   * @returns {{count: number, p50: number, p95: number, p99: number}}
   */
  summary(labels = null) {
    const states = labels === null ? [...this.series.values()] : [this.series.get(labelText(labels))].filter(Boolean);
    const samples = states.flatMap((s) => s.samples);
    const count = states.reduce((t, s) => t + s.count, 0);
    return { count, p50: percentile(samples, 50), p95: percentile(samples, 95), p99: percentile(samples, 99) };
  }

  lines() {
    const out = [];
    for (const [l, s] of this.series) {
      const inner = l ? l.slice(1, -1) + ',' : '';
      let cumulative = 0;
      this.buckets.forEach((b, i) => {
        cumulative += s.counts[i];
        out.push(`${this.name}_bucket{${inner}le="${num(b)}"} ${cumulative}`);
      });
      out.push(`${this.name}_bucket{${inner}le="+Inf"} ${s.count}`);
      out.push(`${this.name}_sum${l} ${num(s.sum)}`);
      out.push(`${this.name}_count${l} ${s.count}`);
    }
    return out;
  }
}

/** Holds named metrics and renders them all. */
export class Registry {
  constructor() {
    this.metrics = new Map();
    this.collectors = [];
  }

  #add(metric) {
    const existing = this.metrics.get(metric.name);
    if (existing) {
      if (existing.type !== metric.type) throw new TypeError(`${metric.name} already registered as ${existing.type}`);
      return existing; // idempotent: two components may ask for one metric
    }
    this.metrics.set(metric.name, metric);
    return metric;
  }

  /**
   * Adds a metric object made elsewhere (the shop keeps its own step
   * latency histogram so the simulation can read it without a registry).
   * @template T @param {T} metric @returns {T}
   */
  register(metric) {
    return this.#add(metric);
  }

  /** @returns {Counter} */
  counter(name, help) {
    return this.#add(new Counter(name, help));
  }

  /** @returns {Gauge} */
  gauge(name, help) {
    return this.#add(new Gauge(name, help));
  }

  /** @returns {Histogram} */
  histogram(name, help, options) {
    return this.#add(new Histogram(name, help, options));
  }

  /**
   * Registers a function called before every render, used to copy values
   * that live elsewhere (cache size, queue depth) into gauges.
   * @param {() => void} fn
   */
  onCollect(fn) {
    this.collectors.push(fn);
  }

  /** @returns {string} Prometheus text exposition format (version 0.0.4) */
  render() {
    for (const fn of this.collectors) fn();
    const out = [];
    for (const m of [...this.metrics.values()].sort((a, b) => (a.name < b.name ? -1 : 1))) {
      out.push(`# HELP ${m.name} ${m.help}`, `# TYPE ${m.name} ${m.type}`, ...m.lines());
    }
    return out.join('\n') + '\n';
  }
}

/** Content-Type of the Prometheus text format. */
export const PROMETHEUS_CONTENT_TYPE = 'text/plain; version=0.0.4; charset=utf-8';
