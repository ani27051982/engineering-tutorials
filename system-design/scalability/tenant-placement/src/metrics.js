/**
 * Metrics in the Prometheus text format. Values that a part keeps for itself are read when somebody asks for
 * /metrics; only requests are counted as they happen.
 *
 * One rule matters here more than elsewhere: a thousand customers times a dozen servers times ten reasons are too
 * many series. So requests are counted per server, and customers appear by name only in the gauges of the map.
 * @module metrics
 *
 * @author Animesh Kumar Dubey
 */

/** Upper bounds of the buckets for durations, in seconds. */
export const BUCKETS = Object.freeze([0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5]);

const text = (labels) => {
  const inside = Object.entries(labels).map(([k, v]) => `${k}="${v}"`).join(',');
  return inside && `{${inside}}`;
};

/** Counters, histograms, and values read on demand. */
export class Metrics {
  constructor() {
    this.families = new Map(); // name -> {type, help, series: Map(labels -> value), read}
  }

  #family(name, type, help) {
    if (!this.families.has(name)) this.families.set(name, { type, help, series: new Map() });
    return this.families.get(name);
  }

  /** Adds one. */
  count(name, help, labels) {
    const { series } = this.#family(name, 'counter', help);
    series.set(text(labels), (series.get(text(labels)) ?? 0) + 1);
  }

  /** Records a duration. */
  time(name, help, labels, seconds) {
    const { series } = this.#family(name, 'histogram', help);
    if (!series.has(text(labels))) series.set(text(labels), { labels, counts: BUCKETS.map(() => 0), sum: 0, count: 0 });
    const s = series.get(text(labels));
    BUCKETS.forEach((b, i) => (s.counts[i] += seconds <= b ? 1 : 0));
    s.sum += seconds;
    s.count++;
  }

  /** A value that is read when it is asked for. @param {() => [object, number][]} read label sets and values */
  onDemand(name, type, help, read) {
    this.#family(name, type, help).read = read;
  }

  /** @returns {string} everything, for `GET /metrics` */
  render() {
    const out = [];
    for (const [name, { type, help, series, read }] of this.families) {
      out.push(`# HELP ${name} ${help}`, `# TYPE ${name} ${type}`);
      if (read) for (const [labels, value] of read()) out.push(`${name}${text(labels)} ${value}`);
      for (const [labels, s] of series) {
        if (type === 'counter') {
          out.push(`${name}${labels} ${s}`);
          continue;
        }
        BUCKETS.forEach((b, i) => out.push(`${name}_bucket${text({ ...s.labels, le: b })} ${s.counts[i]}`));
        out.push(`${name}_bucket${text({ ...s.labels, le: '+Inf' })} ${s.count}`, `${name}_sum${labels} ${s.sum}`, `${name}_count${labels} ${s.count}`);
      }
    }
    return `${out.join('\n')}\n`;
  }
}
