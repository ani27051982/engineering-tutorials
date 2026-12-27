/**
 * A desktop sync client for the Drive service.
 *
 * - Sync: it keeps a cursor and a local view of every namespace it is a
 *   member of. `sync()` pulls journal entries after each cursor (passing
 *   its last write as `minSeq`, so a follower that has not seen its own
 *   change is never used), applies them, and downloads only the blocks it
 *   does not hold, checking each one's SHA-256.
 * - Notifications: `waitAndSync()` holds a long poll with all cursors and
 *   pulls only the namespaces that changed.
 * - Uploads: content-defined chunking, then a resumable upload session. If
 *   a part fails (dropped connection, 5xx), it waits with exponential
 *   backoff and full jitter, asks the server which parts arrived, and goes
 *   on from there. A commit whose answer was lost is retried safely.
 *   When the server refuses an upload (a taken name, a revoked role), the
 *   client aborts it, so that it does not hold its quota until it expires,
 *   and throws the error.
 * - Offline: while offline, saves are queued with the version they were
 *   based on; when the client comes back, they are replayed. A file that
 *   changed on the server meanwhile gets a conflicted copy, never a silent
 *   overwrite.
 *
 * The transport is in-process (LocalDriveTransport) or HTTP
 * (HttpDriveTransport); the client logic is the same.
 * @module drive-client
 *
 * @author Animesh Kumar Dubey
 */

import { sha256 } from './blockstore.js';
import { split } from './chunking.js';
import { StorageError } from './errors.js';
import { DEFAULT_CHUNKING } from './sync.js';

/** Calls a DriveService in the same process. */
export class LocalDriveTransport {
  /** @param {import('./drive.js').DriveService} drive @param {string} user */
  constructor(drive, user) {
    this.drive = drive;
    this.user = user;
  }

  async namespaces() {
    return this.drive.namespacesOf(this.user);
  }

  async snapshot(ns) {
    return this.drive.snapshot(this.user, ns);
  }

  async journal(cursor, { minSeq } = {}) {
    return this.drive.journal(this.user, cursor, { minSeq });
  }

  async notify(cursors, timeoutMs) {
    return this.drive.waitForChanges(this.user, cursors, timeoutMs);
  }

  async mkdir(ns, parentId, name, options) {
    return this.drive.mkdir(this.user, ns, parentId, name, options);
  }

  async startUpload(input) {
    return this.drive.startUpload(this.user, input);
  }

  async putPart(id, index, bytes) {
    return this.drive.putPart(this.user, id, index, bytes);
  }

  async uploadStatus(id) {
    return this.drive.uploadStatus(this.user, id);
  }

  async commitUpload(id) {
    return this.drive.commitUpload(this.user, id);
  }

  async abortUpload(id) {
    this.drive.abortUpload(this.user, id);
  }

  async readBlock(ns, fileId, hash) {
    return this.drive.readBlock(this.user, ns, fileId, hash);
  }
}

/** Calls the HTTP API (drive-http.js) with fetch. */
export class HttpDriveTransport {
  /** @param {string} baseUrl @param {string} user @param {string} [device] */
  constructor(baseUrl, user, device = user) {
    Object.assign(this, { baseUrl, user, device });
  }

  async #call(method, path, { json, bytes, ok = [] } = {}) {
    const headers = { 'x-user-id': this.user, 'x-device-id': this.device };
    let body;
    if (json !== undefined) {
      headers['content-type'] = 'application/json';
      body = JSON.stringify(json);
    } else if (bytes !== undefined) {
      headers['content-type'] = 'application/octet-stream';
      body = bytes;
    }
    const res = await fetch(`${this.baseUrl}${path}`, { method, headers, body });
    if (res.ok || ok.includes(res.status)) return res;
    const { error } = await res.json().catch(() => ({ error: res.statusText }));
    throw new StorageError(res.status, error);
  }

  async namespaces() {
    return (await (await this.#call('GET', '/drive/namespaces')).json()).namespaces;
  }

  async snapshot(ns) {
    return (await this.#call('GET', `/drive/ns/${ns}/snapshot`)).json();
  }

  async journal(cursor, { minSeq } = {}) {
    const q = new URLSearchParams({ cursor, ...(minSeq ? { minSeq: String(minSeq) } : {}) });
    return (await this.#call('GET', `/drive/journal?${q}`)).json();
  }

  async notify(cursors, timeoutMs) {
    const q = new URLSearchParams(cursors.map((c) => ['cursor', c]));
    q.set('timeoutMs', String(timeoutMs));
    return (await this.#call('GET', `/drive/notify?${q}`)).json();
  }

  async mkdir(ns, parentId, name, options = {}) {
    return (await this.#call('POST', `/drive/ns/${ns}/folders`, { json: { parentId, name, ...options } })).json();
  }

  async startUpload(input) {
    return (await this.#call('POST', '/drive/uploads', { json: input })).json();
  }

  async putPart(id, index, bytes) {
    return (await this.#call('PUT', `/drive/uploads/${encodeURIComponent(id)}/parts/${index}`, { bytes })).json();
  }

  async uploadStatus(id) {
    return (await this.#call('GET', `/drive/uploads/${encodeURIComponent(id)}`)).json();
  }

  async commitUpload(id) {
    // Two different answers come as 409. With a conflicted copy the bytes were
    // kept, so it is a result. A name that is taken means nothing was saved.
    const res = await this.#call('POST', `/drive/uploads/${encodeURIComponent(id)}/commit`, { ok: [409] });
    const body = await res.json();
    if (res.status === 409 && body.status !== 'conflict') throw new StorageError(409, body.error);
    return body;
  }

  async abortUpload(id) {
    await this.#call('DELETE', `/drive/uploads/${encodeURIComponent(id)}`);
  }

  async readBlock(ns, fileId, hash) {
    return Buffer.from(await (await this.#call('GET', `/drive/ns/${ns}/nodes/${fileId}/blocks/${hash}`)).arrayBuffer());
  }
}

/**
 * Wraps a transport and fails chosen part uploads, as a dropped connection
 * would (the bytes never arrive).
 * @param {object} transport
 * @param {(index: number, attempt: number) => boolean} dropPart
 * @returns {object}
 */
export function withDroppedParts(transport, dropPart) {
  const attempts = new Map();
  return new Proxy(transport, {
    get(target, prop) {
      if (prop !== 'putPart') return typeof target[prop] === 'function' ? target[prop].bind(target) : target[prop];
      return async (id, index, bytes) => {
        const key = `${id}#${index}`;
        const n = (attempts.get(key) ?? 0) + 1;
        attempts.set(key, n);
        if (dropPart(index, n)) throw Object.assign(new Error('connection reset'), { code: 'ECONNRESET' });
        return target.putPart(id, index, bytes);
      };
    },
  });
}

/** Errors worth retrying: no answer at all, 5xx, 408, 429. */
export function retryable(err) {
  if (!(err instanceof StorageError)) return true;
  return err.status >= 500 || err.status === 408 || err.status === 429;
}

/** One device's Drive sync client. */
export class DriveClient {
  /** @type {Map<string, {seq: number, lastWrite: number, nodes: Map<string, object>}>} */
  #views = new Map();
  /** @type {Map<string, Buffer>} */
  #local = new Map();
  #offline = false;
  /** @type {Function[]} */
  #queue = [];

  /**
   * @param {object} options
   * @param {object} options.transport
   * @param {object} [options.chunking]
   * @param {(ms: number) => Promise<void>} [options.sleep] injected, so tests do not wait
   * @param {() => number} [options.rand] for jitter
   * @param {number} [options.maxRetries=8]
   * @param {number} [options.baseBackoffMs=100]
   * @param {number} [options.maxBackoffMs=10000]
   */
  constructor({ transport, chunking = DEFAULT_CHUNKING, sleep = (ms) => new Promise((r) => setTimeout(r, ms)), rand = Math.random, maxRetries = 8, baseBackoffMs = 100, maxBackoffMs = 10_000 }) {
    Object.assign(this, { transport, chunking, sleep, rand, maxRetries, baseBackoffMs, maxBackoffMs });
    this.stats = { sentBytes: 0, deduplicatedBytes: 0, retries: 0, resumes: 0, downloadedBytes: 0, entriesApplied: 0 };
  }

  /** Full jitter: a random wait in [0, min(cap, base * 2^attempt)). */
  backoff(attempt) {
    return Math.floor(this.rand() * Math.min(this.maxBackoffMs, this.baseBackoffMs * 2 ** attempt));
  }

  /** Lists the namespaces and takes a snapshot of each (first sync). */
  async start() {
    for (const { id } of await this.transport.namespaces()) await this.#resync(id);
    return [...this.#views.keys()];
  }

  async #resync(ns) {
    const snap = await this.transport.snapshot(ns);
    this.#views.set(ns, { seq: Number(snap.cursor.split(':')[1]), lastWrite: 0, nodes: new Map(snap.nodes.map((n) => [n.id, n])) });
    for (const n of snap.nodes) if (n.type === 'file') await this.#download(ns, n);
  }

  /** @returns {string[]} one cursor per namespace */
  cursors() {
    return [...this.#views].map(([ns, v]) => `${ns}:${v.seq}`);
  }

  /** @param {string} ns @param {string} id @returns {object|undefined} the local view of a node */
  node(ns, id) {
    return this.#views.get(ns)?.nodes.get(id);
  }

  /** @param {string} ns @returns {object[]} every node this device knows in a namespace */
  nodes(ns) {
    return [...(this.#views.get(ns)?.nodes.values() ?? [])];
  }

  /** @param {string} ns @param {string} id @returns {Buffer} the local copy of a file */
  content(ns, id) {
    return Buffer.concat(this.node(ns, id).blocks.map((h) => this.#local.get(h)));
  }

  async #download(ns, node) {
    for (const hash of new Set(node.blocks)) {
      if (this.#local.has(hash)) continue;
      const bytes = await this.transport.readBlock(ns, node.id, hash);
      if (sha256(bytes) !== hash) throw new Error(`block ${hash} failed verification`);
      this.#local.set(hash, Buffer.from(bytes));
      this.stats.downloadedBytes += bytes.length;
    }
  }

  /**
   * Pulls every namespace's journal (or the given ones) up to date.
   * @param {string[]} [only]
   * @returns {Promise<number>} entries applied
   */
  async sync(only) {
    let applied = 0;
    for (const [ns, view] of this.#views) {
      if (only && !only.includes(ns)) continue;
      for (;;) {
        let page;
        try {
          page = await this.transport.journal(`${ns}:${view.seq}`, { minSeq: view.lastWrite });
        } catch (err) {
          if (err.status !== 410) throw err;
          await this.#resync(ns); // cursor too old: start again from a listing
          break;
        }
        for (const e of page.entries) {
          if (e.op === 'delete') view.nodes.delete(e.node.id);
          else view.nodes.set(e.node.id, e.node);
          if (e.node.type === 'file' && !e.node.trashed && e.op !== 'delete') await this.#download(ns, e.node);
          applied++;
        }
        view.seq = Number(page.cursor.split(':')[1]);
        if (!page.hasMore) break;
      }
    }
    this.stats.entriesApplied += applied;
    return applied;
  }

  /**
   * Long-polls, then pulls the namespaces that changed.
   * @param {number} timeoutMs
   * @returns {Promise<{changed: string[], applied: number}>}
   */
  async waitAndSync(timeoutMs) {
    const { changed } = await this.transport.notify(this.cursors(), timeoutMs);
    return { changed, applied: changed.length ? await this.sync(changed) : 0 };
  }

  /** Runs a call, retrying transient failures with jittered backoff. */
  async #retry(fn) {
    for (let attempt = 1; ; attempt++) {
      try {
        return await fn();
      } catch (err) {
        if (!retryable(err) || attempt > this.maxRetries) throw err;
        this.stats.retries++;
        await this.sleep(this.backoff(attempt));
      }
    }
  }

  async #uploadSession(input, data) {
    const pieces = split(data, this.chunking);
    const blocks = pieces.map((p) => ({ hash: sha256(p), size: p.length }));
    let status = await this.#retry(() => this.transport.startUpload({ ...input, blocks }));
    this.stats.deduplicatedBytes += status.deduplicatedBytes;
    let result;
    try {
      result = await this.#sendAndCommit(status, pieces);
    } catch (err) {
      // Nothing was saved. Give the reserved quota back now, not when the
      // session expires. If that fails too, expiry still does it.
      await this.transport.abortUpload(status.uploadId).catch(() => {});
      throw err;
    }
    const view = this.#views.get(input.ns);
    if (view) view.lastWrite = Math.max(view.lastWrite, result.seq);
    pieces.forEach((p, i) => this.#local.set(blocks[i].hash, Buffer.from(p)));
    return result;
  }

  /** Sends the missing parts, resuming after drops, and commits. */
  async #sendAndCommit(status, pieces) {
    for (let round = 0; status.missing.length > 0; round++) {
      if (round > this.maxRetries) throw new Error('upload did not complete');
      for (const index of status.missing) {
        try {
          await this.transport.putPart(status.uploadId, index, pieces[index]);
          this.stats.sentBytes += pieces[index].length;
        } catch (err) {
          if (!retryable(err)) throw err;
          // Dropped: wait, then ask the server what it has and resume.
          this.stats.retries++;
          this.stats.resumes++;
          await this.sleep(this.backoff(round + 1));
          break;
        }
      }
      status = await this.#retry(() => this.transport.uploadStatus(status.uploadId));
    }
    return this.#retry(() => this.transport.commitUpload(status.uploadId));
  }

  /**
   * Uploads a new file (queued while offline).
   * @param {string} ns @param {string} parentId @param {string} name @param {Uint8Array} data
   * @param {{onConflict?: 'fail'|'rename'}} [options] sync clients rename on a name clash
   */
  async upload(ns, parentId, name, data, { onConflict = 'rename' } = {}) {
    const run = () => this.#uploadSession({ ns, parentId, name, onConflict }, data);
    if (this.#offline) return this.#enqueue(run);
    return run();
  }

  /**
   * Saves new content of a file this device knows, based on the version in
   * its local view (captured now, also when offline).
   * @param {string} ns @param {string} fileId @param {Uint8Array} data
   */
  async save(ns, fileId, data) {
    const base = this.node(ns, fileId);
    if (!base) throw new Error(`file ${fileId} is not synced on this device`);
    const baseVersion = base.version;
    const run = () => this.#uploadSession({ ns, fileId, baseVersion }, data);
    if (this.#offline) return this.#enqueue(run);
    return run();
  }

  #enqueue(run) {
    this.#queue.push(run);
    return { status: 'queued', pending: this.#queue.length };
  }

  /** Edits from now on are queued. */
  goOffline() {
    this.#offline = true;
  }

  /**
   * Replays queued edits in order, then syncs. An edit the server refuses
   * does not stop the ones after it: its result is `{status: 'refused'}`
   * with the error. When the server cannot be reached, the edit stays first
   * in the queue and the client stays offline.
   * @returns {Promise<object[]>} one result per queued edit
   */
  async goOnline() {
    this.#offline = false;
    const results = [];
    while (this.#queue.length > 0) {
      try {
        results.push(await this.#queue[0]());
      } catch (err) {
        if (retryable(err)) {
          this.#offline = true;
          throw err;
        }
        results.push({ status: 'refused', error: err.message, code: err.status });
      }
      this.#queue.shift();
    }
    await this.sync();
    return results;
  }
}
