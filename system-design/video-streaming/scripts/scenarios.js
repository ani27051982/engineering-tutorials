/**
 * Deterministic scenarios behind the regression golden files. The generator
 * (generate-golden.js) writes their output to tests/regression/golden and
 * the regression tests run them again and compare, so both always share
 * one script. Everything is seeded: a manual clock, counter ids and a
 * fixed PRNG.
 * @module scenarios
 *
 * @author Animesh Kumar Dubey
 */

import { simulateSession } from '../src/abr.js';
import { estimate } from '../src/capacity.js';
import { CdnNetwork, Origin } from '../src/cdn.js';
import { ManualClock } from '../src/clock.js';
import { counterIds, mulberry32 } from '../src/errors.js';
import { bandwidth, masterPlaylist, mediaPlaylist } from '../src/hls.js';
import { TranscodePipeline, planRenditions } from '../src/pipeline.js';
import { contentRange, parseRange } from '../src/range.js';
import { encodeSegments, segmentTimeline } from '../src/segmenter.js';
import { scaled } from './scaled-scenarios.js';

/** 2026-03-02 09:00 UTC. */
export const START_MS = Date.UTC(2026, 2, 2, 9);

/**
 * Network rate while each of 30 segments downloads: fast Wi-Fi, a slower
 * cell, a tunnel, then a decent connection again.
 */
export const THROUGHPUT_TRACE = Object.freeze([
  ...Array(8).fill(6000), ...Array(8).fill(1200), ...Array(3).fill(300), ...Array(11).fill(4000),
]);

/** A fresh pipeline on a manual clock with ids v1, v2, ... */
export function makePipeline(options = {}) {
  return new TranscodePipeline({ clock: new ManualClock(START_MS), ids: counterIds('v'), ...options });
}

/** Renditions planned for several source shapes (no upscaling, aspect kept). */
export function ladderScenario() {
  const sources = [[3840, 2160], [1920, 1080], [1280, 720], [1920, 800], [854, 480], [640, 360]];
  return sources.map(([width, height]) => ({
    source: `${width}x${height}`,
    renditions: planRenditions({ width, height }).map((r) => `${r.name} ${r.width}x${r.height} ${r.totalKbps}k`),
  }));
}

/** Keyframe-aligned timelines and simulated segment sizes. */
export function segmentsScenario() {
  const timelines = [[10_000, 4000, 2000], [12_000, 4000, 2000], [9_000, 6000, 2000], [1_000, 4000, 2000]]
    .map(([d, s, g]) => ({ durationMs: d, segmentMs: s, gopMs: g, segments: segmentTimeline(d, s, g).map((x) => x.durationMs) }));
  const [rung] = planRenditions({ width: 1280, height: 720 });
  const sizes = encodeSegments('v1', rung, segmentTimeline(20_000)).map((s) => s.bytes);
  return { timelines, sizes240pBytes: sizes, nominalBytesPer4s: (rung.totalKbps * 4000) / 8 };
}

/** The exact playlists served for a 10-second 720p upload. */
export function playlistsScenario() {
  const p = makePipeline();
  const { id } = p.upload({ title: 'Ten seconds', width: 1280, height: 720, durationMs: 10_000 });
  p.runUntilIdle();
  const renditions = p.renditions(id);
  return {
    master: masterPlaylist(renditions).split('\n'),
    media240p: mediaPlaylist(renditions[0].segments).split('\n'),
    bandwidths: Object.fromEntries(renditions.map((r) => [r.name, bandwidth(r.segments)])),
  };
}

/** Jobs run lowest rung first; 1080p fails twice then works; 720p always fails. */
export function pipelineScenario() {
  const p = makePipeline({ fails: ({ rendition, attempt }) => (rendition === '1080p' && attempt <= 2) || rendition === '720p' });
  const { id } = p.upload({ title: 'Launch keynote', width: 1920, height: 1080, durationMs: 60_000 });
  const log = [];
  let job;
  while ((job = p.runNext())) {
    const s = p.status(id);
    log.push({ job: `${job.rendition} attempt ${job.attempt}`, ok: job.ok, status: s.status, playable: s.playable });
  }
  return { log, final: p.status(id) };
}

/** Renditions with their advertised bandwidth, for the ABR simulation. */
export function abrRenditions() {
  const p = makePipeline();
  const { id } = p.upload({ title: 'Two minutes', width: 1920, height: 1080, durationMs: 120_000 });
  p.runUntilIdle();
  return p.renditions(id).map((r) => ({ name: r.name, bandwidth: bandwidth(r.segments).peak, segments: r.segments }));
}

/** The adaptive player vs always-lowest vs always-highest on one trace. */
export function abrScenario() {
  const renditions = abrRenditions();
  const adaptive = simulateSession({ renditions, throughputKbps: THROUGHPUT_TRACE });
  const fixed = (r) => simulateSession({ renditions: [r], throughputKbps: THROUGHPUT_TRACE }).totals;
  return {
    trace: THROUGHPUT_TRACE,
    bandwidths: Object.fromEntries(renditions.map((r) => [r.name, r.bandwidth])),
    adaptive,
    fixedLowest: fixed(renditions[0]),
    fixedHighest: fixed(renditions.at(-1)),
  };
}

/**
 * 4 edge PoPs serving a skewed catalogue (40 videos x 15 segments of 720p,
 * video drawn as floor(40 * u^3) so low numbers are hot), with and without
 * an origin shield.
 */
export function cdnScenario() {
  const [, , , rung] = planRenditions({ width: 1280, height: 720 });
  const sizes = new Map();
  for (let v = 0; v < 40; v++) {
    for (const s of encodeSegments(`v${v}`, rung, segmentTimeline(60_000))) sizes.set(`v${v}/720p/${s.index}`, s.bytes);
  }
  const pops = ['pop-1', 'pop-2', 'pop-3', 'pop-4'];
  const run = (shieldCapacityBytes) => {
    // Bodies are stand-ins with only a length: the simulation needs sizes, not bytes.
    const origin = new Origin((key) => (sizes.has(key) ? { length: sizes.get(key) } : null));
    const cdn = new CdnNetwork({ origin, pops, edgeCapacityBytes: 150 * 2 ** 20, shieldCapacityBytes });
    const rand = mulberry32(42);
    const servedBy = { edge: 0, shield: 0, origin: 0 };
    for (let i = 0; i < 6000; i++) {
      const video = Math.floor(40 * rand() ** 3);
      const segment = Math.floor(15 * rand());
      servedBy[cdn.get(`v${video}/720p/${segment}`, pops[Math.floor(rand() * pops.length)]).servedBy]++;
    }
    const st = cdn.stats();
    const pct = (x) => Math.round(x * 1000) / 10;
    return {
      shieldMiB: shieldCapacityBytes / 2 ** 20, servedBy, edgeHitRatioPct: pct(st.edgeHitRatio),
      shieldHitRatioPct: st.shield ? pct(st.shield.hitRatio) : null, originRequests: st.origin.requests,
      originGB: Math.round(st.origin.bytesServed / 1e7) / 100,
    };
  };
  return { requests: 6000, pops: pops.length, objects: sizes.size, edgeMiB: 150, withoutShield: run(0), withShield: run(1024 * 2 ** 20) };
}

/** How each Range header is answered for a 1,000-byte object. */
export function rangeScenario() {
  const size = 1000;
  const headers = ['bytes=0-99', 'bytes=900-', 'bytes=-100', 'bytes=950-2000', 'bytes=-5000', 'bytes=1000-', 'bytes=-0',
    'bytes=500-400', 'bytes=0-1,5-9', 'items=0-9', 'bytes=abc', undefined];
  return headers.map((h) => {
    const r = parseRange(h, size);
    const status = r === null ? 200 : r.unsatisfiable ? 416 : 206;
    return { header: h ?? null, status, contentRange: status === 200 ? null : contentRange(r.unsatisfiable ? null : r, size) };
  });
}

/** All golden files: name -> value. */
export async function all() {
  return {
    ladder: ladderScenario(),
    segments: segmentsScenario(),
    playlists: playlistsScenario(),
    pipeline: pipelineScenario(),
    abr: abrScenario(),
    cdn: cdnScenario(),
    range: rangeScenario(),
    capacity: estimate(),
    ...scaled(),
  };
}
