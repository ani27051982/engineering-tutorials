/**
 * Unit tests for service.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { estimate } from '../../src/capacity.js';
import { VideoError } from '../../src/errors.js';
import { parsePlaylist } from '../../src/hls.js';
import { segmentBytes } from '../../src/segmenter.js';
import { VideoService } from '../../src/service.js';
import { makePipeline } from '../../scripts/scenarios.js';

const status = (code) => (err) => err instanceof VideoError && err.status === code;
const service = (options = {}) => new VideoService({ pipeline: makePipeline(), edgeCapacityBytes: 10 * 2 ** 20, ...options });
const SMALL = { title: 'Tiny', width: 640, height: 360, durationMs: 6000 };

describe('VideoService', () => {
  it('transcodes on upload and serves playlists for the finished renditions', () => {
    const app = service();
    const s = app.upload(SMALL);
    assert.equal(s.status, 'ready');
    assert.deepEqual(parsePlaylist(app.master(s.id)).variants.map((v) => v.uri), ['240p/index.m3u8', '360p/index.m3u8']);
    assert.equal(parsePlaylist(app.media(s.id, '360p')).segments.length, 2);
  });

  it('is not playable until the first rendition is done', () => {
    const app = service({ autoTranscode: false });
    const { id } = app.upload(SMALL);
    assert.throws(() => app.master(id), status(404));
    app.pipeline.runNext();
    assert.equal(parsePlaylist(app.master(id)).variants.length, 1);
  });

  it('serves segments through the CDN: origin first, then the edge', () => {
    const app = service();
    const { id } = app.upload(SMALL);
    const first = app.segment(id, '240p', 0, 'pop-1');
    assert.equal(first.servedBy, 'origin');
    assert.deepEqual(first.body, segmentBytes(id, '240p', 0, first.body.length));
    assert.equal(app.segment(id, '240p', 0, 'pop-1').servedBy, 'edge');
    assert.equal(app.segment(id, '240p', 0, 'pop-2').servedBy, 'shield');
  });

  it('404s for unknown videos, renditions and segments', () => {
    const app = service();
    const { id } = app.upload(SMALL);
    assert.throws(() => app.segment('v999', '240p', 0), status(404));
    assert.throws(() => app.segment(id, '1080p', 0), status(404));
    assert.throws(() => app.segment(id, '240p', 2), status(404));
    assert.throws(() => app.media(id, '720p'), status(404));
  });
});

describe('capacity estimate', () => {
  it('derives storage, egress and encoder counts from the assumptions', () => {
    const e = estimate();
    assert.equal(e.ladderKbps, 11_040);
    assert.equal(e.storageTBPerDay, 414);
    assert.equal(e.egressPBPerDay, 37.5);
    assert.equal(e.peakEgressTbps, 6.9);
    assert.equal(e.encodeCores, 17_362);
    assert.equal(estimate({ cdnHitRatio: 1 }).peakOriginEgressTbps, 0);
  });
});
