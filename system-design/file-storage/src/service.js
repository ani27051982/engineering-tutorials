/**
 * The HTTP API, on node:http with no framework.
 *
 * Two ways to upload, as real sync services offer:
 *   - the *sync protocol* (desktop clients): send hashes, upload only the
 *     missing blocks, then commit a block list. Unchanged blocks never
 *     cross the network (sync.js is the client).
 *   - *simple upload* (a browser, a script): send the whole file; the
 *     server chunks it the same way. Easy for the client, no delta.
 *
 * Identity: every request except /health, /metrics and what a link opens
 * (/drive/links/...) carries `X-User-Id`. That stands
 * in for authentication; a real service derives the user from a verified
 * token and never trusts a header the client sets.
 *
 *   GET    /health
 *   POST   /blocks/missing                    {hashes} -> {missing}
 *   PUT    /blocks/:hash                      raw bytes -> 201, or 200 if this user sent it before
 *   GET    /blocks/:hash                      raw bytes (only blocks the caller may read)
 *   GET    /files                             files the caller can read
 *   POST   /files                             {name, blocks, size} -> 201
 *   POST   /files/upload?name=                raw bytes (simple upload) -> 201
 *   GET    /files/:id?version=                metadata
 *   GET    /files/:id/content?version=        download (ETag = content hash, 304 on If-None-Match)
 *   GET    /files/:id/versions                version history
 *   POST   /files/:id/versions                {baseVersion, blocks, size} -> 201 saved / 200 unchanged / 409 conflict
 *   PUT    /files/:id/content?baseVersion=    raw bytes (simple upload of a new version), same statuses
 *   GET    /files/:id/shares                  access list
 *   PUT    /files/:id/shares/:user            {role: "viewer"|"editor"} (owner only)
 *   DELETE /files/:id/shares/:user            (owner only)
 * @module service
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { sha256 } from './blockstore.js';
import { split } from './chunking.js';
import { driveRoute, handleDrive, pick } from './drive-http.js';
import { StorageError } from './errors.js';
import { USER_ID_PATTERN } from './files.js';
import { isClientAbort, readBytes, readJson, sendBytes, sendJson } from './http-util.js';
import { requestContext, requestIdFrom, silentLogger } from './log.js';
import { PROMETHEUS_CONTENT_TYPE, Registry } from './metrics.js';
import { DEFAULT_CHUNKING } from './sync.js';

export { MAX_JSON_BYTES } from './http-util.js';
/** Largest simple upload; bigger files must use the block protocol. */
export const MAX_UPLOAD_BYTES = 32 * 1024 * 1024;

/**
 * Parses an optional positive integer query parameter, strictly
 * ("", "1.5" and "2abc" are errors, not 0, 1 or 2).
 * @param {URLSearchParams} params
 * @param {string} name
 * @returns {number|undefined}
 */
export function versionParam(params, name) {
  const raw = params.get(name);
  if (raw === null) return undefined;
  if (!/^[1-9]\d{0,8}$/.test(raw)) throw new StorageError(400, `"${name}" must be a positive integer`);
  return Number(raw);
}

function identity(req) {
  const user = req.headers['x-user-id'];
  if (typeof user !== 'string' || !USER_ID_PATTERN.test(user)) throw new StorageError(401, 'missing or invalid X-User-Id');
  return user;
}

/**
 * Simple upload on the server: chunk the bytes exactly as a client would
 * and store every block. Returns what a client would commit.
 * @param {import('./files.js').FileService} files
 * @param {string} user
 * @param {Buffer} data
 * @param {object} [chunking]
 * @returns {{blocks: string[], size: number}}
 */
export function storeContent(files, user, data, chunking = DEFAULT_CHUNKING) {
  const blocks = split(data, chunking).map((piece) => files.putBlock(user, piece, sha256(piece)).hash);
  return { blocks, size: data.length };
}

/** 201 for a new version, 200 for unchanged, 409 when the bytes went to a conflicted copy. */
function sendCommit(res, id, result) {
  if (result.status === 'conflict') return sendJson(res, 409, result, { Location: `/files/${encodeURIComponent(result.conflictedCopy.id)}` });
  const status = result.status === 'saved' ? 201 : 200;
  return sendJson(res, status, result, { Location: `/files/${encodeURIComponent(id)}?version=${result.file.version}` });
}

/**
 * Route name for metrics labels: a fixed set, never the raw path (one time
 * series per file id would overload Prometheus).
 * @param {string[]} parts @param {string} method
 * @returns {string}
 */
export function routeOf(parts, method) {
  if (parts.length === 0) return 'other';
  if (parts[0] === 'health' || parts[0] === 'metrics') return parts[0];
  if (parts[0] === 'drive') return driveRoute(parts.slice(1), method);
  if (parts[0] === 'blocks') return parts[1] === 'missing' ? 'blocks_missing' : method === 'PUT' ? 'block_put' : 'block_get';
  if (parts[0] === 'files') {
    if (parts.length === 1) return method === 'POST' ? 'file_create' : 'file_list';
    if (parts[1] === 'upload') return 'file_upload';
    if (parts.length === 2) return 'file_meta';
    return pick({ content: 'file_content', versions: 'file_versions', shares: 'file_shares' }, parts[2], 'file_other');
  }
  return 'other';
}

/**
 * Builds the request handler: the basic file API (/files, /blocks) and, when
 * a DriveService is given, the Drive API under /drive. Every request gets an
 * X-Request-Id (the caller's if well formed), is counted and timed in
 * `metrics` and writes one JSON log line.
 * @param {import('./files.js').FileService} files
 * @param {{chunking?: object, drive?: import('./drive.js').DriveService, metrics?: Registry, logger?: object}} [options]
 * @returns {(req: http.IncomingMessage, res: http.ServerResponse) => Promise<void>}
 */
export function createHandler(files, { chunking = DEFAULT_CHUNKING, drive = null, metrics = drive?.metrics ?? new Registry(), logger = silentLogger } = {}) {
  const requests = metrics.counter('http_requests_total', 'HTTP requests by route and status.');
  const duration = metrics.histogram('http_request_duration_seconds', 'HTTP request latency by route.');
  const aborts = metrics.counter('http_client_aborts_total', 'Requests whose client disconnected before sending the whole body.');
  let seq = 0;
  const makeId = () => `req-${process.pid.toString(36)}-${(++seq).toString(36)}`;
  return async (req, res) => {
    const started = performance.now();
    const requestId = requestIdFrom(req.headers['x-request-id'], makeId);
    res.setHeader('X-Request-Id', requestId);
    let route = 'other';
    let aborted = false;
    try {
      await requestContext.run({ requestId }, () => handle(req, res, (r) => (route = r)));
    } catch (err) {
      if (isClientAbort(err)) {
        // Nobody is listening; nothing to answer. The upload session keeps
        // every part that did arrive, and the client resumes.
        aborted = true;
        aborts.inc({ route });
      } else if (err instanceof StorageError) sendJson(res, err.status, { error: err.message });
      else if (err instanceof URIError) sendJson(res, 400, { error: 'malformed path' });
      else {
        if (logger === silentLogger) console.error(err);
        else logger.error('unhandled error', { requestId, error: String(err?.stack ?? err) });
        sendJson(res, 500, { error: 'internal error' });
      }
    } finally {
      const seconds = (performance.now() - started) / 1000;
      const status = aborted ? 499 : res.statusCode;
      requests.inc({ route, status: String(status) });
      duration.observe({ route }, seconds);
      logger.info('request', { requestId, method: req.method, route, status, ms: Math.round(seconds * 1e5) / 100 });
    }
  };

  async function handle(req, res, setRoute) {
    if (!URL.canParse(req.url, 'http://placeholder')) throw new StorageError(400, 'bad request target');
    const url = new URL(req.url, 'http://placeholder');
    const parts = url.pathname.split('/').filter(Boolean).map(decodeURIComponent);
    const method = req.method;
    setRoute(routeOf(parts, method));
    // No block counts here: anybody can ask, and a count that stays the same
    // after an upload says that somebody already stored that block.
    if (url.pathname === '/health' && method === 'GET') return sendJson(res, 200, { status: 'ok' });
    if (url.pathname === '/metrics' && method === 'GET') {
      const body = metrics.render();
      res.writeHead(200, { 'Content-Type': PROMETHEUS_CONTENT_TYPE, 'Content-Length': Buffer.byteLength(body) });
      return res.end(body);
    }
    if (parts[0] === 'drive' && drive) return handleDrive(drive, req, res, url, parts.slice(1), () => identity(req));
    const user = identity(req);

    if (parts[0] === 'blocks') {
      if (parts.length === 2 && parts[1] === 'missing') {
        if (method !== 'POST') throw new StorageError(405, 'use POST');
        const { hashes } = await readJson(req);
        return sendJson(res, 200, { missing: files.missingBlocks(user, hashes) });
      }
      if (parts.length === 2) {
        const hash = parts[1];
        if (method === 'PUT') {
          const result = files.putBlock(user, await readBytes(req, files.maxBlockBytes), hash);
          return sendJson(res, result.created ? 201 : 200, result);
        }
        if (method === 'GET') {
          // Blocks are immutable (the name is the hash of the content), so they cache forever.
          return sendBytes(res, files.readBlock(user, hash), { 'Cache-Control': 'private, max-age=31536000, immutable', ETag: `"${hash}"` });
        }
        throw new StorageError(405, 'use GET or PUT');
      }
    }

    if (parts[0] === 'files') {
      if (parts.length === 1) {
        if (method === 'GET') return sendJson(res, 200, { files: files.list(user) });
        if (method === 'POST') {
          const file = files.create(user, await readJson(req));
          return sendJson(res, 201, file, { Location: `/files/${encodeURIComponent(file.id)}` });
        }
        throw new StorageError(405, 'use GET or POST');
      }
      if (parts.length === 2 && parts[1] === 'upload') {
        if (method !== 'POST') throw new StorageError(405, 'use POST');
        const name = url.searchParams.get('name');
        const content = storeContent(files, user, await readBytes(req, MAX_UPLOAD_BYTES), chunking);
        const file = files.create(user, { name, ...content });
        return sendJson(res, 201, file, { Location: `/files/${encodeURIComponent(file.id)}` });
      }
      const id = parts[1];
      if (parts.length === 2) {
        if (method !== 'GET') throw new StorageError(405, 'use GET');
        return sendJson(res, 200, files.describe(user, id, versionParam(url.searchParams, 'version')));
      }
      if (parts.length === 3 && parts[2] === 'content') {
        if (method === 'GET') {
          const meta = files.describe(user, id, versionParam(url.searchParams, 'version'));
          const etag = `"${meta.contentHash}"`;
          if (req.headers['if-none-match'] === etag) {
            res.writeHead(304, { ETag: etag });
            return res.end();
          }
          return sendBytes(res, files.read(user, id, meta.version), { ETag: etag, 'X-File-Version': String(meta.version) });
        }
        if (method === 'PUT') {
          const baseVersion = versionParam(url.searchParams, 'baseVersion');
          if (baseVersion === undefined) throw new StorageError(400, '"baseVersion" is required');
          // Permission first: a viewer must not get blocks stored for a save that will be refused.
          if (files.describe(user, id).role === 'viewer') throw new StorageError(403, 'viewers cannot save new versions');
          const content = storeContent(files, user, await readBytes(req, MAX_UPLOAD_BYTES), chunking);
          return sendCommit(res, id, files.commit(user, id, { baseVersion, ...content }));
        }
        throw new StorageError(405, 'use GET or PUT');
      }
      if (parts.length === 3 && parts[2] === 'versions') {
        if (method === 'GET') return sendJson(res, 200, { versions: files.versions(user, id) });
        if (method === 'POST') return sendCommit(res, id, files.commit(user, id, await readJson(req)));
        throw new StorageError(405, 'use GET or POST');
      }
      if (parts.length === 3 && parts[2] === 'shares') {
        if (method !== 'GET') throw new StorageError(405, 'use GET');
        return sendJson(res, 200, { access: files.access(user, id) });
      }
      if (parts.length === 4 && parts[2] === 'shares') {
        if (method === 'PUT') return sendJson(res, 200, { access: files.share(user, id, parts[3], (await readJson(req)).role) });
        if (method === 'DELETE') return sendJson(res, 200, { access: files.unshare(user, id, parts[3]) });
        throw new StorageError(405, 'use PUT or DELETE');
      }
    }
    throw new StorageError(404, 'not found');
  }
}

/**
 * Creates (but does not start) an http.Server.
 * @param {import('./files.js').FileService} files
 * @param {{chunking?: object, drive?: object, metrics?: Registry, logger?: object}} [options]
 * @returns {http.Server}
 */
export function createServer(files, options) {
  return http.createServer(createHandler(files, options));
}
