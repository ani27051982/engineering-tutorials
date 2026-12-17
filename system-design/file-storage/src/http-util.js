/**
 * Small HTTP helpers shared by the file API (service.js) and the Drive API
 * (drive-http.js): bounded body reading, JSON and byte responses.
 * @module http-util
 *
 * @author Animesh Kumar Dubey
 */

import { StorageError } from './errors.js';

/** Largest JSON body: a version listing 100,000 hashes is about 6.7 MB. */
export const MAX_JSON_BYTES = 8 * 1024 * 1024;

/**
 * Reads a request body with a size limit. The limit is checked while
 * reading, so a huge body is refused before it is buffered.
 * @param {import('node:http').IncomingMessage} req
 * @param {number} limit
 * @returns {Promise<Buffer>}
 */
export async function readBody(req, limit) {
  const declared = Number(req.headers['content-length']);
  if (declared > limit) throw new StorageError(413, `request body larger than ${limit} bytes`);
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > limit) throw new StorageError(413, `request body larger than ${limit} bytes`);
    chunks.push(chunk);
  }
  // The client went away before sending everything (a dropped connection).
  if (req.aborted || (Number.isFinite(declared) && size < declared)) throw Object.assign(new Error('client aborted'), { code: 'ECONNRESET' });
  return Buffer.concat(chunks);
}

/** @param {import('node:http').IncomingMessage} req @returns {Promise<object>} */
export async function readJson(req) {
  if (!(req.headers['content-type'] ?? '').startsWith('application/json')) throw new StorageError(415, 'Content-Type must be application/json');
  let body;
  try {
    body = JSON.parse((await readBody(req, MAX_JSON_BYTES)).toString('utf8'));
  } catch (err) {
    if (err instanceof StorageError || err.code === 'ECONNRESET') throw err;
    throw new StorageError(400, 'body is not valid JSON');
  }
  if (body === null || typeof body !== 'object' || Array.isArray(body)) throw new StorageError(400, 'body must be a JSON object');
  return body;
}

/** @param {import('node:http').IncomingMessage} req @param {number} limit @returns {Promise<Buffer>} */
export async function readBytes(req, limit) {
  if (!(req.headers['content-type'] ?? '').startsWith('application/octet-stream')) throw new StorageError(415, 'Content-Type must be application/octet-stream');
  return readBody(req, limit);
}

/** @param {import('node:http').ServerResponse} res */
export function sendJson(res, status, value, headers = {}) {
  const body = JSON.stringify(value);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Content-Length': Buffer.byteLength(body), ...headers });
  res.end(body);
}

/** @param {import('node:http').ServerResponse} res */
export function sendBytes(res, bytes, headers = {}) {
  res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Length': bytes.length, ...headers });
  res.end(bytes);
}

/**
 * True for the errors a request stream raises when the client disconnects
 * mid-body.
 * @param {unknown} err
 * @returns {boolean}
 */
export function isClientAbort(err) {
  return err?.code === 'ECONNRESET' || err?.code === 'ERR_STREAM_PREMATURE_CLOSE' || err?.message === 'aborted';
}
