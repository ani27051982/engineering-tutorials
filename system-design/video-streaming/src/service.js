/**
 * The streaming service: upload, playlists and segments over node:http.
 *
 *   POST /videos                                  {title, width, height, durationMs} -> 202 {id, status, ...}
 *   GET  /videos/:id                              status of the upload and its renditions
 *   GET  /videos/:id/master.m3u8                  HLS master playlist
 *   GET  /videos/:id/:rendition/index.m3u8        HLS media playlist
 *   GET  /videos/:id/:rendition/segment-:n.ts     a segment, through the CDN; honours Range (206 / 416)
 *   HEAD the same segment URL                     headers only
 *   GET  /cdn/stats                               hit ratios per tier, origin requests
 *   GET  /health
 *
 * The viewer's edge PoP is chosen by the `X-Edge-Pop` header (default: the
 * first PoP); in production DNS or anycast routes a viewer to a nearby PoP.
 * @module service
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { CdnNetwork, Origin } from './cdn.js';
import { VideoError } from './errors.js';
import { masterPlaylist, mediaPlaylist } from './hls.js';
import { TranscodePipeline } from './pipeline.js';
import { contentRange, parseRange } from './range.js';
import { segmentBytes } from './segmenter.js';

/** Largest accepted JSON body (upload metadata only). */
export const MAX_BODY_BYTES = 8 * 1024;
/** Default edge PoPs. */
export const DEFAULT_POPS = Object.freeze(['pop-1', 'pop-2']);

/** Pipeline + origin + CDN, independent of HTTP so it can be tested without sockets. */
export class VideoService {
  /**
   * @param {object} [options]
   * @param {TranscodePipeline} [options.pipeline]
   * @param {string[]} [options.pops]
   * @param {number} [options.edgeCapacityBytes=64 MiB] per edge
   * @param {number} [options.shieldCapacityBytes=256 MiB] 0 disables the shield
   * @param {boolean} [options.autoTranscode=true] run the queue right after an upload
   *   (stands in for workers that pick jobs up within seconds)
   */
  constructor({ pipeline = new TranscodePipeline(), pops = DEFAULT_POPS, edgeCapacityBytes = 64 * 2 ** 20, shieldCapacityBytes = 256 * 2 ** 20, autoTranscode = true } = {}) {
    this.pipeline = pipeline;
    this.autoTranscode = autoTranscode;
    // The origin builds segment bytes on demand from the pipeline's
    // metadata; a real origin reads them from object storage.
    this.origin = new Origin((key) => {
      const [id, name, index] = key.split('/');
      const seg = this.pipeline.rendition(id, name)?.segments[Number(index)];
      return seg ? segmentBytes(id, name, seg.index, seg.bytes) : null;
    });
    this.cdn = new CdnNetwork({ origin: this.origin, pops, edgeCapacityBytes, shieldCapacityBytes });
    this.pops = [...pops];
  }

  /**
   * @param {object} input upload metadata
   * @returns {object} the video's status
   */
  upload(input) {
    const { id } = this.pipeline.upload(input);
    if (this.autoTranscode) this.pipeline.runUntilIdle();
    return this.pipeline.status(id);
  }

  /**
   * @param {string} id
   * @returns {object} status
   */
  status(id) {
    return this.pipeline.status(id);
  }

  /**
   * @param {string} id
   * @returns {string} the master playlist
   * @throws {VideoError} 404 if unknown or not playable yet
   */
  master(id) {
    return masterPlaylist(this.pipeline.renditions(id));
  }

  /**
   * @param {string} id
   * @param {string} name rendition
   * @returns {string} the media playlist
   * @throws {VideoError} 404
   */
  media(id, name) {
    const r = this.#rendition(id, name);
    return mediaPlaylist(r.segments);
  }

  #rendition(id, name) {
    this.pipeline.status(id); // 404 for an unknown video
    const r = this.pipeline.rendition(id, name);
    if (!r) throw new VideoError(404, `rendition "${name}" is not available`);
    return r;
  }

  /**
   * A segment through the CDN.
   * @param {string} id
   * @param {string} name
   * @param {number} index
   * @param {string} [pop]
   * @returns {{body: Buffer, servedBy: string}}
   * @throws {VideoError} 404 for a missing segment, 400 for an unknown PoP
   */
  segment(id, name, index, pop = this.pops[0]) {
    this.#rendition(id, name);
    const hit = this.cdn.get(`${id}/${name}/${index}`, pop);
    if (!hit) throw new VideoError(404, 'segment not found');
    return hit;
  }
}

async function readJson(req) {
  const type = req.headers['content-type'] ?? '';
  if (!type.startsWith('application/json')) throw new VideoError(415, 'Content-Type must be application/json');
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > MAX_BODY_BYTES) throw new VideoError(413, 'request body too large');
    chunks.push(chunk);
  }
  let body;
  try {
    body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch {
    throw new VideoError(400, 'body is not valid JSON');
  }
  if (body === null || typeof body !== 'object' || Array.isArray(body)) throw new VideoError(400, 'body must be a JSON object');
  return body;
}

function sendJson(res, status, value) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body) });
  res.end(body);
}

function sendText(res, req, status, type, text, cacheControl) {
  res.writeHead(status, { 'Content-Type': type, 'Content-Length': Buffer.byteLength(text), 'Cache-Control': cacheControl });
  res.end(req.method === 'HEAD' ? undefined : text);
}

/**
 * Writes a segment, whole (200) or partial (206), or 416.
 * @param {http.IncomingMessage} req
 * @param {http.ServerResponse} res
 * @param {{body: Buffer, servedBy: string}} hit
 * @param {string} etag
 */
function sendSegment(req, res, hit, etag) {
  const size = hit.body.length;
  const headers = {
    'Content-Type': 'video/mp2t',
    'Accept-Ranges': 'bytes',
    // Segments never change (a re-encode gets new URLs), so caches may keep them for a year.
    'Cache-Control': 'public, max-age=31536000, immutable',
    ETag: etag,
    'X-Cache': hit.servedBy === 'edge' ? 'HIT' : 'MISS',
    'X-Served-By': hit.servedBy,
  };
  const range = parseRange(req.headers.range, size);
  if (range?.unsatisfiable) {
    res.writeHead(416, { ...headers, 'Content-Range': contentRange(null, size), 'Content-Length': 0 });
    return res.end();
  }
  if (range) {
    const length = range.end - range.start + 1;
    res.writeHead(206, { ...headers, 'Content-Range': contentRange(range, size), 'Content-Length': length });
    return res.end(req.method === 'HEAD' ? undefined : hit.body.subarray(range.start, range.end + 1));
  }
  res.writeHead(200, { ...headers, 'Content-Length': size });
  return res.end(req.method === 'HEAD' ? undefined : hit.body);
}

/**
 * Builds the request handler for a VideoService.
 * @param {VideoService} app
 * @returns {(req: http.IncomingMessage, res: http.ServerResponse) => Promise<void>}
 */
export function createHandler(app) {
  return async (req, res) => {
    try {
      const { pathname } = new URL(req.url, 'http://placeholder');
      const parts = pathname.split('/').filter(Boolean).map(decodeURIComponent);
      const read = req.method === 'GET' || req.method === 'HEAD';
      if (pathname === '/health' && read) return sendJson(res, 200, { status: 'ok', pendingJobs: app.pipeline.pending });
      if (pathname === '/cdn/stats' && read) return sendJson(res, 200, app.cdn.stats());
      if (pathname === '/videos') {
        if (req.method !== 'POST') throw new VideoError(405, 'use POST');
        const status = app.upload(await readJson(req));
        res.setHeader('Location', `/videos/${status.id}`);
        // 202: accepted, the transcode may still be running.
        return sendJson(res, 202, status);
      }
      if (parts[0] === 'videos' && parts.length >= 2) {
        if (!read) throw new VideoError(405, 'use GET or HEAD');
        const id = parts[1];
        if (parts.length === 2) return sendJson(res, 200, app.status(id));
        if (parts.length === 3 && parts[2] === 'master.m3u8') {
          const text = app.master(id);
          const ready = app.status(id).status === 'ready';
          // While renditions are still being added the master changes, so it must not be cached for long.
          return sendText(res, req, 200, 'application/vnd.apple.mpegurl', text, ready ? 'public, max-age=3600' : 'no-cache');
        }
        if (parts.length === 4 && parts[3] === 'index.m3u8') {
          return sendText(res, req, 200, 'application/vnd.apple.mpegurl', app.media(id, parts[2]), 'public, max-age=3600');
        }
        const seg = parts.length === 4 ? /^segment-(\d{1,6})\.ts$/.exec(parts[3]) : null;
        if (seg) {
          const index = Number(seg[1]);
          const pop = req.headers['x-edge-pop'] ?? app.pops[0];
          const hit = app.segment(id, parts[2], index, pop);
          return sendSegment(req, res, hit, `"${id}-${parts[2]}-${index}-${hit.body.length}"`);
        }
      }
      throw new VideoError(404, 'not found');
    } catch (err) {
      if (err instanceof VideoError) return sendJson(res, err.status, { error: err.message });
      if (err instanceof URIError) return sendJson(res, 400, { error: 'malformed path' });
      console.error(err);
      return sendJson(res, 500, { error: 'internal error' });
    }
  };
}

/**
 * Creates (but does not start) an http.Server for the app.
 * @param {VideoService} app
 * @returns {http.Server}
 */
export function createServer(app) {
  return http.createServer(createHandler(app));
}
