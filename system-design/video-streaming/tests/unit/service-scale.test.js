/**
 * Unit tests for the YouTube style parts of the service: resumable upload
 * into the pipeline, publishing state, takedowns and blocked content,
 * view counting (eventual and strong reads), the feed and the metrics.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { VideoError } from '../../src/errors.js';
import { buildApp } from '../../src/index.js';
import { START_MS } from '../../scripts/scenarios.js';

const status = (code) => (err) => err instanceof VideoError && err.status === code;
const META = { title: 'Clip', width: 1280, height: 720, durationMs: 120_000, channel: 'cooking', category: 'food' };
const file = Buffer.from(Array.from({ length: 3000 }, (_, i) => (i * 31) % 251));
const app = (options = {}) => buildApp({ clock: new ManualClock(START_MS), edgeCapacityBytes: 8 * 2 ** 20, adminToken: 'secret', ...options });

function uploadWhole(a, body = file, meta = META) {
  const s = a.createUpload({ ...meta, sizeBytes: body.length });
  a.appendUpload(s.id, 0, body.subarray(0, 1000));
  a.appendUpload(s.id, 1000, body.subarray(1000, 2000));
  return { session: s, last: a.appendUpload(s.id, 2000, body.subarray(2000)) };
}

describe('resumable upload into the pipeline', () => {
  it('the last chunk creates exactly one video, even when it is retried', () => {
    const a = app();
    const { session, last } = uploadWhole(a);
    assert.equal(last.complete, true);
    assert.equal(last.video.status, 'ready');
    assert.equal(last.video.publishState, 'ready');
    const retry = a.appendUpload(session.id, 2000, file.subarray(2000));
    assert.equal(retry.video.id, last.video.id);
    assert.throws(() => a.pipeline.status('v2'), status(404), 'no second video');
    assert.equal(a.uploads.stats.duplicate, 1);
  });

  it('validates metadata when the session is created, not after the bytes arrive', () => {
    const a = app();
    assert.throws(() => a.createUpload({ ...META, sizeBytes: 10, width: 0 }), status(400));
    assert.throws(() => a.createUpload({ ...META, sizeBytes: 10, channel: 'Bad Channel!' }), status(400));
  });

  it('content whose fingerprint was taken down before is blocked on arrival', () => {
    const fingerprint = createHash('sha256').update(file).digest('hex');
    const a = app({ blockedFingerprints: [fingerprint] });
    const { last } = uploadWhole(a);
    assert.equal(last.video.publishState, 'blocked');
    assert.equal(last.video.status, 'blocked');
    assert.equal(last.video.playable, false);
    assert.throws(() => a.master(last.video.id), status(451));
  });
});

describe('publishing and takedowns', () => {
  it('a takedown makes every playback URL answer 451 and hides the video', () => {
    const a = app();
    const { id } = a.upload(META);
    assert.equal(a.status(id).publishState, 'ready');
    assert.throws(() => a.takedown(id, 'wrong'), status(403));
    assert.equal(a.takedown(id, 'secret').status, 'blocked');
    assert.equal(a.takedown(id, 'secret').publishState, 'blocked', 'a second takedown is a no-op');
    for (const f of [() => a.master(id), () => a.media(id, '240p'), () => a.segment(id, '240p', 0)]) assert.throws(f, status(451));
    assert.throws(() => a.recordView(id, { userId: 'u1', watchMs: 60_000 }), status(451));
    assert.ok(!a.feed.popular().includes(id));
  });

  it('a video blocked while processing never goes live when the transcode finishes', () => {
    const a = app({ autoTranscode: false });
    const { id } = a.upload(META);
    assert.equal(a.status(id).publishState, 'processing');
    a.takedown(id, 'secret');
    a.pipeline.runUntilIdle();
    assert.equal(a.status(id).publishState, 'blocked');
    assert.throws(() => a.master(id), status(451));
  });

  it('without an admin token the moderation routes do not exist', () => {
    const a = app({ adminToken: null });
    const { id } = a.upload(META);
    assert.throws(() => a.takedown(id, 'secret'), status(404));
    assert.throws(() => a.reinstate(id, 'secret'), status(404));
  });

  it('a takedown says whether the file is blocked and which live videos hold the same one', () => {
    const a = app();
    const [first, copy] = [uploadWhole(a).last.video, uploadWhole(a).last.video];
    const r = a.takedown(first.id, 'secret');
    assert.deepEqual([r.contentBlocked, r.liveCopies], [true, [copy.id]]);
    assert.equal(a.status(copy.id).publishState, 'ready', 'listed for the moderator, not taken down on its own');
    assert.deepEqual(a.takedown(copy.id, 'secret').liveCopies, []);
    const typed = a.upload(META); // metadata only: there is no file to remember
    assert.equal(a.takedown(typed.id, 'secret').contentBlocked, false);
  });

  it('a reinstatement lifts a block the operator passed in, and does nothing to a video that is live', () => {
    const a = app({ blockedFingerprints: [createHash('sha256').update(file).digest('hex')] });
    const { id } = uploadWhole(a).last.video;
    assert.throws(() => a.reinstate(id, 'wrong'), status(403));
    assert.throws(() => a.reinstate('v99', 'secret'), status(404));
    assert.equal(a.reinstate(id, 'secret').publishState, 'ready');
    const { version } = a.publish.get(id);
    assert.equal(a.reinstate(id, 'secret').publishState, 'ready');
    assert.equal(a.publish.get(id).version, version);
    assert.equal(uploadWhole(a).last.video.publishState, 'ready');
  });

  it('a video whose every rendition failed can be blocked, reinstated and fail again', () => {
    const a = app({ fails: () => true });
    const { id } = a.upload(META);
    assert.equal(a.status(id).publishState, 'failed');
    a.takedown(id, 'secret');
    assert.equal(a.reinstate(id, 'secret').publishState, 'failed');
  });
});

describe('view counting through the service', () => {
  it('counts once per user per window, shows it after aggregation, exact on demand', () => {
    const a = app();
    const { id } = a.upload(META);
    assert.equal(a.recordView(id, { userId: 'u1', watchMs: 60_000, eventId: 'e1' }).reason, 'counted');
    assert.equal(a.recordView(id, { userId: 'u1', watchMs: 60_000, eventId: 'e1' }).reason, 'duplicate_event');
    assert.equal(a.recordView(id, { userId: 'u1', watchMs: 60_000, eventId: 'e2' }).reason, 'repeat');
    assert.equal(a.recordView(id, { userId: 'u2', watchMs: 1000, eventId: 'e3' }).reason, 'too_short');
    a.recordView(id, { userId: 'u3', watchMs: 90_000 });
    assert.equal(a.status(id).views, 0, 'eventual: not aggregated yet');
    assert.equal(a.status(id, { strong: true }).views, 2);
    a.aggregateViews();
    const s = a.status(id);
    assert.deepEqual([s.views, s.viewsConsistency], [2, 'eventual']);
    assert.equal(s.watchTimeMs, 60_000 + 90_000 + 60_000 + 1000, 'watch time counts every report but redeliveries');
  });

  it('rejects bad reports', () => {
    const a = app({ autoTranscode: false });
    const { id } = a.upload(META);
    assert.throws(() => a.recordView(id, { userId: 'u1', watchMs: 10 }), status(409));
    a.pipeline.runUntilIdle();
    assert.throws(() => a.recordView(id, { userId: '', watchMs: 10 }), status(400));
    assert.throws(() => a.recordView(id, { userId: 'u1', watchMs: -1 }), status(400));
    assert.throws(() => a.recordView(id, { userId: 'u1', watchMs: 10, eventId: 'has space' }), status(400));
    assert.throws(() => a.recordView('v404', { userId: 'u1', watchMs: 10 }), status(404));
  });
});

describe('feed and metrics', () => {
  it('the home feed shows ready videos from subscriptions', () => {
    const a = app();
    const one = a.upload(META).id;
    const two = a.upload({ ...META, channel: 'music', category: 'music' }).id;
    a.feed.subscribe('u1', 'cooking');
    const home = a.feed.home('u1');
    assert.deepEqual(home.items.map((i) => `${i.videoId}:${i.reason}`), [`${one}:subscription`, `${two}:popular`]);
  });

  it('exports publish, view and upload counters', () => {
    const a = app();
    uploadWhole(a);
    a.recordView('v1', { userId: 'u1', watchMs: 60_000, eventId: 'e1' });
    a.aggregateViews();
    const text = a.metrics.render();
    assert.match(text, /publish_transitions_total\{to="ready"\} 1/);
    assert.match(text, /video_views_total\{result="counted"\} 1/);
    assert.match(text, /upload_chunks_total\{result="appended"\} 3/);
    assert.match(text, /upload_bytes_total 3000/);
    assert.match(text, /view_counter_pending_views 0/);
  });
});
