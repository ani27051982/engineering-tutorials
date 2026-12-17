/**
 * Unit tests for resumable uploads (authoritative offsets, idempotent
 * retries, checksums, expiry) and the publishing state machine
 * (idempotent steps, refused late messages, compare-and-set).
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { VideoError } from '../../src/errors.js';
import { PublishStateMachine, TRANSITIONS } from '../../src/publish.js';
import { UploadStore, parseChecksum } from '../../src/upload.js';

const status = (code) => (err) => err instanceof VideoError && err.status === code;
const file = Buffer.from(Array.from({ length: 1000 }, (_, i) => (i * 7) % 256));
const sha = (b) => createHash('sha256').update(b).digest('base64');

describe('UploadStore', () => {
  it('assembles a file from chunks and fingerprints it', () => {
    const store = new UploadStore({ clock: new ManualClock(0) });
    const s = store.create({ sizeBytes: 1000, metadata: { title: 't' } });
    assert.deepEqual(store.head(s.id), { id: 'up1', offset: 0, length: 1000, expiresAt: 86_400_000, complete: false, videoId: null });
    store.append(s.id, 0, file.subarray(0, 300));
    const r = store.append(s.id, 300, file.subarray(300), sha(file.subarray(300)));
    assert.equal(r.complete, true);
    assert.equal(r.fingerprint, createHash('sha256').update(file).digest('hex'));
    assert.deepEqual(r.metadata, { title: 't' });
    store.bind(s.id, 'v9');
    assert.equal(store.head(s.id).videoId, 'v9');
  });

  it('a retried chunk is acknowledged without being appended twice', () => {
    const store = new UploadStore({ clock: new ManualClock(0) });
    const { id } = store.create({ sizeBytes: 1000 });
    store.append(id, 0, file.subarray(0, 500));
    const again = store.append(id, 0, file.subarray(0, 500));
    assert.deepEqual([again.offset, again.duplicate], [500, true]);
    assert.equal(store.stats.bytes, 500);
  });

  it('a chunk at the wrong offset is refused with the real offset (409)', () => {
    const store = new UploadStore({ clock: new ManualClock(0) });
    const { id } = store.create({ sizeBytes: 1000 });
    store.append(id, 0, file.subarray(0, 500));
    assert.throws(() => store.append(id, 700, file.subarray(700)), (e) => e.status === 409 && e.offset === 500, 'a hole');
    assert.throws(() => store.append(id, 0, file.subarray(1, 501)), (e) => e.status === 409 && e.offset === 500, 'different bytes at an old offset');
  });

  it('anomaly: a blind append (no offset check) corrupts the file on a retry', () => {
    // The response to chunk 2 is lost and the client sends it again.
    const parts = [];
    const blindAppend = (chunk) => parts.push(chunk);
    blindAppend(file.subarray(0, 500));
    blindAppend(file.subarray(500));
    blindAppend(file.subarray(500)); // the retry
    assert.equal(Buffer.concat(parts).length, 1500, 'the upload is now 1,500 bytes of a 1,000-byte file');

    const store = new UploadStore({ clock: new ManualClock(0) });
    const { id } = store.create({ sizeBytes: 1000 });
    store.append(id, 0, file.subarray(0, 500));
    const done = store.append(id, 500, file.subarray(500));
    const retry = store.append(id, 500, file.subarray(500));
    assert.equal(retry.duplicate, true);
    assert.equal(retry.fingerprint, done.fingerprint);
  });

  it('checks checksums, sizes and expiry', () => {
    const clock = new ManualClock(0);
    const store = new UploadStore({ clock, maxBytes: 2000, ttlMs: 1000 });
    assert.throws(() => store.create({ sizeBytes: 5000 }), status(413));
    assert.throws(() => store.create({ sizeBytes: 0 }), status(400));
    const { id } = store.create({ sizeBytes: 1000 });
    assert.throws(() => store.append(id, 0, file.subarray(0, 10), sha(Buffer.from('other'))), status(460));
    assert.throws(() => store.append(id, 0, Buffer.concat([file, file])), status(400));
    assert.throws(() => store.append(id, 0, Buffer.alloc(0)), status(400));
    assert.throws(() => store.append('nope', 0, file), status(404));
    clock.advance(1000);
    assert.throws(() => store.head(id), status(410));
    const b = store.create({ sizeBytes: 10 });
    clock.advance(1000);
    assert.equal(store.expire(), 1);
    assert.throws(() => store.head(b.id), status(404));
  });

  it('parses Upload-Checksum headers', () => {
    assert.equal(parseChecksum(undefined), null);
    assert.equal(parseChecksum(`sha256 ${sha(file)}`), sha(file));
    assert.throws(() => parseChecksum('md5 abc'), status(400));
  });
});

describe('PublishStateMachine', () => {
  it('follows the happy path and notifies once per transition', () => {
    const seen = [];
    const m = new PublishStateMachine({ clock: new ManualClock(5), onTransition: (id, from, to) => seen.push(`${from}->${to}`) });
    assert.deepEqual(m.create('v1'), { state: 'uploaded', version: 1, history: [] });
    m.apply('v1', { event: 'transcode_started', stepId: 's1' });
    m.apply('v1', { event: 'transcode_finished', stepId: 's2' });
    m.apply('v1', { event: 'transcode_finished', stepId: 's2' }); // redelivered
    assert.deepEqual(seen, ['uploaded->processing', 'processing->ready']);
    assert.equal(m.get('v1').version, 3);
    assert.equal(m.stats.duplicates, 1);
  });

  it('refuses illegal transitions: a late "finished" cannot undo a takedown', () => {
    const m = new PublishStateMachine();
    m.create('v1');
    m.apply('v1', { event: 'transcode_started', stepId: 'a' });
    m.apply('v1', { event: 'transcode_finished', stepId: 'b' });
    m.apply('v1', { event: 'takedown', stepId: 'c' });
    assert.throws(() => m.apply('v1', { event: 'transcode_finished', stepId: 'late' }), status(409));
    assert.equal(m.get('v1').state, 'blocked');
  });

  it('anomaly: a last-writer-wins status column republishes removed content', () => {
    const column = new Map([['v1', 'processing']]);
    column.set('v1', 'blocked'); // moderator takes it down
    column.set('v1', 'ready'); // a slow transcode worker finishes afterwards
    assert.equal(column.get('v1'), 'ready', 'the removed video is public again');
  });

  it('compare-and-set protects against stale writers', () => {
    const m = new PublishStateMachine();
    m.create('v1');
    assert.throws(() => m.apply('v1', { event: 'transcode_started', stepId: 'a', expectedVersion: 7 }), status(409));
    assert.equal(m.apply('v1', { event: 'transcode_started', stepId: 'a', expectedVersion: 1 }).version, 2);
  });

  it('blocks from uploaded, processing and failed; failed can be retried', () => {
    for (const s of ['uploaded', 'processing', 'failed']) assert.equal(TRANSITIONS[s].policy_blocked, 'blocked');
    const m = new PublishStateMachine();
    m.create('v1');
    m.apply('v1', { event: 'transcode_started', stepId: 'a' });
    m.apply('v1', { event: 'transcode_failed', stepId: 'b' });
    assert.equal(m.apply('v1', { event: 'retry', stepId: 'c' }).state, 'processing');
    assert.throws(() => m.apply('nope', { event: 'retry', stepId: 'x' }), status(404));
    assert.throws(() => m.apply('v1', { event: 'retry' }), TypeError);
  });
});
