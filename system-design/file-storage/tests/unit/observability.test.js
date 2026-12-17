/**
 * Unit tests: the metrics registry and structured logs (src/metrics.js,
 * src/log.js), and the metrics the Drive service keeps.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { sha256 } from '../../src/blockstore.js';
import { ManualClock } from '../../src/clock.js';
import { randomBytes } from '../../src/errors.js';
import { DurableBlockStore } from '../../src/durability.js';
import { createLogger, requestIdFrom } from '../../src/log.js';
import { Registry, percentile } from '../../src/metrics.js';
import { ROOT } from '../../src/namespace.js';
import { makeDrive, pieces, uploadNow } from '../../scripts/drive-scenarios.js';

describe('metrics registry', () => {
  it('renders counters, gauges and histograms in Prometheus text format', () => {
    const r = new Registry();
    r.counter('http_requests_total', 'Requests.').inc({ route: 'commit', status: '201' }, 3);
    r.gauge('sessions', 'Open.').set({}, 7);
    const h = r.histogram('latency_seconds', 'Latency.', { buckets: [0.01, 0.1] });
    for (const v of [0.005, 0.05, 5]) h.observe({ route: 'commit' }, v);
    const text = r.render();
    assert.match(text, /# TYPE http_requests_total counter\nhttp_requests_total\{route="commit",status="201"\} 3\n/);
    assert.match(text, /sessions 7\n/);
    assert.match(text, /latency_seconds_bucket\{route="commit",le="0.1"\} 2\n/);
    assert.match(text, /latency_seconds_bucket\{route="commit",le="\+Inf"\} 3\n/);
    assert.match(text, /latency_seconds_count\{route="commit"\} 3\n/);
  });

  it('nearest-rank p50 / p95 / p99', () => {
    const h = new Registry().histogram('x', 'x');
    for (let i = 1; i <= 100; i++) h.observe({}, i);
    assert.deepEqual(h.summary(), { count: 100, p50: 50, p95: 95, p99: 99 });
    assert.equal(percentile([], 99), 0);
  });

  it('rejects bad names, negative increments and a name reused with another type', () => {
    const r = new Registry();
    assert.throws(() => r.counter('bad-name', 'x'), TypeError);
    assert.throws(() => r.counter('c', 'c').inc({}, -1), RangeError);
    assert.throws(() => r.gauge('c', 'c'), TypeError);
  });
});

describe('structured logs', () => {
  it('one JSON line per event, with the request id', () => {
    const lines = [];
    const log = createLogger({ sink: (l) => lines.push(l), clock: new ManualClock(Date.UTC(2026, 0, 1)), base: { service: 'file-storage' } });
    log.child({ requestId: 'req-1' }).info('upload committed', { uploadId: 'up1' });
    assert.deepEqual(JSON.parse(lines[0]), { ts: '2026-01-01T00:00:00.000Z', level: 'info', msg: 'upload committed', service: 'file-storage', requestId: 'req-1', uploadId: 'up1' });
  });

  it('keeps a well-formed incoming request id and replaces a hostile one', () => {
    assert.equal(requestIdFrom('lb-7f3a.9', () => 'new'), 'lb-7f3a.9');
    assert.equal(requestIdFrom('bad id\n{"level":"error"}', () => 'new'), 'new');
  });
});

describe('Drive service metrics and logs', () => {
  it('counts uploads, parts, uploaded and de-duplicated bytes, denials, sessions and GC', () => {
    const lines = [];
    const logger = createLogger({ sink: (l) => lines.push(JSON.parse(l)), clock: new ManualClock(0) });
    const { drive } = makeDrive({ logger, gcGraceMs: 0 });
    const ns = drive.ensureUser('ana');
    const parts = pieces(randomBytes(8192, 1));
    uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'a' }, parts);
    uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'b' }, parts);
    const open = drive.startUpload('ana', { ns, parentId: ROOT, name: 'c', blocks: [{ hash: sha256(Buffer.from('z')), size: 1 }] });
    assert.throws(() => drive.putPart('ana', open.uploadId, 0, Buffer.from('y')));
    assert.throws(() => drive.stat('eve', ns, ROOT));
    const text = drive.metrics.render();
    assert.match(text, /drive_uploads_total\{result="created"\} 2\n/);
    assert.match(text, /drive_upload_parts_total\{result="stored"\} 2\n/);
    assert.match(text, /drive_upload_parts_total\{result="bad_hash"\} 1\n/);
    assert.match(text, /drive_upload_bytes_total\{kind="uploaded"\} 8192\n/);
    assert.match(text, /drive_upload_bytes_total\{kind="deduplicated"\} 8192\n/);
    assert.match(text, /drive_permission_denied_total\{action="read"\} 1\n/);
    assert.match(text, /drive_upload_sessions_open 1\n/);
    assert.match(text, /blockstore_blocks 2\n/);
    assert.match(text, /metadata_ops_total\{node="m\d\/p"\} \d+\n/);
    const committed = lines.filter((l) => l.msg === 'upload committed');
    assert.equal(committed.length, 2);
    assert.deepEqual(Object.keys(committed[0]).filter((k) => ['uploadId', 'ns', 'status', 'sentBytes', 'deduplicatedBytes'].includes(k)).sort(),
      ['deduplicatedBytes', 'ns', 'sentBytes', 'status', 'uploadId']);
  });

  it('reports replication lag and degraded reads of the erasure-coded store', () => {
    const blocks = new DurableBlockStore({ scheme: 'ec', clock: new ManualClock(0) });
    const { drive } = makeDrive({ blocks, replication: 'manual' });
    const ns = drive.ensureUser('ana');
    const f = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'a' }, pieces(randomBytes(6000, 2))).result.file;
    assert.match(drive.metrics.render(), /metadata_replication_lag_entries 1\n/);
    blocks.failRack(blocks.racks[0].id);
    blocks.failRack(blocks.racks[1].id);
    blocks.failRack(blocks.racks[2].id);
    assert.equal(drive.readFile('ana', ns, f.id).data.length, 6000);
    const text = drive.metrics.render();
    assert.match(text, /blockstore_degraded_reads_total [1-9]\d*\n/);
    assert.match(text, /blockstore_bytes\{kind="raw"\} \d+/);
  });
});
