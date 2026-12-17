/**
 * Unit tests for pipeline.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { VideoError } from '../../src/errors.js';
import { AUDIO_KBPS, LADDER, planRenditions } from '../../src/pipeline.js';
import { makePipeline } from '../../scripts/scenarios.js';

const status = (code) => (err) => err instanceof VideoError && err.status === code;
const upload = (p, extra = {}) => p.upload({ title: 'Clip', width: 1920, height: 1080, durationMs: 10_000, ...extra });

describe('planRenditions', () => {
  it('never upscales and keeps the aspect ratio with even widths', () => {
    assert.deepEqual(planRenditions({ width: 1280, height: 720 }).map((r) => r.name), ['240p', '360p', '480p', '720p']);
    assert.deepEqual(planRenditions({ width: 1920, height: 800 }).map((r) => `${r.width}x${r.height}`), ['576x240', '864x360', '1152x480', '1728x720']);
    assert.ok(planRenditions({ width: 3840, height: 2160 }).every((r) => r.width % 2 === 0));
    assert.equal(planRenditions({ width: 3840, height: 2160 }).length, LADDER.length);
  });

  it('adds the audio track to every rung', () => {
    assert.equal(planRenditions({ width: 640, height: 360 })[0].totalKbps, LADDER[0].videoKbps + AUDIO_KBPS);
  });

  it('rejects sources below the lowest rung and nonsense sizes', () => {
    assert.throws(() => planRenditions({ width: 320, height: 180 }), status(400));
    assert.throws(() => planRenditions({ width: 0, height: 720 }), status(400));
    assert.throws(() => planRenditions({ width: 1280.5, height: 720 }), status(400));
    assert.throws(() => planRenditions({ width: 10_000, height: 720 }), status(400));
  });
});

describe('TranscodePipeline', () => {
  it('queues one job per rung, lowest first, and becomes playable after the first', () => {
    const p = makePipeline();
    const { id, status: s } = upload(p);
    assert.equal(s, 'processing');
    assert.equal(p.pending, 5);
    assert.equal(p.status(id).playable, false);
    assert.deepEqual(p.runNext(), { videoId: id, rendition: '240p', attempt: 1, ok: true });
    assert.equal(p.status(id).playable, true);
    assert.equal(p.status(id).status, 'processing');
    assert.equal(p.runUntilIdle(), 4);
    assert.equal(p.status(id).status, 'ready');
    assert.equal(p.runNext(), null);
  });

  it('retries a failed job at the back of the queue and drops a rung that keeps failing', () => {
    const p = makePipeline({ maxAttempts: 2, fails: ({ rendition }) => rendition === '360p' });
    const { id } = upload(p, { width: 640, height: 360 });
    const jobs = [];
    let j;
    while ((j = p.runNext())) jobs.push(`${j.rendition}#${j.attempt}:${j.ok}`);
    assert.deepEqual(jobs, ['240p#1:true', '360p#1:false', '360p#2:false']);
    const s = p.status(id);
    assert.equal(s.status, 'ready');
    assert.deepEqual(s.renditions.map((r) => r.status), ['done', 'failed']);
    assert.deepEqual(p.renditions(id).map((r) => r.name), ['240p']);
  });

  it('marks a video failed when every rung fails', () => {
    const p = makePipeline({ maxAttempts: 1, fails: () => true });
    const { id } = upload(p, { width: 426, height: 240 });
    p.runUntilIdle();
    assert.equal(p.status(id).status, 'failed');
    assert.equal(p.status(id).playable, false);
  });

  it('produces keyframe-aligned segments for every rendition', () => {
    const p = makePipeline();
    const { id } = upload(p, { durationMs: 9000 });
    p.runUntilIdle();
    for (const r of p.renditions(id)) assert.deepEqual(r.segments.map((s) => s.durationMs), [4000, 4000, 1000]);
    assert.equal(p.rendition(id, '720p').segments.length, 3);
    assert.equal(p.rendition(id, '4k'), null);
  });

  it('validates uploads and unknown ids', () => {
    const p = makePipeline();
    assert.throws(() => p.upload({ title: '', width: 1280, height: 720, durationMs: 1000 }), status(400));
    assert.throws(() => p.upload({ title: 'x', width: 1280, height: 720, durationMs: 0 }), status(400));
    assert.throws(() => p.upload({ title: 'x', width: 1280, height: 720, durationMs: 13 * 3600 * 1000 }), status(400));
    assert.throws(() => p.status('v404'), status(404));
    assert.throws(() => makePipeline({ segmentMs: 3000, gopMs: 2000 }), status(400));
  });
});
