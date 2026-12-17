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
 * Identity: every request except /health carries `X-User-Id`. That stands
 * in for authentication; a real service derives the user from a verified
 * token and never trusts a header the client sets.
 *
 *   GET    /health
 *   POST   /blocks/missing                    {hashes} -> {missing}
 *   PUT    /blocks/:hash                      raw bytes -> 201 new / 200 already stored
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
import { StorageError } from './errors.js';
import { USER_ID_PATTERN } from './files.js';
import { DEFAULT_CHUNKING } from './sync.js';

/** Largest JSON body: a version listing 100,000 hashes is about 6.7 MB. */
export const MAX_JSON_BYTES = 8 * 1024 * 1024;
/** Largest simple upload; bigger files must use the block protocol. */
export const MAX_UPLOAD_BYTES = 32 * 1024 * 1024;

/**
 * Reads a request body with a size limit. The limit is checked while
 * reading, so a huge body is refused before it is buffered.
 * @param {http.IncomingMessage} req
 * @param {number} limit
 * @returns {Promise<Buffer>}
 */
async function readBody(req, limit) {
  const declared = Number(req.headers['content-length']);
  if (declared > limit) throw new StorageError(413, `request body larger than ${limit} bytes`);
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > limit) throw new StorageError(413, `request body larger than ${limit} bytes`);
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}

async function readJson(req) {
  if (!(req.headers['content-type'] ?? '').startsWith('application/json')) throw new StorageError(415, 'Content-Type must be application/json');
  let body;
  try {
    body = JSON.parse((await readBody(req, MAX_JSON_BYTES)).toString('utf8'));
  } catch (err) {
    if (err instanceof StorageError) throw err;
    throw new StorageError(400, 'body is not valid JSON');
  }
  if (body === null || typeof body !== 'object' || Array.isArray(body)) throw new StorageError(400, 'body must be a JSON object');
  return body;
}

async function readBytes(req, limit) {
  if (!(req.headers['content-type'] ?? '').startsWith('application/octet-stream')) throw new StorageError(415, 'Content-Type must be application/octet-stream');
  return readBody(req, limit);
}

function sendJson(res, status, value, headers = {}) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body), ...headers });
  res.end(body);
}

function sendBytes(res, bytes, headers = {}) {
  res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Length': bytes.length, ...headers });
  res.end(bytes);
}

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
 * Builds the request handler.
 * @param {import('./files.js').FileService} files
 * @param {{chunking?: object}} [options] chunking used for simple uploads
 * @returns {(req: http.IncomingMessage, res: http.ServerResponse) => Promise<void>}
 */
export function createHandler(files, { chunking = DEFAULT_CHUNKING } = {}) {
  return async (req, res) => {
    try {
      const url = new URL(req.url, 'http://placeholder');
      const parts = url.pathname.split('/').filter(Boolean).map(decodeURIComponent);
      const method = req.method;
      if (url.pathname === '/health' && method === 'GET') return sendJson(res, 200, { status: 'ok', ...files.blocks.stats() });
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
    } catch (err) {
      if (err instanceof StorageError) return sendJson(res, err.status, { error: err.message });
      if (err instanceof URIError) return sendJson(res, 400, { error: 'malformed path' });
      console.error(err);
      return sendJson(res, 500, { error: 'internal error' });
    }
  };
}

/**
 * Creates (but does not start) an http.Server.
 * @param {import('./files.js').FileService} files
 * @param {{chunking?: object}} [options]
 * @returns {http.Server}
 */
export function createServer(files, options) {
  return http.createServer(createHandler(files, options));
}
