/**
 * Unit tests for hls.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { VideoError } from '../../src/errors.js';
import { bandwidth, masterPlaylist, mediaPlaylist, parsePlaylist } from '../../src/hls.js';

const rung = (name, height, sizes) => ({
  name, width: Math.round((height * 16) / 9 / 2) * 2, height, codecs: 'avc1.42e01e,mp4a.40.2',
  segments: sizes.map((bytes, index) => ({ index, durationMs: 4000, bytes })),
});

describe('bandwidth', () => {
  it('reports peak and average bits per second', () => {
    assert.deepEqual(bandwidth([{ durationMs: 4000, bytes: 500_000 }, { durationMs: 2000, bytes: 125_000 }]), { peak: 1_000_000, average: 833_334 });
    assert.deepEqual(bandwidth([]), { peak: 0, average: 0 });
  });
});

describe('masterPlaylist', () => {
  it('lists renditions by peak bandwidth with resolution and codecs', () => {
    const text = masterPlaylist([rung('720p', 720, [2_000_000, 1_000_000]), rung('240p', 240, [200_000, 100_000])]);
    const lines = text.trim().split('\n');
    assert.equal(lines[0], '#EXTM3U');
    assert.equal(lines[3], '#EXT-X-STREAM-INF:BANDWIDTH=400000,AVERAGE-BANDWIDTH=300000,RESOLUTION=426x240,CODECS="avc1.42e01e,mp4a.40.2"');
    assert.equal(lines[4], '240p/index.m3u8');
    assert.equal(lines[6], '720p/index.m3u8');
    assert.ok(text.endsWith('\n'));
  });

  it('refuses to describe a video with no rendition', () => {
    assert.throws(() => masterPlaylist([]), (e) => e instanceof VideoError && e.status === 404);
  });
});

describe('mediaPlaylist', () => {
  it('is a valid VOD playlist with a target duration covering every segment', () => {
    const text = mediaPlaylist([{ durationMs: 6000 }, { durationMs: 6000 }, { durationMs: 2500 }]);
    assert.equal(text, ['#EXTM3U', '#EXT-X-VERSION:3', '#EXT-X-TARGETDURATION:6', '#EXT-X-MEDIA-SEQUENCE:0', '#EXT-X-PLAYLIST-TYPE:VOD',
      '#EXTINF:6.000,', 'segment-0.ts', '#EXTINF:6.000,', 'segment-1.ts', '#EXTINF:2.500,', 'segment-2.ts', '#EXT-X-ENDLIST', ''].join('\n'));
  });

  it('rounds the target duration up, never down', () => {
    assert.match(mediaPlaylist([{ durationMs: 4400 }]), /#EXT-X-TARGETDURATION:5\n/);
  });
});

describe('parsePlaylist', () => {
  it('parses what the generators write', () => {
    const master = parsePlaylist(masterPlaylist([rung('360p', 360, [400_000])]));
    assert.deepEqual(master, { type: 'master', variants: [{ bandwidth: 800_000, averageBandwidth: 800_000, width: 640, height: 360, codecs: 'avc1.42e01e,mp4a.40.2', uri: '360p/index.m3u8' }] });
    const media = parsePlaylist(mediaPlaylist([{ durationMs: 4000 }, { durationMs: 1000 }]));
    assert.deepEqual(media, { type: 'media', targetDuration: 4, mediaSequence: 0, endList: true, segments: [{ duration: 4, uri: 'segment-0.ts' }, { duration: 1, uri: 'segment-1.ts' }] });
  });

  it('rejects text without #EXTM3U', () => {
    assert.throws(() => parsePlaylist('hello'), (e) => e instanceof VideoError && e.status === 400);
  });
});
