/**
 * One namespace of the Drive-style metadata service: a user's "My Drive" or
 * a shared drive. A namespace is the unit of partitioning (it lives on one
 * metadata shard), of consistency (every change in it is serialized and
 * numbered) and of sync (clients follow its journal).
 *
 * The file tree. Every node (folder or file) has an id, a parent id, a name
 * and a revision `rev` that goes up on every change to it. Paths are not
 * stored: they are rebuilt from parent ids. That makes a rename or a move a
 * metadata-only change of one row, however many files a folder holds, and
 * it never touches a block. Names are unique per folder, compared
 * case-insensitively after Unicode NFC normalization (like Dropbox, macOS
 * and Windows), and enforced by an index from (parent, name) to node, which
 * a create, a move and a restore all check and update in the same step. That
 * is what keeps two concurrent creates of "report.pdf" from producing two
 * files at one path.
 *
 * The journal. Every change appends one entry with the next sequence
 * number (`seq`) and a snapshot of the node after the change. A client
 * keeps a cursor "<namespace>:<seq>" per namespace and asks for the entries
 * after it. Entries are immutable, so a follower replica holding the first
 * N entries is simply behind, never wrong. Old entries are compacted away;
 * a cursor older than the oldest kept entry gets 410 and the client lists
 * the tree again.
 *
 * Files and versions. A file's content is a list of block hashes; every
 * save adds a version. A save carries the content version it was based on;
 * if somebody saved since, the bytes are stored as a "conflicted copy"
 * next to the file instead of overwriting (optimistic concurrency, no
 * locks).
 *
 * Sharing. Grants (viewer < commenter < editor) can be put on any folder or
 * file and apply to everything below it (inheritance); the effective role
 * is the highest grant on the node or any ancestor. The namespace owner is
 * owner everywhere. A link grants a role to anyone holding its token, also
 * inherited. Syncing the whole namespace (reading its journal) needs a role
 * at the root: someone given access to one subfolder sees that subfolder
 * through the API, not the whole journal (the way Dropbox mounts a shared
 * folder as its own namespace).
 *
 * Trash and retention. Trashing marks the top node only (its subtree is
 * hidden with it) and frees its name; restoring brings it back under a free
 * name; purging deletes the subtree and releases its blocks. Old versions
 * and old trash are dropped by `sweep`.
 * @module namespace
 *
 * @author Animesh Kumar Dubey
 */

import { HASH_PATTERN } from './blockstore.js';
import { StorageError } from './errors.js';
import { conflictedCopyName, contentHash } from './files.js';

/** Grantable roles, lowest first ("owner" belongs to the namespace owner only). */
export const GRANT_ROLES = Object.freeze(['viewer', 'commenter', 'editor']);
/** Rank of every role, for "at least" comparisons. */
export const ROLE_RANK = Object.freeze({ viewer: 1, commenter: 2, editor: 3, owner: 4 });
/** Id of every namespace's root folder. */
export const ROOT = 'root';

/**
 * The key the uniqueness index compares: NFC-normalized, lower case.
 * @param {string} name
 * @returns {string}
 */
export function nameKey(name) {
  return name.normalize('NFC').toLowerCase();
}

/**
 * "report.pdf" -> "report (1).pdf", "report (2).pdf", ...
 * @param {string} name @param {number} n
 * @returns {string}
 */
export function numberedName(name, n) {
  const dot = name.lastIndexOf('.');
  const [stem, ext] = dot > 0 ? [name.slice(0, dot), name.slice(dot)] : [name, ''];
  return `${stem} (${n})${ext}`;
}

function checkName(name) {
  if (typeof name !== 'string' || name.trim() === '' || name.length > 255 || /[/\\\0]/.test(name) || name === '.' || name === '..') {
    throw new StorageError(400, 'name must be 1-255 characters without / \\ or NUL');
  }
  return name;
}

/** A namespace: file tree, journal, versions, grants and links. */
export class Namespace {
  /**
   * @param {object} options
   * @param {string} options.id
   * @param {'user'|'shared'} options.kind
   * @param {string} options.owner the user charged for its storage
   * @param {string} [options.name]
   * @param {{now(): number}} options.clock
   * @param {{retain(hash: string): number, release(hash: string): number}} options.blocks reference counting
   * @param {number} [options.journalLimit=100000] entries kept before compaction
   */
  constructor({ id, kind, owner, name = '', clock, blocks, journalLimit = 100_000 }) {
    Object.assign(this, { id, kind, owner, name, clock, blocks, journalLimit });
    const now = new Date(clock.now()).toISOString();
    /** @type {Map<string, object>} */
    this.nodes = new Map([[ROOT, { id: ROOT, parentId: null, name: '', type: 'folder', rev: 1, trashed: false, createdAt: now }]]);
    /** @type {Map<string, Map<string, string>>} parent id -> name key -> node id (only live, untrashed nodes) */
    this.index = new Map([[ROOT, new Map()]]);
    /** @type {object[]} journal entries; entry i has seq journalStart + i */
    this.journal = [];
    /** Sequence number of journal[0]. */
    this.journalStart = 1;
    /** Sequence number of the newest entry (0: none yet). */
    this.seq = 0;
    /** @type {Map<string, Map<string, string>>} node id -> user -> role */
    this.acl = new Map();
    /** @type {Map<string, {nodeId: string, role: string}>} link token -> grant */
    this.links = new Map();
    /** @type {Map<string, number>} block hash -> references by versions in this namespace */
    this.blockRefs = new Map();
    /** Logical bytes of every kept version, trash included (what quota charges). */
    this.bytesUsed = 0;
    this.nextId = 1;
  }

  // -- journal ------------------------------------------------------------------

  /** Public view of a node (what journal entries and API answers carry). */
  view(node) {
    const out = { id: node.id, parentId: node.parentId, name: node.name, type: node.type, rev: node.rev, trashed: node.trashed };
    if (node.type === 'file') {
      const v = node.versions.at(-1);
      Object.assign(out, { version: v.version, size: v.size, contentHash: v.contentHash, blocks: [...v.blocks], author: v.author, modifiedAt: v.at });
      if (node.conflictOf) out.conflictOf = node.conflictOf;
    }
    return out;
  }

  #append(op, node, by, extra = {}) {
    const entry = { seq: ++this.seq, op, at: new Date(this.clock.now()).toISOString(), by, node: this.view(node), ...extra };
    this.journal.push(entry);
    if (this.journal.length > this.journalLimit) this.compact(this.seq - this.journalLimit + 1);
    return entry;
  }

  /**
   * Drops journal entries before `fromSeq`.
   * @param {number} fromSeq
   */
  compact(fromSeq) {
    const drop = Math.min(this.journal.length, fromSeq - this.journalStart);
    if (drop <= 0) return;
    this.journal.splice(0, drop);
    this.journalStart += drop;
  }

  /**
   * Entries with seq > after, at most `limit`, up to `upTo` (a follower's
   * applied sequence number).
   * @param {number} after the cursor's seq
   * @param {{limit?: number, upTo?: number}} [options]
   * @returns {{entries: object[], seq: number, hasMore: boolean}}
   * @throws {StorageError} 410 when the cursor is older than the kept journal
   */
  entriesSince(after, { limit = 1000, upTo = this.seq } = {}) {
    if (!Number.isInteger(after) || after < 0) throw new StorageError(400, 'bad cursor');
    if (after > this.seq) throw new StorageError(400, 'cursor is ahead of the journal');
    if (after < this.journalStart - 1) throw new StorageError(410, 'cursor expired: list the namespace again');
    const from = after - this.journalStart + 1;
    const to = Math.min(upTo - this.journalStart + 1, from + limit);
    const entries = this.journal.slice(from, Math.max(from, to));
    const seq = entries.length ? entries.at(-1).seq : after;
    return { entries, seq, hasMore: seq < upTo };
  }

  // -- tree ---------------------------------------------------------------------

  /**
   * @param {string} id
   * @returns {object} the node (trashed or not)
   * @throws {StorageError} 404
   */
  node(id) {
    const n = this.nodes.get(id);
    if (!n) throw new StorageError(404, 'not found');
    return n;
  }

  /** @param {string} id @returns {object[]} the node's ancestors, parent first */
  ancestors(id) {
    const out = [];
    for (let n = this.node(id); n.parentId !== null; ) {
      n = this.nodes.get(n.parentId);
      out.push(n);
    }
    return out;
  }

  /** True if the node or one of its ancestors is in the trash. */
  hidden(id) {
    const n = this.node(id);
    return n.trashed || this.ancestors(id).some((a) => a.trashed);
  }

  /**
   * @param {string} id
   * @param {string} [from] start at this ancestor (or at the node itself) instead of the root
   * @returns {string} "/Projects/plan.md"
   */
  path(id, from = ROOT) {
    const n = this.node(id);
    if (n.id === ROOT) return '/';
    const chain = [n, ...this.ancestors(id)].reverse();
    const start = Math.max(1, chain.findIndex((x) => x.id === from)); // the root itself has no name
    return '/' + chain.slice(start).map((x) => x.name).join('/');
  }

  /** A live folder to put something in. */
  #folder(id) {
    const f = this.node(id);
    if (f.type !== 'folder' || this.hidden(id)) throw new StorageError(400, 'parent must be a folder that is not in the trash');
    return f;
  }

  /**
   * The name to use in `parentId`: `name` if free, otherwise "name (1)" etc.
   * when `onConflict` is "rename"; with "fail", 409.
   */
  #freeName(parentId, name, onConflict, selfId = null) {
    const idx = this.index.get(parentId);
    const taken = (n) => {
      const owner = idx.get(nameKey(n));
      return owner !== undefined && owner !== selfId;
    };
    if (!taken(name)) return name;
    if (onConflict !== 'rename') throw new StorageError(409, `"${name}" already exists in this folder`);
    for (let i = 1; ; i++) if (!taken(numberedName(name, i))) return numberedName(name, i);
  }

  #link(node) {
    this.index.get(node.parentId).set(nameKey(node.name), node.id);
  }

  #unlink(node) {
    const idx = this.index.get(node.parentId);
    if (idx.get(nameKey(node.name)) === node.id) idx.delete(nameKey(node.name));
  }

  /**
   * Creates a folder.
   * @param {string} parentId
   * @param {string} name
   * @param {{by: string, onConflict?: 'fail'|'rename'}} options
   * @returns {{node: object, entry: object}}
   */
  mkdir(parentId, name, { by, onConflict = 'fail' }) {
    checkName(name);
    this.#folder(parentId);
    const node = { id: `n${this.nextId++}`, parentId, name: this.#freeName(parentId, name, onConflict), type: 'folder', rev: 1, trashed: false, createdAt: new Date(this.clock.now()).toISOString() };
    this.nodes.set(node.id, node);
    this.index.set(node.id, new Map());
    this.#link(node);
    return { node: this.view(node), entry: this.#append('create', node, by) };
  }

  #version(number, { blocks, size, by }) {
    return { version: number, size, blocks: [...blocks], contentHash: contentHash(blocks), author: by, at: new Date(this.clock.now()).toISOString() };
  }

  #retainAll(blocks) {
    for (const h of blocks) {
      this.blocks.retain(h);
      this.blockRefs.set(h, (this.blockRefs.get(h) ?? 0) + 1);
    }
  }

  #releaseAll(blocks) {
    for (const h of blocks) {
      this.blocks.release(h);
      const n = this.blockRefs.get(h) - 1;
      if (n === 0) this.blockRefs.delete(h);
      else this.blockRefs.set(h, n);
    }
  }

  /**
   * Creates a file with its first version. The caller has checked that the
   * blocks exist and add up to `size`.
   * @param {string} parentId
   * @param {string} name
   * @param {{blocks: string[], size: number, by: string, onConflict?: 'fail'|'rename', conflictOf?: string}} options
   * @returns {{node: object, entry: object, bytesAdded: number}}
   */
  createFile(parentId, name, { blocks, size, by, onConflict = 'fail', conflictOf = null }) {
    checkName(name);
    this.#folder(parentId);
    if (!Array.isArray(blocks) || !blocks.every((h) => typeof h === 'string' && HASH_PATTERN.test(h))) throw new StorageError(400, 'bad block list');
    const node = {
      id: `n${this.nextId++}`, parentId, name: this.#freeName(parentId, name, onConflict), type: 'file', rev: 1, trashed: false,
      createdAt: new Date(this.clock.now()).toISOString(), versions: [this.#version(1, { blocks, size, by })], conflictOf,
    };
    this.#retainAll(blocks);
    this.nodes.set(node.id, node);
    this.#link(node);
    this.bytesUsed += size;
    return { node: this.view(node), entry: this.#append('create', node, by), bytesAdded: size };
  }

  /**
   * Saves new content of a file, based on content version `baseVersion`.
   * @param {string} fileId
   * @param {{baseVersion: number, blocks: string[], size: number, by: string}} options
   * @returns {{status: 'saved'|'unchanged'|'conflict', node: object, conflictedCopy?: object, entry?: object, bytesAdded: number}}
   */
  saveVersion(fileId, { baseVersion, blocks, size, by }) {
    const file = this.node(fileId);
    if (file.type !== 'file' || this.hidden(fileId)) throw new StorageError(404, 'not found');
    const head = file.versions.at(-1);
    if (!Number.isInteger(baseVersion) || baseVersion < 1 || baseVersion > head.version) throw new StorageError(400, `"baseVersion" must be 1-${head.version}`);
    if (contentHash(blocks) === head.contentHash) return { status: 'unchanged', node: this.view(file), bytesAdded: 0 };
    if (baseVersion !== head.version) {
      // Somebody saved since this client's base: keep theirs, put ours next to it.
      const copy = this.createFile(file.parentId, conflictedCopyName(file.name, by, this.clock.now()), { blocks, size, by, onConflict: 'rename', conflictOf: file.id });
      return { status: 'conflict', node: this.view(file), conflictedCopy: copy.node, entry: copy.entry, bytesAdded: size };
    }
    this.#retainAll(blocks);
    file.versions.push(this.#version(head.version + 1, { blocks, size, by }));
    file.rev++;
    this.bytesUsed += size;
    return { status: 'saved', node: this.view(file), entry: this.#append('update', file, by), bytesAdded: size };
  }

  /**
   * Renames and / or moves a node. Metadata only: one node changes, blocks
   * and descendants are not touched.
   * @param {string} id
   * @param {{parentId?: string, name?: string, ifRev?: number, by: string}} options
   * @returns {{node: object, entry: object}}
   */
  move(id, { parentId, name, ifRev, by }) {
    if (id === ROOT) throw new StorageError(400, 'the root cannot be moved');
    const n = this.node(id);
    if (this.hidden(id)) throw new StorageError(404, 'not found');
    if (ifRev !== undefined && ifRev !== n.rev) throw new StorageError(409, `node changed (rev ${n.rev}, expected ${ifRev})`);
    const toParent = parentId ?? n.parentId;
    const toName = name === undefined ? n.name : checkName(name);
    this.#folder(toParent);
    if (toParent === id || this.ancestors(toParent).some((a) => a.id === id)) throw new StorageError(400, 'cannot move a folder into itself');
    if (toParent === n.parentId && toName === n.name) return { node: this.view(n), entry: null };
    this.#freeName(toParent, toName, 'fail', id);
    this.#unlink(n);
    n.parentId = toParent;
    n.name = toName;
    n.rev++;
    this.#link(n);
    return { node: this.view(n), entry: this.#append('move', n, by) };
  }

  /** Moves a node to the trash (its subtree goes with it). */
  trash(id, { by }) {
    if (id === ROOT) throw new StorageError(400, 'the root cannot be trashed');
    const n = this.node(id);
    if (this.hidden(id)) throw new StorageError(404, 'not found');
    this.#unlink(n);
    n.trashed = true;
    n.trashedAt = this.clock.now();
    n.rev++;
    return { node: this.view(n), entry: this.#append('trash', n, by) };
  }

  /** Brings a trashed node back, renamed "x (1)" if its name was taken meanwhile. */
  restore(id, { by }) {
    const n = this.node(id);
    if (!n.trashed) throw new StorageError(400, 'not in the trash');
    if (this.ancestors(id).some((a) => a.trashed)) throw new StorageError(400, 'restore the folder it was in first');
    n.name = this.#freeName(n.parentId, n.name, 'rename');
    n.trashed = false;
    delete n.trashedAt;
    n.rev++;
    this.#link(n);
    return { node: this.view(n), entry: this.#append('restore', n, by) };
  }

  /**
   * Deletes a trashed node and its subtree for good, releasing every block
   * reference of every version.
   * @returns {{entry: object, bytesFreed: number, nodes: number}}
   */
  purge(id, { by }) {
    const n = this.node(id);
    if (!n.trashed) throw new StorageError(400, 'only trashed items can be deleted for good');
    let bytesFreed = 0;
    let count = 0;
    const visit = (node) => {
      if (node.type === 'folder') {
        for (const child of [...this.nodes.values()].filter((c) => c.parentId === node.id)) visit(child);
        this.index.delete(node.id);
      } else {
        for (const v of node.versions) {
          this.#releaseAll(v.blocks);
          bytesFreed += v.size;
        }
      }
      this.nodes.delete(node.id);
      count++;
    };
    const snapshot = this.view(n);
    visit(n);
    this.bytesUsed -= bytesFreed;
    const entry = { seq: ++this.seq, op: 'delete', at: new Date(this.clock.now()).toISOString(), by, node: { ...snapshot, deleted: true } };
    this.journal.push(entry);
    return { entry, bytesFreed, nodes: count };
  }

  /**
   * @param {string} parentId
   * @returns {object[]} live children by name
   */
  children(parentId) {
    this.#folder(parentId);
    return [...this.index.get(parentId).values()].map((id) => this.view(this.nodes.get(id))).sort((a, b) => (a.name < b.name ? -1 : 1));
  }

  /** @returns {object[]} every live node except the root (a full listing for resync) */
  snapshot() {
    return [...this.nodes.values()].filter((n) => n.id !== ROOT && !this.hidden(n.id)).map((n) => this.view(n));
  }

  /** @param {string} fileId @returns {object[]} versions, oldest first */
  versions(fileId) {
    const f = this.node(fileId);
    if (f.type !== 'file') throw new StorageError(400, 'not a file');
    return f.versions.map(({ version, size, contentHash: ch, author, at, blocks }) => ({ version, size, contentHash: ch, author, at, blocks: blocks.length }));
  }

  /**
   * Drops old versions (never the newest) and purges old trash.
   * @param {{maxVersions?: number, versionMs?: number, trashMs?: number, by?: string}} [policy]
   * @returns {{versionsDropped: number, trashPurged: number, bytesFreed: number}}
   */
  sweep({ maxVersions = 100, versionMs = 30 * 86_400_000, trashMs = 30 * 86_400_000, by = 'retention' } = {}) {
    const now = this.clock.now();
    let versionsDropped = 0;
    let bytesFreed = 0;
    for (const n of this.nodes.values()) {
      if (n.type !== 'file') continue;
      const keep = n.versions.filter((v, i) => i === n.versions.length - 1 || (n.versions.length - i <= maxVersions && now - Date.parse(v.at) <= versionMs));
      for (const v of n.versions) {
        if (keep.includes(v)) continue;
        this.#releaseAll(v.blocks);
        bytesFreed += v.size;
        versionsDropped++;
      }
      n.versions = keep;
    }
    this.bytesUsed -= bytesFreed;
    let trashPurged = 0;
    for (const n of [...this.nodes.values()]) {
      if (this.nodes.has(n.id) && n.trashed && now - n.trashedAt >= trashMs) {
        bytesFreed += this.purge(n.id, { by }).bytesFreed;
        trashPurged++;
      }
    }
    return { versionsDropped, trashPurged, bytesFreed };
  }

  /**
   * Adds a comment to a node (commenters and up).
   * @param {string} id @param {string} text
   * @returns {{id: number, by: string, text: string, at: string}}
   */
  comment(id, text, { by }) {
    if (typeof text !== 'string' || text.trim() === '' || text.length > 2000) throw new StorageError(400, 'a comment is 1-2000 characters');
    const n = this.node(id);
    if (this.hidden(id)) throw new StorageError(404, 'not found');
    n.comments ??= [];
    const c = { id: n.comments.length + 1, by, text, at: new Date(this.clock.now()).toISOString() };
    n.comments.push(c);
    this.#append('comment', n, by, { comment: c.id });
    return c;
  }

  /** @param {string} id @returns {{id: number, by: string, text: string, at: string}[]} oldest first */
  comments(id) {
    return (this.node(id).comments ?? []).map((c) => ({ ...c }));
  }

  // -- sharing ------------------------------------------------------------------

  /**
   * The effective role of `user` on a node: the owner's, or the highest
   * grant on the node or an ancestor, or a link's.
   * @param {string|null} user
   * @param {string} id
   * @param {string} [linkToken]
   * @returns {string|null}
   */
  roleOf(user, id, linkToken) {
    if (user !== null && user === this.owner) return 'owner';
    const chain = [this.node(id), ...this.ancestors(id)];
    let best = 0;
    for (const n of chain) {
      const r = user === null ? undefined : this.acl.get(n.id)?.get(user);
      if (r && ROLE_RANK[r] > best) best = ROLE_RANK[r];
    }
    if (linkToken !== undefined) {
      const link = this.links.get(linkToken);
      if (link && chain.some((n) => n.id === link.nodeId) && ROLE_RANK[link.role] > best) best = ROLE_RANK[link.role];
    }
    return best === 0 ? null : Object.keys(ROLE_RANK).find((k) => ROLE_RANK[k] === best);
  }

  /** Users with a role on the root: they may sync the whole namespace. */
  members() {
    return [this.owner, ...[...(this.acl.get(ROOT) ?? new Map()).keys()].filter((u) => u !== this.owner)];
  }

  /**
   * Grants `role` on a node (and so on its subtree).
   * @returns {object} the journal entry
   */
  grant(id, user, role, { by }) {
    if (!GRANT_ROLES.includes(role)) throw new StorageError(400, `"role" must be one of ${GRANT_ROLES.join(', ')}`);
    if (user === this.owner) throw new StorageError(400, 'the owner already has full access');
    const n = this.node(id);
    let m = this.acl.get(id);
    if (!m) this.acl.set(id, (m = new Map()));
    m.set(user, role);
    n.rev++;
    return this.#append('share', n, by, { user, role });
  }

  /** Removes a grant on a node (inherited grants from above stay). */
  revoke(id, user, { by }) {
    const n = this.node(id);
    if (!this.acl.get(id)?.delete(user)) throw new StorageError(404, 'no such grant on this item');
    n.rev++;
    return this.#append('unshare', n, by, { user });
  }

  /**
   * Creates a link: anyone holding the token gets `role` on the node and
   * its subtree. Links never give edit rights.
   * @param {string} id @param {'viewer'|'commenter'} role @param {string} token unguessable
   * @returns {{token: string, nodeId: string, role: string}}
   */
  createLink(id, role, token, { by }) {
    if (role !== 'viewer' && role !== 'commenter') throw new StorageError(400, 'a link can give "viewer" or "commenter"');
    const n = this.node(id);
    this.links.set(token, { nodeId: id, role });
    n.rev++;
    this.#append('link', n, by, { role });
    return { token, nodeId: id, role };
  }

  /** @param {string} token */
  removeLink(token, { by }) {
    const link = this.links.get(token);
    if (!link) throw new StorageError(404, 'no such link');
    this.links.delete(token);
    const n = this.node(link.nodeId);
    n.rev++;
    this.#append('unlink', n, by);
  }

  /** @param {string} id @returns {{user: string, role: string, on: string}[]} grants on the node and inherited ones */
  grants(id) {
    const out = [{ user: this.owner, role: 'owner', on: ROOT }];
    for (const n of [this.node(id), ...this.ancestors(id)]) {
      for (const [user, role] of this.acl.get(n.id) ?? []) out.push({ user, role, on: n.id });
    }
    return out;
  }
}
