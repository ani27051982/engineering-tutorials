/**
 * The Google Drive / Dropbox style service, at scale: namespaces on a
 * sharded metadata service, resumable upload sessions, sharing with
 * inherited permissions and links, quotas, trash and version retention,
 * journals that clients sync from with a cursor, and long-poll change
 * notifications. Every method is synchronous and throws StorageError (with
 * the HTTP status it maps to); drive-http.js puts it on the wire.
 *
 * Resumable uploads (the protocol of Google Drive's and Dropbox's upload
 * sessions):
 *
 *   1. start: the client sends the file's block list (hash and size of each
 *      block, from content-defined chunking) and gets an upload id and the
 *      offset of every block. Blocks the server already holds and the user
 *      may use are marked present at once (de-duplication: they are never
 *      sent). The upload's size is reserved against the owner's quota.
 *   2. put parts: the client sends each missing block. The server checks its
 *      size and SHA-256; a duplicate send is a no-op. If the connection
 *      drops, the client asks for the session's status, learns which parts
 *      arrived, and resumes from the first missing one.
 *   3. commit: only when every block is present. One metadata write creates
 *      the file or a new version (or a conflicted copy), and the journal
 *      entry wakes the other devices. A commit retried after a lost answer
 *      returns the same result.
 *
 * A session holds a reference on every block it received, so the garbage
 * collector cannot take them while the upload is open. A session nobody
 * touches for `uploadTtlMs` expires: its references and its quota
 * reservation are released, and blocks no file uses are collected once
 * they have had no reference for `gcGraceMs`.
 *
 * Permissions are checked on every block read against the file's metadata:
 * a block is only served to someone who can read a file that contains it,
 * so knowing a hash gives nothing, and revoking access works at once.
 * @module drive
 *
 * @author Animesh Kumar Dubey
 */

import { randomBytes as cryptoRandomBytes } from 'node:crypto';
import { BlockStore, HASH_PATTERN, dropOldClaims } from './blockstore.js';
import { systemClock } from './clock.js';
import { StorageError, counterIds } from './errors.js';
import { silentLogger } from './log.js';
import { MetadataCluster } from './metadata.js';
import { Registry } from './metrics.js';
import { ROLE_RANK, ROOT } from './namespace.js';
import { Notifier } from './notify.js';
import { QuotaService } from './quota.js';

/** User ids: letters, digits, '_' and '-', 1 to 32 characters. */
export const USER_PATTERN = /^[A-Za-z0-9_-]{1,32}$/;
/** Namespace ids: "u.<user>" (a user's drive) or "s<n>" (a shared drive). */
export const NAMESPACE_PATTERN = /^(u\.[A-Za-z0-9_-]{1,32}|s\d{1,9})$/;

/** @param {string} user @returns {string} the id of the user's own namespace */
export function userNamespace(user) {
  return `u.${user}`;
}

/**
 * "u.ana:41" -> {ns: "u.ana", seq: 41}.
 * @param {unknown} cursor
 * @returns {{ns: string, seq: number}}
 */
export function parseCursor(cursor) {
  const m = typeof cursor === 'string' ? /^([^:]+):(\d{1,12})$/.exec(cursor) : null;
  if (!m || !NAMESPACE_PATTERN.test(m[1])) throw new StorageError(400, 'cursor must look like "<namespace>:<seq>"');
  return { ns: m[1], seq: Number(m[2]) };
}

/** @param {string} ns @param {number} seq @returns {string} */
export function formatCursor(ns, seq) {
  return `${ns}:${seq}`;
}

function checkUser(user) {
  if (typeof user !== 'string' || !USER_PATTERN.test(user)) throw new StorageError(400, 'invalid user id');
  return user;
}

/** The Drive service. */
export class DriveService {
  /** @type {Map<string, object>} upload id -> session */
  #uploads = new Map();
  /** @type {Map<string, Map<string, number>>} user -> hash of a block they sent -> when they last sent it */
  #sent = new Map();
  /** @type {Map<string, Set<string>>} user -> namespaces they own or are a member of */
  #memberships = new Map();
  /** @type {Map<string, string>} link token -> namespace */
  #links = new Map();

  /**
   * @param {object} [options]
   * @param {{now(): number}} [options.clock]
   * @param {object} [options.blocks] a BlockStore or DurableBlockStore
   * @param {MetadataCluster} [options.cluster]
   * @param {QuotaService} [options.quota]
   * @param {Notifier} [options.notifier]
   * @param {() => string} [options.uploadIds]
   * @param {() => string} [options.linkTokens] unguessable tokens
   * @param {Registry} [options.metrics]
   * @param {object} [options.logger]
   * @param {number} [options.uploadTtlMs=24 h] an idle session expires after this
   * @param {number} [options.gcGraceMs=1 h] an unreferenced block is kept this long
   * @param {number} [options.maxBlockBytes=4 MiB]
   * @param {number} [options.maxBlocks=100000] per file
   * @param {object} [options.retention] {maxVersions, versionMs, trashMs}
   * @param {number} [options.shards] metadata shards when no cluster is given
   */
  constructor({
    clock = systemClock, blocks, cluster, quota = new QuotaService(), notifier, uploadIds = counterIds('up'),
    linkTokens = () => cryptoRandomBytes(16).toString('base64url'), metrics = new Registry(), logger = silentLogger,
    uploadTtlMs = 24 * 3_600_000, gcGraceMs = 3_600_000, maxBlockBytes = 4 * 1024 * 1024, maxBlocks = 100_000,
    retention = {}, shards = 4,
  } = {}) {
    this.blocks = blocks ?? new BlockStore({ clock });
    this.cluster = cluster ?? new MetadataCluster({ shards, clock, blocks: this.blocks });
    this.notifier = notifier ?? new Notifier({ head: (ns) => this.cluster.get(ns).seq, clock });
    Object.assign(this, { clock, quota, uploadIds, linkTokens, metrics, logger, uploadTtlMs, gcGraceMs, maxBlockBytes, maxBlocks, retention });
    this.sharedSeq = 0;
    this.stats = { uploadedBytes: 0, deduplicatedBytes: 0, resumedParts: 0, expired: 0, committed: 0, conflicts: 0 };
    this.m = {
      uploads: metrics.counter('drive_uploads_total', 'Upload sessions by outcome.'),
      parts: metrics.counter('drive_upload_parts_total', 'Upload parts received, by result.'),
      bytes: metrics.counter('drive_upload_bytes_total', 'Upload bytes sent by clients, and bytes not sent thanks to de-duplication.'),
      journal: metrics.counter('drive_journal_entries_read_total', 'Journal entries returned to sync clients.'),
      denied: metrics.counter('drive_permission_denied_total', 'Requests refused for lack of permission, by action.'),
      gc: metrics.counter('drive_gc_blocks_collected_total', 'Blocks removed by garbage collection.'),
      versionsDropped: metrics.counter('drive_retention_versions_dropped_total', 'Old file versions removed by retention.'),
      trashPurged: metrics.counter('drive_retention_trash_purged_total', 'Items deleted for good after their time in the trash.'),
    };
    const sessions = metrics.gauge('drive_upload_sessions_open', 'Upload sessions open now.');
    const waiting = metrics.gauge('drive_notify_waiting', 'Long-poll subscriptions waiting now.');
    const signals = metrics.counter('drive_notify_signals_total', 'Change signals sent to long-polling devices.');
    const nodeOps = metrics.counter('metadata_ops_total', 'Metadata operations served, by node.');
    const fallbacks = metrics.counter('metadata_primary_fallbacks_total', 'Journal reads sent to the primary because no follower had caught up.');
    const quotaRej = metrics.counter('drive_quota_rejections_total', 'Uploads refused because the quota was full.');
    const stored = metrics.gauge('blockstore_bytes', 'Bytes in the block store: logical (unique blocks) and raw (with redundancy).');
    const storedBlocks = metrics.gauge('blockstore_blocks', 'Unique blocks stored.');
    const lag = metrics.gauge('metadata_replication_lag_entries', 'Journal entries the slowest follower is behind, worst namespace.');
    const degraded = metrics.counter('blockstore_degraded_reads_total', 'Block reads that had to decode around a lost or corrupt fragment.');
    const corrupt = metrics.counter('blockstore_corrupt_fragments_total', 'Fragments whose checksum did not match when read.');
    metrics.onCollect(() => {
      sessions.set({}, [...this.#uploads.values()].filter((s) => s.state === 'open').length);
      waiting.set({}, this.notifier.waiting());
      signals.sync({}, this.notifier.signals);
      for (const [node, n] of this.cluster.nodeOps) nodeOps.sync({ node }, n);
      fallbacks.sync({}, this.cluster.primaryFallbacks);
      quotaRej.sync({}, this.quota.rejections);
      const s = this.blocks.stats();
      storedBlocks.set({}, s.blocks);
      stored.set({ kind: 'logical' }, s.storedBytes);
      stored.set({ kind: 'raw' }, s.rawBytes ?? s.storedBytes);
      lag.set({}, Math.max(0, ...this.cluster.namespaceIds().map((ns) => this.cluster.lag(ns))));
      degraded.sync({}, this.blocks.degradedReads ?? 0);
      corrupt.sync({}, this.blocks.corruptFragmentsSeen ?? 0);
    });
  }

  // -- namespaces -------------------------------------------------------------------

  #member(user, ns) {
    let set = this.#memberships.get(user);
    if (!set) this.#memberships.set(user, (set = new Set()));
    set.add(ns);
  }

  /**
   * The user's own namespace, created on first use.
   * @param {string} user
   * @returns {string} namespace id
   */
  ensureUser(user) {
    checkUser(user);
    const ns = userNamespace(user);
    if (!this.cluster.has(ns)) {
      this.cluster.create(ns, { kind: 'user', owner: user, name: 'My Drive' });
      this.#member(user, ns);
    }
    return ns;
  }

  /**
   * Creates a shared drive owned (and paid for) by `user`.
   * @param {string} user @param {string} name
   * @returns {{id: string, name: string}}
   */
  createSharedDrive(user, name) {
    checkUser(user);
    if (typeof name !== 'string' || name.trim() === '' || name.length > 255) throw new StorageError(400, 'name must be 1-255 characters');
    const ns = `s${++this.sharedSeq}`;
    this.cluster.create(ns, { kind: 'shared', owner: user, name });
    this.#member(user, ns);
    return { id: ns, name };
  }

  /**
   * @param {string} user
   * @returns {{id: string, kind: string, name: string, role: string, cursor: string}[]}
   */
  namespacesOf(user) {
    this.ensureUser(user);
    return [...this.#memberships.get(user)].sort().flatMap((ns) => {
      const n = this.cluster.get(ns);
      const role = n.roleOf(user, ROOT);
      return role ? [{ id: ns, kind: n.kind, name: n.name, role, cursor: formatCursor(ns, n.seq) }] : [];
    });
  }

  /**
   * Looks a node up and checks the caller's role.
   * @returns {{n: import('./namespace.js').Namespace, node: object, role: string}}
   */
  #require(user, ns, nodeId, minRole, action, { link, allowTrashed = false } = {}) {
    if (user !== null) checkUser(user);
    if (typeof ns !== 'string' || !NAMESPACE_PATTERN.test(ns) || !this.cluster.has(ns)) throw new StorageError(404, 'not found');
    const n = this.cluster.get(ns);
    const node = n.nodes.get(nodeId);
    const role = node ? n.roleOf(user, nodeId, link) : null;
    // No access looks exactly like "does not exist", so ids cannot be probed.
    if (!role || (!allowTrashed && n.hidden(nodeId))) {
      this.m.denied.inc({ action });
      throw new StorageError(404, 'not found');
    }
    if (ROLE_RANK[role] < ROLE_RANK[minRole]) {
      this.m.denied.inc({ action });
      throw new StorageError(403, `${action} needs the ${minRole} role (you are ${role})`);
    }
    return { n, node, role };
  }

  #published(ns, result) {
    this.notifier.publish(ns, this.cluster.get(ns).seq);
    return result;
  }

  // -- tree ---------------------------------------------------------------------------

  /** Creates a folder. Needs editor on the parent. */
  mkdir(user, ns, parentId, name, { onConflict = 'fail' } = {}) {
    this.#require(user, ns, parentId, 'editor', 'create');
    return this.#published(ns, this.cluster.write(ns, (n) => n.mkdir(parentId, name, { by: user, onConflict })).node);
  }

  /** Lists a folder. Needs viewer on it (directly or inherited). */
  list(user, ns, folderId, { link } = {}) {
    this.#require(user, ns, folderId, 'viewer', 'list', { link });
    return this.cluster.read(ns, (n) => n.children(folderId));
  }

  /**
   * A node's metadata, path and the caller's role. Through a link the path
   * starts at the linked item: the names of the folders above it were never
   * shared.
   */
  stat(user, ns, nodeId, { link } = {}) {
    const { n, node, role } = this.#require(user, ns, nodeId, 'viewer', 'read', { link });
    const out = { ...n.view(node), path: n.path(nodeId), role, namespace: ns };
    if (link === undefined) return out;
    const top = this.resolveLink(link).nodeId;
    return { ...out, path: n.path(nodeId, top), parentId: nodeId === top ? null : out.parentId };
  }

  /** Renames and / or moves. Needs editor on the node and on the new parent. */
  move(user, ns, nodeId, { parentId, name, ifRev } = {}) {
    this.#require(user, ns, nodeId, 'editor', 'move');
    if (parentId !== undefined) this.#require(user, ns, parentId, 'editor', 'move');
    const { node } = this.cluster.write(ns, (n) => n.move(nodeId, { parentId, name, ifRev, by: user }));
    return this.#published(ns, node);
  }

  /** Moves to the trash. Needs editor. */
  trash(user, ns, nodeId) {
    this.#require(user, ns, nodeId, 'editor', 'trash');
    return this.#published(ns, this.cluster.write(ns, (n) => n.trash(nodeId, { by: user })).node);
  }

  /** Restores from the trash. Needs editor. */
  restore(user, ns, nodeId) {
    this.#require(user, ns, nodeId, 'editor', 'restore', { allowTrashed: true });
    return this.#published(ns, this.cluster.write(ns, (n) => n.restore(nodeId, { by: user })).node);
  }

  /** Deletes a trashed item for good and gives its bytes back to the owner's quota. Needs owner. */
  purge(user, ns, nodeId) {
    const { n } = this.#require(user, ns, nodeId, 'owner', 'purge', { allowTrashed: true });
    const r = this.cluster.write(ns, (x) => x.purge(nodeId, { by: user }));
    this.quota.adjust(n.owner, -r.bytesFreed);
    return this.#published(ns, { bytesFreed: r.bytesFreed, nodes: r.nodes });
  }

  /** Adds a comment. Needs commenter. */
  comment(user, ns, nodeId, text, { link } = {}) {
    this.#require(user, ns, nodeId, 'commenter', 'comment', { link });
    return this.#published(ns, this.cluster.write(ns, (n) => n.comment(nodeId, text, { by: user ?? 'anonymous' })));
  }

  /** A node's comments, oldest first. Needs commenter. */
  comments(user, ns, nodeId, { link } = {}) {
    this.#require(user, ns, nodeId, 'commenter', 'comment', { link });
    return this.cluster.read(ns, (n) => n.comments(nodeId));
  }

  /** Version history of a file. Needs viewer. */
  versions(user, ns, fileId, { link } = {}) {
    this.#require(user, ns, fileId, 'viewer', 'read', { link });
    return this.cluster.read(ns, (n) => n.versions(fileId));
  }

  // -- sharing ------------------------------------------------------------------------

  /**
   * Grants a role on a node and its subtree. Editors can share (as in Google
   * Drive's default), but never above their own role. A grant on the root
   * makes the user a member who can sync the namespace.
   */
  share(user, ns, nodeId, target, role) {
    const { role: mine } = this.#require(user, ns, nodeId, 'editor', 'share');
    checkUser(target);
    if (ROLE_RANK[role] > ROLE_RANK[mine]) throw new StorageError(403, `you cannot grant more than ${mine}`);
    this.cluster.write(ns, (n) => n.grant(nodeId, target, role, { by: user }));
    if (nodeId === ROOT) this.#member(target, ns);
    return this.#published(ns, this.cluster.read(ns, (n) => n.grants(nodeId)));
  }

  /** Removes a grant (inherited grants from above stay). */
  unshare(user, ns, nodeId, target) {
    this.#require(user, ns, nodeId, 'editor', 'share');
    this.cluster.write(ns, (n) => n.revoke(nodeId, target, { by: user }));
    if (nodeId === ROOT) this.#memberships.get(target)?.delete(ns);
    return this.#published(ns, this.cluster.read(ns, (n) => n.grants(nodeId)));
  }

  /** Who has access to a node (own and inherited grants). Needs viewer. */
  grants(user, ns, nodeId) {
    this.#require(user, ns, nodeId, 'viewer', 'read');
    return this.cluster.read(ns, (n) => n.grants(nodeId));
  }

  /** Creates a "anyone with the link" grant. Needs editor. */
  createLink(user, ns, nodeId, role = 'viewer') {
    this.#require(user, ns, nodeId, 'editor', 'share');
    const token = this.linkTokens();
    const link = this.cluster.write(ns, (n) => n.createLink(nodeId, role, token, { by: user }));
    this.#links.set(token, ns);
    return this.#published(ns, link);
  }

  /** Turns a link off. Needs editor on the linked node. */
  removeLink(user, token) {
    const { ns, nodeId } = this.resolveLink(token);
    this.#require(user, ns, nodeId, 'editor', 'share');
    this.cluster.write(ns, (n) => n.removeLink(token, { by: user }));
    this.#links.delete(token);
    this.#published(ns, null);
  }

  /**
   * @param {string} token
   * @returns {{ns: string, nodeId: string, role: string}}
   * @throws {StorageError} 404 for unknown or removed links
   */
  resolveLink(token) {
    const ns = typeof token === 'string' ? this.#links.get(token) : undefined;
    const link = ns && this.cluster.get(ns).links.get(token);
    if (!link) throw new StorageError(404, 'not found');
    return { ns, nodeId: link.nodeId, role: link.role };
  }

  // -- sync -----------------------------------------------------------------------------

  /** Journal reads need a role on the namespace root. */
  #requireSync(user, ns) {
    return this.#require(user, ns, ROOT, 'viewer', 'sync');
  }

  /**
   * Journal entries after a cursor.
   * @param {string} user
   * @param {string} cursor "<ns>:<seq>"
   * @param {{limit?: number, minSeq?: number, policy?: 'primary'|'follower'|'any'}} [options]
   *   minSeq: the client's last write in this namespace (read-your-writes)
   * @returns {{entries: object[], cursor: string, hasMore: boolean, servedBy: string}}
   */
  journal(user, cursor, { limit = 500, minSeq, policy = 'follower' } = {}) {
    const { ns, seq } = parseCursor(cursor);
    this.#requireSync(user, ns);
    if (!Number.isInteger(limit) || limit < 1 || limit > 2000) throw new StorageError(400, 'limit must be 1-2000');
    const r = this.cluster.readJournal(ns, seq, { minSeq: Math.max(seq, minSeq ?? 0), policy, limit });
    this.m.journal.inc({}, r.entries.length);
    return { entries: r.entries, cursor: formatCursor(ns, r.seq), hasMore: r.hasMore, servedBy: r.servedBy };
  }

  /** A full listing and the cursor to sync on from (first sync, or after 410). */
  snapshot(user, ns) {
    this.#requireSync(user, ns);
    return this.cluster.read(ns, (n) => ({ nodes: n.snapshot(), cursor: formatCursor(ns, n.seq) }));
  }

  /**
   * Long-poll: waits until a namespace has entries past a cursor.
   * @param {string} user
   * @param {string[]} cursors
   * @param {number} timeoutMs
   * @param {{device?: string, signal?: AbortSignal}} [options] device: which of the
   *   user's devices this is, for coalescing (none given: they count as one)
   * @returns {Promise<{changed: string[], timedOut: boolean}>}
   */
  waitForChanges(user, cursors, timeoutMs, { device, signal } = {}) {
    if (!Array.isArray(cursors) || cursors.length === 0 || cursors.length > 100) throw new StorageError(400, 'give 1-100 cursors');
    const map = new Map();
    for (const c of cursors) {
      const { ns, seq } = parseCursor(c);
      this.#requireSync(user, ns);
      map.set(ns, seq);
    }
    // The user is part of the name, so nobody can hold back somebody else's device.
    return this.notifier.wait(map, timeoutMs, `${user}/${device ?? ''}`, signal);
  }

  // -- uploads --------------------------------------------------------------------------

  #sentBy(user) {
    let mine = this.#sent.get(user);
    if (!mine) this.#sent.set(user, (mine = new Map()));
    return mine;
  }

  /**
   * May the user use this stored block without sending it? Only if they
   * sent it within the grace period, or it is in a namespace they are a member of. Answering
   * for any stored block would tell anybody who knows a hash that some user
   * stores that content, and let them claim it without having the bytes.
   */
  #usable(user, hash) {
    if (!this.blocks.has(hash)) return false;
    if (this.#sent.get(user)?.has(hash)) return true;
    for (const ns of this.#memberships.get(user) ?? []) if (this.cluster.get(ns).blockRefs.has(hash)) return true;
    return false;
  }

  /**
   * Starts an upload session for a new file (parentId + name) or a new
   * version (fileId + baseVersion).
   * @param {string} user
   * @param {{ns: string, parentId?: string, name?: string, fileId?: string, baseVersion?: number,
   *   blocks: {hash: string, size: number}[], onConflict?: 'fail'|'rename'}} input
   * @returns {object} the session's status
   */
  startUpload(user, { ns, parentId, name, fileId, baseVersion, blocks, onConflict = 'fail' } = {}) {
    checkUser(user);
    const target = fileId !== undefined ? fileId : parentId;
    if (typeof target !== 'string') throw new StorageError(400, 'give "parentId" and "name", or "fileId" and "baseVersion"');
    const { n, node } = this.#require(user, ns, target, 'editor', 'upload');
    if (fileId !== undefined) {
      if (node.type !== 'file') throw new StorageError(400, '"fileId" is not a file');
      if (!Number.isInteger(baseVersion) || baseVersion < 1) throw new StorageError(400, '"baseVersion" must be a positive integer');
    } else {
      if (node.type !== 'folder') throw new StorageError(400, '"parentId" is not a folder');
      if (typeof name !== 'string' || name.trim() === '' || name.length > 255 || /[/\\\0]/.test(name)) throw new StorageError(400, 'name must be 1-255 characters without / \\ or NUL');
    }
    if (onConflict !== 'fail' && onConflict !== 'rename') throw new StorageError(400, '"onConflict" must be "fail" or "rename"');
    if (!Array.isArray(blocks) || blocks.length > this.maxBlocks) throw new StorageError(400, `"blocks" must be an array of at most ${this.maxBlocks}`);
    let offset = 0;
    const parts = blocks.map((b, index) => {
      if (!b || typeof b.hash !== 'string' || !HASH_PATTERN.test(b.hash) || !Number.isInteger(b.size) || b.size < 1 || b.size > this.maxBlockBytes) {
        throw new StorageError(400, `block ${index} needs a hex SHA-256 "hash" and a "size" of 1-${this.maxBlockBytes}`);
      }
      const part = { index, offset, size: b.size, hash: b.hash };
      offset += b.size;
      return part;
    });
    const id = this.uploadIds();
    this.quota.reserve(n.owner, offset, id);
    const session = {
      id, user, ns, parentId, name, fileId, baseVersion, onConflict, parts, size: offset, state: 'open',
      present: new Set(), retained: new Set(), sentBytes: 0, deduplicatedBytes: 0, result: null,
      createdAt: this.clock.now(), expiresAt: this.clock.now() + this.uploadTtlMs, quotaOwner: n.owner,
    };
    for (const p of parts) {
      if (session.present.has(p.hash) || !this.#usable(user, p.hash) || this.blocks.size(p.hash) !== p.size) continue;
      this.blocks.retain(p.hash);
      session.retained.add(p.hash);
      session.present.add(p.hash);
    }
    for (const p of parts) if (session.present.has(p.hash)) session.deduplicatedBytes += p.size;
    this.stats.deduplicatedBytes += session.deduplicatedBytes;
    this.m.bytes.inc({ kind: 'deduplicated' }, session.deduplicatedBytes);
    this.#uploads.set(id, session);
    return this.uploadStatus(user, id);
  }

  #session(user, id) {
    const s = typeof id === 'string' ? this.#uploads.get(id) : undefined;
    if (!s || s.user !== user) throw new StorageError(404, 'upload not found');
    return s;
  }

  /**
   * Which parts arrived. A client resumes from `missing`.
   * @returns {{uploadId: string, state: string, size: number, receivedBytes: number, missing: number[], parts: object[], expiresAt: string}}
   */
  uploadStatus(user, id) {
    const s = this.#session(user, id);
    const missing = s.parts.filter((p) => !s.present.has(p.hash)).map((p) => p.index);
    const receivedBytes = s.parts.reduce((t, p) => t + (s.present.has(p.hash) ? p.size : 0), 0);
    return {
      uploadId: s.id, state: s.state, size: s.size, receivedBytes, deduplicatedBytes: s.deduplicatedBytes, missing,
      parts: s.parts.map((p) => ({ ...p, present: s.present.has(p.hash) })), expiresAt: new Date(s.expiresAt).toISOString(),
      ...(s.result ? { result: s.result } : {}),
    };
  }

  #open(s) {
    if (s.state === 'open' && this.clock.now() >= s.expiresAt) this.#expire(s);
    if (s.state === 'expired') throw new StorageError(410, 'upload expired: start again');
    if (s.state === 'aborted') throw new StorageError(410, 'upload was aborted');
    return s;
  }

  /**
   * Receives one part. The bytes must have the size and SHA-256 the session
   * expects at that index; sending a part twice is harmless.
   * @param {string} user @param {string} id @param {number} index @param {Uint8Array} bytes
   * @returns {{index: number, stored: boolean, missing: number}}
   */
  putPart(user, id, index, bytes) {
    const s = this.#open(this.#session(user, id));
    if (s.state === 'committed') throw new StorageError(409, 'upload already committed');
    const part = Number.isInteger(index) ? s.parts[index] : undefined;
    if (!part) throw new StorageError(400, 'no such part');
    if (bytes.length !== part.size) {
      this.m.parts.inc({ result: 'bad_size' });
      throw new StorageError(400, `part ${index} must be ${part.size} bytes, got ${bytes.length}`);
    }
    s.expiresAt = this.clock.now() + this.uploadTtlMs; // activity keeps the session alive
    if (s.present.has(part.hash)) {
      this.m.parts.inc({ result: 'duplicate' });
      return { index, stored: false, missing: this.#missingCount(s) };
    }
    try {
      this.blocks.put(bytes, part.hash);
    } catch (err) {
      // Corrupted in transit (or a client bug): refuse; the client sends it again.
      this.m.parts.inc({ result: 'bad_hash' });
      throw err;
    }
    this.blocks.retain(part.hash);
    s.retained.add(part.hash);
    s.present.add(part.hash);
    s.sentBytes += part.size;
    this.#sentBy(user).set(part.hash, this.clock.now());
    this.stats.uploadedBytes += part.size;
    this.m.parts.inc({ result: 'stored' });
    this.m.bytes.inc({ kind: 'uploaded' }, part.size);
    return { index, stored: true, missing: this.#missingCount(s) };
  }

  #missingCount(s) {
    return s.parts.filter((p) => !s.present.has(p.hash)).length;
  }

  #releaseSession(s) {
    for (const h of s.retained) this.blocks.release(h);
    s.retained.clear();
  }

  /**
   * Commits a complete upload: creates the file or a new version (or a
   * conflicted copy). Retrying a commit returns the first result.
   * @param {string} user @param {string} id
   * @returns {{status: 'created'|'saved'|'unchanged'|'conflict', file: object, conflictedCopy?: object, cursor: string}}
   */
  commitUpload(user, id) {
    const s = this.#session(user, id);
    if (s.state === 'committed') return s.result;
    this.#open(s);
    const missing = this.#missingCount(s);
    if (missing > 0) throw new StorageError(400, `upload incomplete: ${missing} parts missing`);
    // Permission again: it may have been revoked while the bytes were on the way.
    this.#require(user, s.ns, s.fileId ?? s.parentId, 'editor', 'upload');
    const blocks = s.parts.map((p) => p.hash);
    const by = user;
    const r = this.cluster.write(s.ns, (n) => (s.fileId !== undefined
      ? n.saveVersion(s.fileId, { baseVersion: s.baseVersion, blocks, size: s.size, by })
      : { status: 'created', ...n.createFile(s.parentId, s.name, { blocks, size: s.size, by, onConflict: s.onConflict }) }));
    if (r.bytesAdded > 0) this.quota.commit(s.id);
    else this.quota.release(s.id);
    this.#releaseSession(s);
    s.state = 'committed';
    const ns = this.cluster.get(s.ns);
    s.result = {
      status: r.status, file: r.node, ...(r.conflictedCopy ? { conflictedCopy: r.conflictedCopy } : {}),
      seq: r.entry?.seq ?? ns.seq, cursor: formatCursor(s.ns, ns.seq),
    };
    this.stats.committed++;
    if (r.status === 'conflict') this.stats.conflicts++;
    this.m.uploads.inc({ result: r.status });
    this.logger.info('upload committed', { uploadId: s.id, user, ns: s.ns, status: r.status, size: s.size, sentBytes: s.sentBytes, deduplicatedBytes: s.deduplicatedBytes });
    return this.#published(s.ns, s.result);
  }

  /** Abandons an upload (releases its blocks and its quota). */
  abortUpload(user, id) {
    const s = this.#session(user, id);
    if (s.state !== 'open') throw new StorageError(409, `upload is ${s.state}`);
    this.#releaseSession(s);
    this.quota.release(s.id);
    s.state = 'aborted';
    this.m.uploads.inc({ result: 'aborted' });
  }

  #expire(s) {
    this.#releaseSession(s);
    this.quota.release(s.id);
    s.state = 'expired';
    this.stats.expired++;
    this.m.uploads.inc({ result: 'expired' });
    this.logger.info('upload expired', { uploadId: s.id, user: s.user, ns: s.ns, receivedParts: s.present.size, parts: s.parts.length });
  }

  /**
   * Expires idle sessions, forgets old finished ones, and collects blocks
   * nobody has referenced for the grace period.
   * @returns {{expired: number, blocksCollected: number}}
   */
  collectGarbage() {
    const now = this.clock.now();
    let expired = 0;
    for (const [id, s] of this.#uploads) {
      if (s.state === 'open' && now >= s.expiresAt) {
        this.#expire(s);
        expired++;
      }
      // Finished sessions are kept a TTL longer, so a retried commit still finds its result.
      if (s.state !== 'open' && now >= s.expiresAt + this.uploadTtlMs) this.#uploads.delete(id);
    }
    dropOldClaims(this.#sent, now - this.gcGraceMs);
    const blocksCollected = this.blocks.collectGarbage({ graceMs: this.gcGraceMs });
    this.m.gc.inc({}, blocksCollected);
    return { expired, blocksCollected };
  }

  /** @returns {number} sessions still open */
  openUploads() {
    return [...this.#uploads.values()].filter((s) => s.state === 'open').length;
  }

  /**
   * Applies version and trash retention to every namespace and gives the
   * freed bytes back to each owner's quota. A namespace that is being moved
   * to another shard takes no writes; the next pass gets it.
   * @returns {{versionsDropped: number, trashPurged: number, bytesFreed: number}}
   */
  sweep() {
    const total = { versionsDropped: 0, trashPurged: 0, bytesFreed: 0 };
    for (const ns of this.cluster.namespaceIds()) {
      if (this.cluster.moving.has(ns)) continue;
      const r = this.cluster.write(ns, (n) => n.sweep(this.retention));
      this.quota.adjust(this.cluster.get(ns).owner, -r.bytesFreed);
      for (const k of Object.keys(total)) total[k] += r[k];
      if (r.trashPurged > 0 || r.versionsDropped > 0) this.#published(ns, null);
    }
    this.m.versionsDropped.inc({}, total.versionsDropped);
    this.m.trashPurged.inc({}, total.trashPurged);
    return total;
  }

  // -- reads ----------------------------------------------------------------------------

  /**
   * One block of a file, after checking that the caller may read the file
   * and that the block belongs to one of its kept versions.
   * @returns {Buffer}
   */
  readBlock(user, ns, fileId, hash, { link } = {}) {
    const { node } = this.#require(user, ns, fileId, 'viewer', 'read', { link });
    if (node.type !== 'file' || !node.versions.some((v) => v.blocks.includes(hash))) {
      this.m.denied.inc({ action: 'read_block' });
      throw new StorageError(404, 'not found');
    }
    const data = this.blocks.get(hash);
    if (!data) throw new StorageError(503, 'block temporarily unavailable');
    return data;
  }

  /**
   * A file's bytes (newest or a given version).
   * @returns {{data: Buffer, version: number, contentHash: string}}
   */
  readFile(user, ns, fileId, { version, link } = {}) {
    const { node } = this.#require(user, ns, fileId, 'viewer', 'read', { link });
    if (node.type !== 'file') throw new StorageError(400, 'not a file');
    const v = version === undefined ? node.versions.at(-1) : node.versions.find((x) => x.version === version);
    if (!v) throw new StorageError(404, 'version not found');
    const parts = v.blocks.map((h) => this.blocks.get(h));
    if (parts.some((p) => !p)) throw new StorageError(503, 'block temporarily unavailable');
    return { data: Buffer.concat(parts), version: v.version, contentHash: v.contentHash };
  }
}
