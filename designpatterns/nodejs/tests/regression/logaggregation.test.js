// Regression: fixtures/regression/logaggregation.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import {
  Aggregator, formatJsonLine, formatKeyValueLine, parseLine,
} from '../../microservices/logaggregation/log-aggregation.js';

const fixture = loadFixture('logaggregation');

for (const c of fixture.parse) {
  test(`logaggregation parse: ${c.name}`, () => {
    const r = parseLine(c.service, c.line);
    const actual = r === null ? null
      : { ts: r.timestampMs, service: r.service, level: r.level, message: r.message, fields: { ...r.fields } };
    assert.deepEqual(actual, c.expected);
  });
}

for (const c of fixture.format) {
  test(`logaggregation format: ${c.name}`, () => {
    assert.equal(formatJsonLine(c.ts, c.level, c.message, c.fields), c.json);
    assert.equal(formatKeyValueLine(c.ts, c.level, c.message, c.fields), c.kv);
  });
}

/** Fixture query keys are snake_case; the JavaScript query object is camelCase. */
function toQuery(q) {
  return { service: q.service, minLevel: q.min_level, fromTs: q.from_ts, toTs: q.to_ts, fields: q.fields };
}

for (const c of fixture.cases) {
  test(`logaggregation queries: ${c.name}`, () => {
    const agg = new Aggregator();
    for (const [service, line] of c.lines) agg.ingest(service, line);
    assert.equal(agg.droppedCount(), c.expected_dropped);
    assert.deepEqual(agg.countByLevel(), c.expected_counts);
    for (const q of c.queries) {
      if (q.expected === ERROR) {
        assert.throws(() => agg.query(toQuery(q.query)), RangeError, JSON.stringify(q.query));
        continue;
      }
      const got = agg.query(toQuery(q.query)).map((r) => `${r.timestampMs} ${r.service} ${r.level} ${r.message}`);
      assert.deepEqual(got, q.expected, JSON.stringify(q.query));
    }
  });
}
