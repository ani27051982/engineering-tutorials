/**
 * Example 2: HLS master and media playlists (RFC 8216).
 *
 * HLS describes a video with plain-text playlists:
 *
 *   master.m3u8          one line per rendition: BANDWIDTH, RESOLUTION, CODECS, URI
 *   240p/index.m3u8      the media playlist of one rendition: a list of segments
 *
 * The player reads the master playlist once, picks a rendition, then reads
 * that rendition's media playlist and fetches its segments in order,
 * switching to another rendition's playlist at any segment boundary.
 *
 * Two rules from the spec that are easy to get wrong:
 *   - BANDWIDTH is the *peak* bit rate of the rendition (AVERAGE-BANDWIDTH
 *     is the average). Advertising the average makes players pick a rung
 *     the network cannot sustain during complex scenes.
 *   - EXT-X-TARGETDURATION must be >= every segment's EXTINF duration
 *     rounded to the nearest integer, so the safe value is the ceiling of
 *     the longest segment.
 * @module hls
 *
 * @author Animesh Kumar Dubey
 */

import { VideoError } from './errors.js';

/**
 * Peak and average bit rate of a rendition's segments, in bits per second.
 * @param {{durationMs: number, bytes: number}[]} segments
 * @returns {{peak: number, average: number}}
 */
export function bandwidth(segments) {
  if (segments.length === 0) return { peak: 0, average: 0 };
  let peak = 0;
  let bytes = 0;
  let ms = 0;
  for (const s of segments) {
    peak = Math.max(peak, Math.ceil((s.bytes * 8 * 1000) / s.durationMs));
    bytes += s.bytes;
    ms += s.durationMs;
  }
  return { peak, average: Math.ceil((bytes * 8 * 1000) / ms) };
}

/** The URI of segment `index` inside a rendition's folder. */
export const segmentUri = (index) => `segment-${index}.ts`;

/**
 * The master playlist: one EXT-X-STREAM-INF per rendition, lowest
 * bandwidth first (some players start with the first entry).
 * @param {{name: string, width: number, height: number, codecs: string, segments: object[]}[]} renditions
 * @returns {string}
 * @throws {VideoError} 404 if there is no rendition yet
 */
export function masterPlaylist(renditions) {
  if (renditions.length === 0) throw new VideoError(404, 'no rendition is ready yet');
  const rows = renditions
    .map((r) => ({ r, bw: bandwidth(r.segments) }))
    .sort((a, b) => a.bw.peak - b.bw.peak);
  const lines = ['#EXTM3U', '#EXT-X-VERSION:3', '#EXT-X-INDEPENDENT-SEGMENTS'];
  for (const { r, bw } of rows) {
    lines.push(`#EXT-X-STREAM-INF:BANDWIDTH=${bw.peak},AVERAGE-BANDWIDTH=${bw.average},RESOLUTION=${r.width}x${r.height},CODECS="${r.codecs}"`);
    lines.push(`${r.name}/index.m3u8`);
  }
  return `${lines.join('\n')}\n`;
}

/**
 * A VOD media playlist for one rendition.
 * @param {{durationMs: number}[]} segments
 * @returns {string}
 */
export function mediaPlaylist(segments) {
  const longestMs = Math.max(...segments.map((s) => s.durationMs));
  const lines = [
    '#EXTM3U',
    '#EXT-X-VERSION:3',
    `#EXT-X-TARGETDURATION:${Math.ceil(longestMs / 1000)}`,
    '#EXT-X-MEDIA-SEQUENCE:0',
    '#EXT-X-PLAYLIST-TYPE:VOD',
  ];
  segments.forEach((s, i) => {
    lines.push(`#EXTINF:${(s.durationMs / 1000).toFixed(3)},`, segmentUri(i));
  });
  // ENDLIST marks a finished (VOD) playlist: the player stops re-fetching it.
  lines.push('#EXT-X-ENDLIST');
  return `${lines.join('\n')}\n`;
}

/** Splits an attribute list, respecting quoted values that contain commas. */
function attributes(list) {
  const out = {};
  for (const m of list.matchAll(/([A-Z0-9-]+)=("[^"]*"|[^,]*)/g)) out[m[1]] = m[2].startsWith('"') ? m[2].slice(1, -1) : m[2];
  return out;
}

/**
 * A small playlist parser, enough for the player simulation and the tests.
 * @param {string} text
 * @returns {{type: 'master', variants: object[]} | {type: 'media', targetDuration: number, mediaSequence: number, endList: boolean, segments: {duration: number, uri: string}[]}}
 * @throws {VideoError} 400 if the text is not a playlist
 */
export function parsePlaylist(text) {
  const lines = text.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  if (lines[0] !== '#EXTM3U') throw new VideoError(400, 'not an M3U8 playlist (missing #EXTM3U)');
  if (lines.some((l) => l.startsWith('#EXT-X-STREAM-INF:'))) {
    const variants = [];
    lines.forEach((l, i) => {
      if (!l.startsWith('#EXT-X-STREAM-INF:')) return;
      const a = attributes(l.slice('#EXT-X-STREAM-INF:'.length));
      const [w, h] = (a.RESOLUTION ?? '0x0').split('x').map(Number);
      variants.push({ bandwidth: Number(a.BANDWIDTH), averageBandwidth: Number(a['AVERAGE-BANDWIDTH']), width: w, height: h, codecs: a.CODECS, uri: lines[i + 1] });
    });
    return { type: 'master', variants };
  }
  const tag = (name) => lines.find((l) => l.startsWith(`${name}:`))?.slice(name.length + 1);
  const segments = [];
  lines.forEach((l, i) => {
    if (l.startsWith('#EXTINF:')) segments.push({ duration: Number(l.slice(8).split(',')[0]), uri: lines[i + 1] });
  });
  return {
    type: 'media', targetDuration: Number(tag('#EXT-X-TARGETDURATION')), mediaSequence: Number(tag('#EXT-X-MEDIA-SEQUENCE') ?? 0),
    endList: lines.includes('#EXT-X-ENDLIST'), segments,
  };
}
