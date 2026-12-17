// Unit tests: microservices/logaggregation
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  Aggregator, ServiceLogger, formatJsonLine, formatKeyValueLine, parseJsonLine, parseKeyValueLine, parseLine,
} from '../../microservices/logaggregation/log-aggregation.js';

const record = (timestampMs, service, level, message, fields) => ({ timestampMs, service, level, message, fields });

test('JSON line becomes a record with string fields', () => {
  assert.deepEqual(parseLine('orders', '{"ts":1000,"level":"info","msg":"created","order_id":42,"vip":false}'),
    record(1000, 'orders', 'INFO', 'created', { order_id: '42', vip: 'false' }));
});

test('key=value line becomes the same shape', () => {
  assert.deepEqual(parseLine('payments', 'ts=1000 level=INFO msg=created order_id=42 vip=false'),
    record(1000, 'payments', 'INFO', 'created', { order_id: '42', vip: 'false' }));
});

test('key=value quoting and escapes', () => {
  const r = parseKeyValueLine('s', String.raw`ts=1 level=WARN msg="a \"b\" c\\d\ne" empty="" bare=x=y`);
  assert.equal(r.message, 'a "b" c\\d\ne');
  assert.deepEqual(r.fields, { empty: '', bare: 'x=y' });
});

const BAD = ['', '   ', 'ts=1 level=INFO', 'level=INFO msg=x', 'ts=1 level=TRACE msg=x', 'ts=1x level=INFO msg=x',
  'ts=1 level=INFO msg=x stray', 'ts=1 level=INFO msg="open', 'ts=1 level=INFO msg="a"b',
  String.raw`ts=1 level=INFO msg="bad \t escape"`, 'ts=1 level=INFO msg=x 9key=v', 'ts=1 level=INFO msg=a"b',
  '{"ts":1,"level":"INFO","msg":"x","f":1.5}', '{"ts":1,"level":"INFO","msg":"x","f":1.0}',
  '{"ts":1,"level":"INFO","msg":"x","f":[1]}', '{"ts":1,"level":"INFO","msg":"x","f":null}',
  '{"ts":1,"level":"INFO","msg":42}', '{"ts":-1,"level":"INFO","msg":"x"}', '{"ts":1,"level":"INFO","msg":"x"} trailing',
  '{"ts":NaN,"level":"INFO","msg":"x"}', '{"ts":1,"level":"INFO","msg":"x","n":1234567890123456789}'];
for (const line of BAD) {
  test(`unparseable line returns null: ${JSON.stringify(line)}`, () => {
    assert.equal(parseLine('s', line), null);
  });
}

test('JSON parser accepts whitespace and 18-digit integers', () => {
  const r = parseJsonLine('s', '{ "ts" : 5 , "level" : "ERROR" , "msg" : "x" , "n" : -123456789012345678 }');
  assert.deepEqual(r.fields, { n: '-123456789012345678' });
});

test('formatters round-trip', () => {
  const fields = { z: 'last', a: 'with space', q: 'say "hi"', e: '' };
  for (const line of [formatJsonLine(7, 'WARN', 'multi\nline', fields), formatKeyValueLine(7, 'WARN', 'multi\nline', fields)]) {
    assert.deepEqual(parseLine('s', line), record(7, 's', 'WARN', 'multi\nline', fields));
  }
  assert.equal(formatKeyValueLine(1, 'info', 'ok', { b: '2', a: '1' }), 'ts=1 level=INFO msg=ok a=1 b=2');
  assert.equal(formatJsonLine(1, 'INFO', 'ok'), '{"ts":1,"level":"INFO","msg":"ok"}');
});

test('service logger writes through the sink', () => {
  const lines = [];
  const logger = new ServiceLogger({ service: 'orders', format: 'json', clock: () => 50, sink: (s, l) => lines.push([s, l]) });
  logger.log('INFO', 'created', { order_id: '1' });
  assert.deepEqual(lines, [['orders', '{"ts":50,"level":"INFO","msg":"created","order_id":"1"}']]);
  assert.throws(() => new ServiceLogger({ service: 'x', format: 'xml', clock: () => 0, sink: () => {} }), RangeError);
});

function build() {
  const agg = new Aggregator();
  agg.ingest('orders', '{"ts":300,"level":"INFO","msg":"c","cid":"1"}');
  agg.ingest('payments', 'ts=100 level=ERROR msg=a cid=1');
  agg.ingest('orders', 'ts=200 level=DEBUG msg=b cid=2');
  agg.ingest('gateway', 'ts=200 level=WARN msg=b2 cid=1');
  return agg;
}
const messages = (records) => records.map((r) => r.message);

test('ingest counts dropped lines and keeps arrival order', () => {
  const agg = build();
  assert.equal(agg.ingest('orders', 'nonsense'), false);
  assert.equal(agg.droppedCount(), 1);
  assert.deepEqual(messages(agg.records()), ['c', 'a', 'b', 'b2']);
});

test('query sorts by time then arrival and combines filters', () => {
  const agg = build();
  assert.deepEqual(messages(agg.query()), ['a', 'b', 'b2', 'c']);
  assert.deepEqual(messages(agg.query({ service: 'orders' })), ['b', 'c']);
  assert.deepEqual(messages(agg.query({ minLevel: 'warn' })), ['a', 'b2']);
  assert.deepEqual(messages(agg.query({ fromTs: 200, toTs: 300 })), ['b', 'b2']);
  assert.deepEqual(messages(agg.query({ fields: { cid: '1' }, minLevel: 'INFO' })), ['a', 'b2', 'c']);
  assert.deepEqual(agg.query({ fields: { cid: '9' } }), []);
});

test('invalid queries throw', () => {
  assert.throws(() => build().query({ minLevel: 'TRACE' }), RangeError);
  assert.throws(() => build().query({ fromTs: 5, toTs: 4 }), RangeError);
});

test('countByLevel includes zero counts', () => {
  const agg = build();
  assert.deepEqual(agg.countByLevel(), { DEBUG: 1, INFO: 1, WARN: 1, ERROR: 1 });
  assert.deepEqual(agg.countByLevel({ service: 'orders' }), { DEBUG: 1, INFO: 1, WARN: 0, ERROR: 0 });
});
