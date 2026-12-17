/**
 * Example 4 (client side): delta sync.
 *
 * A desktop client keeps, for every file it syncs, the version it last saw
 * (`baseVersion`) and that version's block list. When the user saves:
 *
 *   1. split the new bytes into blocks and hash them (local CPU, no network);
 *   2. ask the server which of those hashes it is missing (one small request);
 *   3. upload only the missing blocks;
 *   4. commit the new block list with `baseVersion` (metadata only).
 *
 * Editing one paragraph of a 10 MB document therefore uploads one or two
 * blocks plus a list of hashes, not 10 MB. Downloading works the same way
 * in reverse: `pull` fetches only blocks the device does not hold yet.
 *
 * The client talks to the server through a *transport* with six async
 * methods (below). `LocalTransport` calls a FileService in the same process
 * (unit tests, golden files); `HttpTransport` calls the HTTP API of
 * service.js with fetch. The sync logic is identical for both, which is the point: the protocol is
 * "hashes first, bytes only when needed", whatever carries it.
 *
 * @typedef {object} Transport
 * @property {(hashes: string[]) => Promise<string[]>} missingBlocks
 * @property {(data: Uint8Array, hash: string) => Promise<{hash: string, created: boolean}>} putBlock
 * @property {(hash: string) => Promise<Buffer>} readBlock
 * @property {(input: {name: string, blocks: string[], size: number}) => Promise<object>} create
 * @property {(id: string, input: {baseVersion: number, blocks: string[], size: number}) => Promise<object>} commit
 * @property {(id: string) => Promise<object>} describe
 * @module sync
 *
 * @author Animesh Kumar Dubey
 */

import { sha256 } from './blockstore.js';
import { split } from './chunking.js';

/** Chunking used by the lesson's clients: content-defined, about 10 KiB blocks. */
export const DEFAULT_CHUNKING = Object.freeze({ mode: 'cdc', minSize: 2048, avgSize: 8192, maxSize: 65_536 });

/** Calls a FileService directly, as `user`. */
export class LocalTransport {
  /**
   * @param {import('./files.js').FileService} files
   * @param {string} user
   */
  constructor(files, user) {
    this.files = files;
    this.user = user;
  }

  /** @param {string[]} hashes */
  async missingBlocks(hashes) {
    return this.files.missingBlocks(this.user, hashes);
  }

  /** @param {Uint8Array} data @param {string} hash */
  async putBlock(data, hash) {
    return this.files.putBlock(this.user, data, hash);
  }

  /** @param {string} hash */
  async readBlock(hash) {
    return this.files.readBlock(this.user, hash);
  }

  /** @param {{name: string, blocks: string[], size: number}} input */
  async create(input) {
    return this.files.create(this.user, input);
  }

  /** @param {string} id @param {{baseVersion: number, blocks: string[], size: number}} input */
  async commit(id, input) {
    return this.files.commit(this.user, id, input);
  }

  /** @param {string} id */
  async describe(id) {
    return this.files.describe(this.user, id);
  }
}

/**
 * Calls the HTTP API (service.js) with the built-in fetch.
 *
 * Errors come back as `{error}` JSON with a 4xx status and are rethrown
 * with that status. A 409 from a commit is not an error for the client:
 * its bytes were kept as a conflicted copy, so the body is the result.
 */
export class HttpTransport {
  /**
   * @param {string} baseUrl e.g. http://127.0.0.1:18018
   * @param {string} user sent as X-User-Id (a real client sends a token)
   */
  constructor(baseUrl, user) {
    this.baseUrl = baseUrl;
    this.user = user;
  }

  async #call(method, path, { json, bytes, accept409 = false } = {}) {
    const headers = { 'x-user-id': this.user };
    let body;
    if (json !== undefined) {
      headers['content-type'] = 'application/json';
      body = JSON.stringify(json);
    } else if (bytes !== undefined) {
      headers['content-type'] = 'application/octet-stream';
      body = bytes;
    }
    const res = await fetch(`${this.baseUrl}${path}`, { method, headers, body });
    if (res.ok || (accept409 && res.status === 409)) return res;
    const { error } = await res.json().catch(() => ({ error: res.statusText }));
    throw Object.assign(new Error(error), { status: res.status });
  }

  /** @param {string[]} hashes */
  async missingBlocks(hashes) {
    return (await (await this.#call('POST', '/blocks/missing', { json: { hashes } })).json()).missing;
  }

  /** @param {Uint8Array} data @param {string} hash */
  async putBlock(data, hash) {
    return (await this.#call('PUT', `/blocks/${hash}`, { bytes: data })).json();
  }

  /** @param {string} hash */
  async readBlock(hash) {
    return Buffer.from(await (await this.#call('GET', `/blocks/${hash}`)).arrayBuffer());
  }

  /** @param {{name: string, blocks: string[], size: number}} input */
  async create(input) {
    return (await this.#call('POST', '/files', { json: input })).json();
  }

  /** @param {string} id @param {{baseVersion: number, blocks: string[], size: number}} input */
  async commit(id, input) {
    return (await this.#call('POST', `/files/${encodeURIComponent(id)}/versions`, { json: input, accept409: true })).json();
  }

  /** @param {string} id */
  async describe(id) {
    return (await this.#call('GET', `/files/${encodeURIComponent(id)}`)).json();
  }
}

/**
 * One device's sync client. It remembers the blocks it has seen (its local
 * copy) and, per file, the version its local copy is based on.
 */
export class SyncClient {
  /** @type {Map<string, Buffer>} hash -> bytes the device already holds */
  #local = new Map();
  /** @type {Map<string, {baseVersion: number, blocks: string[]}>} file id -> what this device last synced */
  #state = new Map();

  /**
   * @param {object} options
   * @param {Transport} options.transport
   * @param {object} [options.chunking] options for chunking.split
   */
  constructor({ transport, chunking = DEFAULT_CHUNKING }) {
    this.transport = transport;
    this.chunking = chunking;
  }

  /**
   * The version this device's copy of a file is based on.
   * @param {string} id
   * @returns {number|null}
   */
  baseVersion(id) {
    return this.#state.get(id)?.baseVersion ?? null;
  }

  /**
   * Steps 1-3: chunk, hash, ask, upload what is missing.
   * @param {Uint8Array} data
   * @returns {Promise<{blocks: string[], size: number, stats: object}>}
   */
  async #pushBlocks(data) {
    const pieces = split(data, this.chunking);
    const blocks = pieces.map((p) => sha256(p));
    const missing = new Set(await this.transport.missingBlocks(blocks));
    let uploadedBlocks = 0;
    let uploadedBytes = 0;
    for (let i = 0; i < pieces.length; i++) {
      // A file can contain the same block twice; upload it once.
      if (!missing.delete(blocks[i])) continue;
      await this.transport.putBlock(pieces[i], blocks[i]);
      uploadedBlocks++;
      uploadedBytes += pieces[i].length;
    }
    pieces.forEach((p, i) => this.#local.set(blocks[i], Buffer.from(p)));
    return { blocks, size: data.length, stats: { blocks: blocks.length, uploadedBlocks, uploadedBytes, fileBytes: data.length } };
  }

  /**
   * Uploads a new file.
   * @param {string} name
   * @param {Uint8Array} data
   * @returns {Promise<{file: object, stats: object}>}
   */
  async upload(name, data) {
    const { blocks, size, stats } = await this.#pushBlocks(data);
    const file = await this.transport.create({ name, blocks, size });
    this.#state.set(file.id, { baseVersion: file.version, blocks });
    return { file, stats };
  }

  /**
   * Saves new content of a file this device has synced before.
   *
   * On a conflict the server kept somebody else's newer version and stored
   * these bytes as a conflicted copy. The device's base does not move: it
   * must `pull` the newer version before its next save.
   * @param {string} id
   * @param {Uint8Array} data
   * @returns {Promise<{status: string, file: object, conflictedCopy?: object, stats: object}>}
   * @throws {Error} if the file was never synced on this device
   */
  async save(id, data) {
    const state = this.#state.get(id);
    if (!state) throw new Error(`file ${id} is not synced on this device; pull it first`);
    const { blocks, size, stats } = await this.#pushBlocks(data);
    const result = await this.transport.commit(id, { baseVersion: state.baseVersion, blocks, size });
    if (result.status === 'saved' || result.status === 'unchanged') {
      this.#state.set(id, { baseVersion: result.file.version, blocks });
    }
    if (result.conflictedCopy) this.#state.set(result.conflictedCopy.id, { baseVersion: result.conflictedCopy.version, blocks });
    return { ...result, stats };
  }

  /**
   * Brings the device's copy up to the newest version, downloading only
   * the blocks it does not hold.
   * @param {string} id
   * @returns {Promise<{data: Buffer, version: number, stats: {blocks: number, downloadedBlocks: number, downloadedBytes: number}}>}
   */
  async pull(id) {
    const file = await this.transport.describe(id);
    let downloadedBlocks = 0;
    let downloadedBytes = 0;
    for (const hash of new Set(file.blocks)) {
      if (this.#local.has(hash)) continue;
      const bytes = await this.transport.readBlock(hash);
      // Verify what arrived: a corrupted or tampered block must not enter
      // the local copy (and later be uploaded to other files).
      if (sha256(bytes) !== hash) throw new Error(`block ${hash} failed verification`);
      this.#local.set(hash, Buffer.from(bytes));
      downloadedBlocks++;
      downloadedBytes += bytes.length;
    }
    this.#state.set(id, { baseVersion: file.version, blocks: file.blocks });
    const data = Buffer.concat(file.blocks.map((h) => this.#local.get(h)));
    return { data, version: file.version, stats: { blocks: file.blocks.length, downloadedBlocks, downloadedBytes } };
  }
}
