/**
 * Named regressions for the YouTube style parts (uploads, transcode DAG,
 * publishing, view counting, feed, metrics). Each test guards against a
 * specific bug that is easy to reintroduce; the test name says which one.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { after, before, describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { mulberry32 } from '../../src/errors.js';
import { Catalog, FeedService } from '../../src/feed.js';
import { buildApp } from '../../src/index.js';
import { TranscodeScheduler } from '../../src/dag.js';
import { createServer, routeOf } from '../../src/service.js';
import { UploadStore } from '../../src/upload.js';
import { ViewCounter } from '../../src/views.js';
import { START_MS } from '../../scripts/scenarios.js';

const META = { title: 'Clip', width: 1280, height: 720, durationMs: 60_000, channel: 'c', category: 'g' };
const bytes = Buffer.from(Array.from({ length: 2000 }, (_, i) => i % 256));
const scheduler = (options = {}) => {
  const clock = new ManualClock(0);
  return { clock, s: new TranscodeScheduler({ clock, rand: mulberry32(1), ...options }) };
};

describe('scale bug regressions', () => {
  it('retried_last_upload_chunk_creates_one_video_not_two', () => {
    // The client never saw the 201 for its last chunk and sent it again.
    // Creating the video on every "complete" append made two videos.
    const app = buildApp({ clock: new ManualClock(START_MS) });
    const s = app.createUpload({ ...META, sizeBytes: 2000 });
    app.appendUpload(s.id, 0, bytes.subarray(0, 1000));
    const first = app.appendUpload(s.id, 1000, bytes.subarray(1000));
    const retry = app.appendUpload(s.id, 1000, bytes.subarray(1000));
    assert.equal(retry.video.id, first.video.id);
    assert.equal(app.catalog.all().length, 1);
  });

  it('upload_retry_is_matched_by_content_hash_not_offset_alone', () => {
    // Treating any chunk at an already-written offset as a harmless retry
    // would acknowledge different bytes and leave a corrupt file.
    const store = new UploadStore({ clock: new ManualClock(0) });
    const { id } = store.create({ sizeBytes: 2000 });
    store.append(id, 0, bytes.subarray(0, 1000));
    const other = Buffer.from(bytes.subarray(0, 1000)).fill(9, 0, 1);
    assert.throws(() => store.append(id, 0, other), (e) => e.status === 409 && e.offset === 1000);
  });

  it('late_transcode_finished_after_takedown_does_not_republish', () => {
    // A last-writer-wins status column let a slow "finished" overwrite "blocked".
    const app = buildApp({ clock: new ManualClock(START_MS), autoTranscode: false, adminToken: 't' });
    const { id } = app.upload(META);
    app.pipeline.runNext();
    app.takedown(id, 't'); // while still processing: blocked before it ever went live
    app.pipeline.runUntilIdle(); // the transcode finishes afterwards
    assert.equal(app.status(id).publishState, 'blocked');
    assert.equal(app.status(id).playable, false);
  });

  it('takedown_of_a_processing_video_blocks_it_instead_of_409', () => {
    // "takedown" is only legal from ready; using it while processing threw 409
    // and moderation could not stop a video before it went live.
    const app = buildApp({ clock: new ManualClock(START_MS), autoTranscode: false, adminToken: 't' });
    const { id } = app.upload(META);
    assert.equal(app.takedown(id, 't').publishState, 'blocked');
  });

  /** Uploads `body` in one chunk and returns the video it became. */
  const send = (app, body = bytes) => app.appendUpload(app.createUpload({ ...META, sizeBytes: body.length }).id, 0, body).video;
  const moderated = (options = {}) => buildApp({ clock: new ManualClock(START_MS), adminToken: 't', ...options });

  it('taken_down_file_can_be_uploaded_again', () => {
    // A takedown blocked the video but not its fingerprint: the same file came back under a new id.
    const app = moderated();
    const first = send(app);
    assert.equal(first.publishState, 'ready');
    app.takedown(first.id, 't');
    const again = send(app);
    assert.notEqual(again.id, first.id);
    assert.equal(again.publishState, 'blocked', 'the same bytes are blocked on arrival');
    assert.equal(again.playable, false);
    assert.equal(send(app, Buffer.from(bytes).fill(7, 0, 1)).publishState, 'ready', 'another file is not affected');
  });

  it('taken_down_file_slips_in_through_an_upload_that_was_already_open', () => {
    const app = moderated();
    const open = app.createUpload({ ...META, sizeBytes: 2000 });
    app.appendUpload(open.id, 0, bytes.subarray(0, 1000));
    app.takedown(send(app).id, 't');
    assert.equal(app.appendUpload(open.id, 1000, bytes.subarray(1000)).video.publishState, 'blocked');
  });

  it('reinstated_video_stays_blocked_for_new_uploads', () => {
    // The appeal was granted: the video plays again, and its file may be uploaded again.
    const app = moderated();
    const { id } = send(app);
    app.takedown(id, 't');
    const r = app.reinstate(id, 't');
    assert.deepEqual([r.publishState, r.status, r.playable], ['ready', 'ready', true]);
    assert.ok(app.master(id).startsWith('#EXTM3U'));
    assert.equal(send(app).publishState, 'ready');
  });

  it('second_takedown_after_a_reinstatement_is_swallowed_as_a_duplicate', () => {
    // With one step id per video ("takedown:v1") the state machine took the second takedown for a redelivery.
    const app = moderated();
    const { id } = send(app);
    app.takedown(id, 't');
    app.reinstate(id, 't');
    assert.equal(app.takedown(id, 't').publishState, 'blocked');
    assert.equal(send(app).publishState, 'blocked');
    assert.equal(app.reinstate(id, 't').publishState, 'ready');
  });

  it('reinstating_a_video_that_was_never_transcoded_publishes_an_empty_one', () => {
    // Blocked on arrival, its jobs were cancelled: "ready" would be a video without a single rendition.
    const app = moderated();
    app.takedown(send(app).id, 't');
    const { id } = send(app);
    const r = app.reinstate(id, 't');
    assert.deepEqual([r.publishState, r.playable], ['ready', true]);
    assert.ok(r.renditions.every((x) => x.status === 'done' && x.segments > 0));
    // And one taken down half way goes on where it was, instead of being called ready too early.
    const slow = moderated({ autoTranscode: false });
    const v = slow.upload(META);
    slow.pipeline.runNext();
    slow.takedown(v.id, 't');
    assert.equal(slow.reinstate(v.id, 't').publishState, 'processing');
    slow.pipeline.runUntilIdle();
    assert.equal(slow.status(v.id).publishState, 'ready');
  });

  it('stale_worker_completion_after_lease_expiry_is_fenced', () => {
    // A paused worker came back after its lease expired and its "done"
    // overwrote the result of the worker that re-ran the task.
    const { s, clock } = scheduler({ leaseMs: 1000 });
    s.submit({ videoId: 'v1', durationMs: 10_000, renditions: ['240p'] });
    const old = s.claim('w1');
    clock.advance(1000);
    const fresh = s.claim('w2');
    assert.equal(fresh.taskId, old.taskId);
    assert.deepEqual(s.complete(old.taskId, old.token), { accepted: false });
    assert.deepEqual(s.complete(fresh.taskId, fresh.token), { accepted: true });
  });

  it('second_failed_chunk_of_a_dropped_rendition_does_not_release_metadata_early', () => {
    // Each permanently failed chunk "resolved" the rendition's stitch, so two
    // failed chunks counted the rendition twice and metadata ran before 240p was done.
    const { s, clock } = scheduler({ maxAttempts: 1 });
    s.submit({ videoId: 'v1', durationMs: 60_000, renditions: ['240p', '720p'] });
    const split = s.claim('w0');
    clock.advance(split.workMs);
    s.complete(split.taskId, split.token);
    const leased = Array.from({ length: 5 }, (_, i) => s.claim(`w${i + 1}`));
    const names = leased.map((t) => t.taskId.slice(3)).sort();
    assert.deepEqual(names, ['encode/240p/0', 'encode/240p/1', 'encode/720p/0', 'encode/720p/1', 'thumbnail']);
    for (const t of leased.filter((x) => x.rendition === '720p')) s.fail(t.taskId, t.token);
    assert.equal(s.claim('w9'), null, 'metadata must wait for 240p and the thumbnail');
    for (const t of leased.filter((x) => x.rendition !== '720p')) s.complete(t.taskId, t.token);
    const order = [];
    for (let t; (t = s.claim('w9'));) {
      order.push(t.taskId.slice(3));
      s.complete(t.taskId, t.token);
    }
    assert.deepEqual(order, ['stitch/240p', 'metadata']);
    assert.equal(s.video('v1').status, 'ready');
  });

  it('next_deadline_skips_stale_lease_entries', () => {
    // A completed task's old lease stayed in the heap; the simulation jumped
    // the clock to that (past) time and moved time backwards.
    const { s, clock } = scheduler({ leaseMs: 60_000 });
    s.submit({ videoId: 'v1', durationMs: 10_000, renditions: ['240p'] });
    const t = s.claim('w1');
    s.complete(t.taskId, t.token);
    clock.advance(70_000);
    const d = s.nextDeadline();
    assert.ok(d === null || d >= clock.now(), `deadline ${d} is in the past`);
  });

  it('redelivered_view_report_is_not_counted_twice', () => {
    // The queue delivers at least once; without the event id the same play counted twice
    // (dedupe per user does not help when the window has passed).
    const vc = new ViewCounter({ clock: new ManualClock(0), dedupeWindowMs: 1 });
    const ev = { eventId: 'e1', videoId: 'v1', userId: 'u1', watchMs: 40_000, durationMs: 60_000 };
    vc.record(ev);
    assert.equal(vc.record(ev).reason, 'duplicate_event');
    vc.aggregate();
    assert.equal(vc.count('v1').views, 1);
  });

  it('view_fanout_never_shrinks_so_pending_deltas_are_not_stranded', () => {
    // Shrinking the fan-out after a burst left deltas in sub-counters that
    // exactCount and aggregate no longer read.
    const clock = new ManualClock(0);
    const vc = new ViewCounter({ clock, hot: { threshold: 20, windowMs: 1000, fanout: 8 } });
    for (let i = 0; i < 100; i++) vc.record({ eventId: `a${i}`, videoId: 'v1', userId: `u${i}`, watchMs: 40_000, durationMs: 60_000 });
    assert.equal(vc.fanoutOf('v1'), 8);
    clock.advance(60_000); // the burst is over
    vc.record({ eventId: 'late', videoId: 'v1', userId: 'late-user', watchMs: 40_000, durationMs: 60_000 });
    assert.equal(vc.fanoutOf('v1'), 8);
    assert.equal(vc.exactCount('v1').views, 101);
    vc.aggregate();
    assert.equal(vc.count('v1').views, 101);
  });

  it('feed_never_returns_empty_when_every_source_times_out', () => {
    // A feed that waited for every source returned an error or nothing when one was slow.
    const catalog = new Catalog();
    for (let i = 0; i < 5; i++) catalog.add({ videoId: `v${i}`, title: 't', channel: 'c', category: 'g', publishedAt: i });
    const feed = new FeedService({ catalog, clock: new ManualClock(0), views: () => 1, visible: () => true, budgetMs: 50, size: 3, latency: () => 10_000 });
    const r = feed.home('u1');
    assert.equal(r.items.length, 3);
    assert.equal(r.elapsedMs, 50);
  });

  it('metrics_route_label_is_bounded_not_the_raw_path', () => {
    // Using the path as a label made one time series per video and segment.
    assert.equal(routeOf('GET', ['videos', 'v123456', '240p', 'segment-17.ts']), 'segment');
    assert.equal(routeOf('PATCH', ['uploads', 'up99']), 'upload_patch');
    assert.equal(routeOf('GET', ['videos', 'v1', 'whatever']), 'other');
    assert.equal(routeOf('GET', ['wp-admin', 'x', 'y', 'z', 'w']), 'other');
  });
});

describe('scale bug regressions over HTTP', () => {
  let server;
  let base;
  before(async () => {
    server = createServer(buildApp({ clock: new ManualClock(START_MS) }));
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${server.address().port}`;
  });
  after(() => new Promise((resolve) => server.close(resolve)));

  it('upload_offset_header_is_never_cached', async () => {
    // A cached HEAD made a resuming client send chunks from a stale offset.
    const created = await fetch(`${base}/uploads`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ ...META, sizeBytes: 2000 }) });
    const loc = created.headers.get('location');
    for (const method of ['HEAD', 'GET']) {
      const r = await fetch(`${base}${loc}`, { method });
      assert.equal(r.headers.get('cache-control'), 'no-store');
      await r.arrayBuffer();
    }
  });
});
