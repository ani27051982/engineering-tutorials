/**
 * Named regressions: each test guards against a specific bug that is easy
 * to reintroduce. The test name says which one.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { AbrController, ThroughputEstimator } from '../../src/abr.js';
import { ByteLru, CdnNetwork, Origin } from '../../src/cdn.js';
import { bandwidth, masterPlaylist, mediaPlaylist, parsePlaylist } from '../../src/hls.js';
import { planRenditions } from '../../src/pipeline.js';
import { parseRange } from '../../src/range.js';
import { complexity, segmentTimeline } from '../../src/segmenter.js';
import { makePipeline } from '../../scripts/scenarios.js';

describe('bug regressions', () => {
  it('target_duration_is_rounded_up_not_to_nearest', () => {
    // Math.round(4.4) = 4 < 4.4: players may reject the playlist or
    // mis-schedule reloads. RFC 8216 needs TARGETDURATION >= every EXTINF
    // rounded to the nearest integer, and the ceiling always satisfies it.
    assert.equal(parsePlaylist(mediaPlaylist([{ durationMs: 4400 }, { durationMs: 4000 }])).targetDuration, 5);
  });

  it('master_bandwidth_is_peak_not_average', () => {
    // Advertising the average makes the player choose a rendition whose
    // complex scenes exceed the link and stall.
    const segs = [{ durationMs: 4000, bytes: 100_000 }, { durationMs: 4000, bytes: 300_000 }];
    const v = parsePlaylist(masterPlaylist([{ name: 'a', width: 426, height: 240, codecs: 'x', segments: segs }])).variants[0];
    assert.equal(v.bandwidth, bandwidth(segs).peak);
    assert.ok(v.bandwidth > v.averageBandwidth);
  });

  it('ladder_does_not_upscale_a_low_resolution_source', () => {
    assert.deepEqual(planRenditions({ width: 854, height: 480 }).map((r) => r.height), [240, 360, 480]);
  });

  it('rendition_widths_are_even_for_h264_4_2_0', () => {
    // 1920x1080 scaled to 240 lines is 426.67 wide; truncating to 427
    // (odd) makes the encoder fail or pad.
    for (const [w, h] of [[1920, 1080], [854, 480], [1920, 800], [1000, 750]]) {
      assert.ok(planRenditions({ width: w, height: h }).every((r) => r.width % 2 === 0), `${w}x${h}`);
    }
  });

  it('segment_duration_must_be_a_whole_number_of_gops', () => {
    // 5 s segments with 2 s keyframes start segment 1 mid-GOP: the player
    // cannot decode it on its own or switch renditions there.
    assert.throws(() => segmentTimeline(20_000, 5000, 2000));
  });

  it('scene_complexity_varies_between_neighbouring_segments', () => {
    // With plain FNV-1a every segment of a video got nearly the same size,
    // so peak and average bandwidth were indistinguishable.
    const xs = Array.from({ length: 10 }, (_, i) => complexity('v1', i));
    assert.ok(Math.max(...xs) - Math.min(...xs) > 0.3);
  });

  it('suffix_range_returns_the_last_n_bytes_not_the_first', () => {
    // Reading "bytes=-500" as 0-500 serves the wrong bytes with a 206.
    assert.deepEqual(parseRange('bytes=-500', 2000), { start: 1500, end: 1999 });
  });

  it('suffix_range_longer_than_the_object_returns_the_whole_object', () => {
    // size - n going negative produced Content-Range: bytes -500-999/1000.
    assert.deepEqual(parseRange('bytes=-1500', 1000), { start: 0, end: 999 });
  });

  it('range_end_past_the_object_is_clamped_not_rejected', () => {
    // RFC 9110: a last-pos beyond the end means "to the end"; a 416 here
    // breaks players that ask for fixed-size chunks.
    assert.deepEqual(parseRange('bytes=900-1999', 1000), { start: 900, end: 999 });
  });

  it('range_starting_at_the_size_is_416_not_an_empty_206', () => {
    assert.deepEqual(parseRange('bytes=1000-', 1000), { unsatisfiable: true });
  });

  it('byte_lru_does_not_flush_itself_for_an_object_larger_than_the_cache', () => {
    // Evicting until the new object fits never terminates usefully: the
    // whole cache is emptied and the object still does not fit.
    const c = new ByteLru(100);
    c.set('a', {}, 50);
    c.set('b', {}, 50);
    assert.equal(c.set('big', {}, 150), false);
    assert.equal(c.size, 2);
  });

  it('shield_fetches_each_segment_from_origin_once_for_all_edges', () => {
    const origin = new Origin(() => ({ length: 10 }));
    const cdn = new CdnNetwork({ origin, pops: ['a', 'b', 'c', 'd'], edgeCapacityBytes: 100, shieldCapacityBytes: 100 });
    for (const pop of ['a', 'b', 'c', 'd']) cdn.get('seg', pop);
    assert.equal(origin.requests, 1);
  });

  it('missing_segment_is_not_negatively_cached', () => {
    // Caching the 404 of a segment requested a moment before its encode
    // finished keeps it missing at the edge long after it exists.
    let exists = false;
    const origin = new Origin(() => (exists ? { length: 10 } : null));
    const cdn = new CdnNetwork({ origin, pops: ['a'], edgeCapacityBytes: 100, shieldCapacityBytes: 100 });
    assert.equal(cdn.get('seg', 'a'), null);
    exists = true;
    assert.equal(cdn.get('seg', 'a').servedBy, 'origin');
  });

  it('estimator_first_sample_is_not_averaged_with_zero', () => {
    // Seeding the EWMA with 0 makes the first estimate alpha x sample,
    // pinning the player to the lowest rung for many segments.
    const e = new ThroughputEstimator();
    e.sample(5000);
    assert.equal(e.estimate(), 5000);
  });

  it('abr_does_not_jump_from_lowest_to_highest_in_one_step', () => {
    // One fast sample can be noise; jumping several rungs then dropping
    // back oscillates visibly.
    const estimator = new ThroughputEstimator();
    estimator.sample(100_000);
    const abr = new AbrController({ renditions: [{ name: 'a', bandwidth: 1e5 }, { name: 'b', bandwidth: 1e6 }, { name: 'c', bandwidth: 5e6 }], estimator });
    assert.equal(abr.choose({ bufferMs: 30_000, current: 0 }), 1);
  });

  it('failed_transcode_job_is_retried_without_blocking_other_jobs', () => {
    // Retrying immediately at the head of the queue lets one bad file
    // starve every upload behind it.
    const p = makePipeline({ maxAttempts: 3, fails: ({ videoId, attempt }) => videoId === 'v1' && attempt < 3 });
    p.upload({ title: 'bad', width: 426, height: 240, durationMs: 4000 });
    p.upload({ title: 'good', width: 426, height: 240, durationMs: 4000 });
    const order = [];
    let j;
    while ((j = p.runNext())) order.push(`${j.videoId}#${j.attempt}`);
    assert.deepEqual(order, ['v1#1', 'v2#1', 'v1#2', 'v1#3']);
  });
});
