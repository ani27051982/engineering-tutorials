/**
 * Metrics in the Prometheus text format, as small as this lesson needs.
 * Counters that a component keeps for itself (hits, invalidations, database
 * queries) are read when Prometheus scrapes, so the cache pays nothing for
 * them on the hot path. Only request counts and latencies are recorded as
 * they happen.
 * @module metrics
 *
 * @author Animesh Kumar Dubey
 */

/** Latency buckets in seconds: 0.5 ms to 2.5 s. */
export const BUCKETS = Object.freeze([0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5]);

/** Content-Type of the text format. */
export const PROMETHEUS_CONTENT_TYPE = 'text/plain; version=0.0.4; charset=utf-8';

const labelText = (labels) => {
  const pairs = Object.entries(labels).map(([k, v]) => `${k}="${v}"`);
  return pairs.length === 0 ? '' : `{${pairs.join(',')}}`;
};

/** Named series, rendered on demand. Label values come from fixed sets, never from a request. */
export class Metrics {
  constructor() {
    this.sources = [];
    this.counters = new Map(); // name -> { help, values: Map(label text -> number) }
    this.histograms = new Map(); // name -> { help, series: Map(label text -> state) }
  }

  /**
   * A value read at scrape time.
   * @param {string} name @param {'counter'|'gauge'} type @param {string} help
   * @param {() => [object, number][]} read label sets and their values
   */
  observeAtScrape(name, type, help, read) {
    this.sources.push({ name, type, help, read });
  }

  /** Adds one to a counter. */
  count(name, help, labels) {
    if (!this.counters.has(name)) this.counters.set(name, { help, values: new Map() });
    const { values } = this.counters.get(name);
    const key = labelText(labels);
    values.set(key, (values.get(key) ?? 0) + 1);
  }

  /** Records one duration. */
  time(name, help, labels, seconds) {
    if (!this.histograms.has(name)) this.histograms.set(name, { help, series: new Map() });
    const { series } = this.histograms.get(name);
    const key = labelText(labels);
    if (!series.has(key)) series.set(key, { labels, counts: BUCKETS.map(() => 0), sum: 0, count: 0 });
    const s = series.get(key);
    BUCKETS.forEach((b, i) => (s.counts[i] += seconds <= b ? 1 : 0)); // buckets are cumulative
    s.sum += seconds;
    s.count++;
  }

  /** @returns {string} the whole exposition */
  render() {
    const out = [];
    const head = (name, type, help) => out.push(`# HELP ${name} ${help}`, `# TYPE ${name} ${type}`);
    for (const { name, type, help, read } of this.sources) {
      head(name, type, help);
      for (const [labels, value] of read()) out.push(`${name}${labelText(labels)} ${value}`);
    }
    for (const [name, { help, values }] of this.counters) {
      head(name, 'counter', help);
      for (const [labels, value] of values) out.push(`${name}${labels} ${value}`);
    }
    for (const [name, { help, series }] of this.histograms) {
      head(name, 'histogram', help);
      for (const [key, s] of series) {
        BUCKETS.forEach((b, i) => out.push(`${name}_bucket${labelText({ ...s.labels, le: b })} ${s.counts[i]}`));
        out.push(`${name}_bucket${labelText({ ...s.labels, le: '+Inf' })} ${s.count}`, `${name}_sum${key} ${s.sum}`, `${name}_count${key} ${s.count}`);
      }
    }
    return out.join('\n') + '\n';
  }
}

/** Publishes what the cache, the loader and the database count. */
export function publishCacheMetrics(metrics, { cache, db }) {
  const s = cache.stats;
  const m = cache.strategy.stats;
  const one = (read) => () => [[{}, read()]];
  const by = (label, values) => () => Object.entries(values()).map(([k, v]) => [{ [label]: k }, v]);
  const counter = (name, help, read) => metrics.observeAtScrape(name, 'counter', help, read);
  const gauge = (name, help, read) => metrics.observeAtScrape(name, 'gauge', help, read);
  counter('query_cache_reads_total', 'Answers by source.', by('source', () => ({ hit: s.hit, stale: s.stale, miss: s.miss, coalesced: s.coalesced, bypass: s.bypass })));
  counter('query_cache_changes_total', 'Changes taken from the feed, by what became of them.', by('outcome', () => ({ applied: s.changes, invisible: s.invisibleChanges, duplicate: s.duplicateChanges, gap: s.gaps })));
  counter('query_cache_invalidated_total', 'Entries dropped or marked stale by a change.', one(() => s.invalidated));
  counter('query_cache_updated_in_place_total', 'Entries repaired by a change without a query.', one(() => s.updatedInPlace));
  counter('query_cache_stores_rejected_total', 'Loaded answers that a change had overtaken before they were stored.', one(() => s.storesRejected));
  counter('query_cache_removed_total', 'Entries removed for age or for room.', by('reason', () => ({ expired: s.expired, evicted: s.evicted })));
  counter('query_cache_refresh_errors_total', 'Background rebuilds that failed.', one(() => s.refreshErrors));
  counter('query_cache_match_nodes_total', 'Index nodes read to find affected entries.', one(() => m.nodesRead));
  counter('query_cache_match_tested_total', 'Entries tested against a change.', one(() => m.entriesTested));
  gauge('query_cache_entries', 'Entries held.', one(() => cache.entries.size));
  gauge('query_cache_applied_lsn', 'LSN of the last change applied.', one(() => cache.applied));
  gauge('query_cache_feed_lag_changes', 'Commits the cache has not seen yet.', one(() => db.table.lsn - cache.applied));
  gauge('query_cache_loads_running', 'Loads in progress.', one(() => cache.loader.running));
  gauge('query_cache_loads_waiting', 'Loads waiting for a free load slot.', one(() => cache.loader.queue.length));
  counter('db_queries_total', 'Queries that reached the database.', one(() => db.stats.queries));
  counter('db_rows_walked_total', 'Index entries walked by the database.', one(() => db.stats.examined));
  counter('db_errors_total', 'Failed queries.', one(() => db.stats.errors));
  gauge('db_in_flight', 'Database connections in use.', one(() => db.inFlight));
  gauge('db_in_flight_peak', 'Most connections in use at once since the start.', one(() => db.stats.peakInFlight));
}
