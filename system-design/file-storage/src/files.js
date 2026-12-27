/**
 * Examples 4 and 5 (server side): file metadata with versions, conflict
 * detection, and sharing with viewer / editor permissions.
 *
 * Metadata is separate from content. A file is a name, an owner, an access
 * list and a list of versions; a version is an ordered list of block hashes
 * plus its size. Saving a new version writes metadata only: the blocks are
 * already in the block store (the client uploaded just the missing ones).
 *
 * Conflicts. Every save says which version it was based on
 * (`baseVersion`). If that is still the newest version, the save becomes
 * the next version. If not, someone else saved in between: overwriting
 * would silently lose their edit (a "lost update"), and merging arbitrary
 * files is impossible in general. So, in the style of Dropbox, the server
 * keeps the current version and stores the incoming one as a new file,
 * "name (bob's conflicted copy 2026-03-02).ext", next to it, for a human
 * to reconcile. This is optimistic concurrency control: no locks, a
 * version check at write time.
 *
 * Permissions. The owner can do everything, including sharing; an editor
 * can read and save new versions; a viewer can only read. Somebody with
 * no access gets 404, not 403, so file ids cannot be probed. Blocks are
 * de-duplicated across users, which raises a subtle leak: if "do you have
 * block X?" were answered globally, anyone who knows a block's hash could
 * learn that some user stores it and could then reference it in their own
 * file without ever having the bytes. So the "missing blocks" check and
 * commits only count blocks the caller uploaded or can already read.
 * @module files
 *
 * @author Animesh Kumar Dubey
 */

import { createHash } from 'node:crypto';
import { BlockStore, HASH_PATTERN, dropOldClaims } from './blockstore.js';
import { systemClock } from './clock.js';
import { StorageError, counterIds } from './errors.js';

/** User ids: letters, digits, '_' and '-', 1 to 32 characters. */
export const USER_ID_PATTERN = /^[A-Za-z0-9_-]{1,32}$/;
/** Roles a file can be shared with. */
export const ROLES = Object.freeze(['viewer', 'editor']);
/** Most blocks one version may list. */
export const MAX_BLOCKS_PER_VERSION = 100_000;

/**
 * Dropbox-style content hash: SHA-256 over the concatenated SHA-256 digests
 * of the blocks. Two versions with the same blocks have the same content
 * hash, computed without reading any block data.
 * @param {string[]} blocks hex block hashes
 * @returns {string}
 */
export function contentHash(blocks) {
  const h = createHash('sha256');
  for (const b of blocks) h.update(Buffer.from(b, 'hex'));
  return h.digest('hex');
}

/**
 * "report.txt" -> "report (bob's conflicted copy 2026-03-02).txt".
 * @param {string} name
 * @param {string} user
 * @param {number} nowMs
 * @returns {string}
 */
export function conflictedCopyName(name, user, nowMs) {
  const date = new Date(nowMs).toISOString().slice(0, 10);
  const dot = name.lastIndexOf('.');
  const [stem, ext] = dot > 0 ? [name.slice(0, dot), name.slice(dot)] : [name, ''];
  return `${stem} (${user}'s conflicted copy ${date})${ext}`;
}

/** Validates a user id. */
function checkUser(user, what = 'user id') {
  if (typeof user !== 'string' || !USER_ID_PATTERN.test(user)) throw new StorageError(400, `invalid ${what}`);
  return user;
}

/** File metadata, versions, permissions and conflict handling. */
export class FileService {
  /** @type {Map<string, {id: string, name: string, owner: string, shares: Map<string, string>, versions: object[], conflictOf: string|null}>} */
  #files = new Map();
  /** @type {Map<string, Map<string, number>>} user -> hash of a block they sent -> when they last sent it */
  #uploaded = new Map();

  /**
   * @param {object} [options]
   * @param {{now(): number}} [options.clock]
   * @param {() => string} [options.ids] file id source
   * @param {BlockStore} [options.blocks]
   * @param {number} [options.maxBlockBytes=4 MiB] largest accepted block
   */
  constructor({ clock = systemClock, ids = counterIds('f'), blocks = new BlockStore({ clock }), maxBlockBytes = 4 * 1024 * 1024 } = {}) {
    Object.assign(this, { clock, ids, blocks, maxBlockBytes });
  }

  // -- blocks ---------------------------------------------------------------

  /**
   * Accepts one block upload.
   *
   * `created` answers from the caller's own history ("you had not sent this
   * one"), never from the whole store: if it said "somebody already has it",
   * anyone holding a file could find out whether another user has it too.
   * @param {string} user
   * @param {Uint8Array} data
   * @param {string} [claimedHash]
   * @returns {{hash: string, created: boolean}}
   * @throws {StorageError} 400 for a bad hash, 413 for a block over the limit
   */
  putBlock(user, data, claimedHash) {
    checkUser(user);
    if (data.length > this.maxBlockBytes) throw new StorageError(413, `blocks are at most ${this.maxBlockBytes} bytes`);
    if (data.length === 0) throw new StorageError(400, 'empty block');
    if (claimedHash !== undefined && !HASH_PATTERN.test(claimedHash)) throw new StorageError(400, 'block hash must be 64 lower-case hex digits');
    const { hash } = this.blocks.put(data, claimedHash);
    let mine = this.#uploaded.get(user);
    if (!mine) this.#uploaded.set(user, (mine = new Map()));
    const created = !mine.has(hash);
    mine.set(hash, this.clock.now());
    return { hash, created };
  }

  /**
   * Whether `user` may reference or read a block: they uploaded it, or it is
   * in a version of a file they can read.
   * @param {string} user
   * @param {string} hash
   * @returns {boolean}
   */
  canUseBlock(user, hash) {
    return this.#usableBy(user)(hash);
  }

  /**
   * A predicate for "may `user` use this block?". The set of blocks the
   * user can read is built once per request (one pass over their files),
   * not once per hash: a version can list thousands of blocks.
   * @param {string} user
   * @returns {(hash: string) => boolean}
   */
  #usableBy(user) {
    const mine = this.#uploaded.get(user);
    let readable = null;
    return (hash) => {
      if (!this.blocks.has(hash)) return false;
      if (mine?.has(hash)) return true;
      if (readable === null) {
        readable = new Set();
        for (const f of this.#files.values()) {
          if (this.#role(f, user)) for (const v of f.versions) for (const h of v.blocks) readable.add(h);
        }
      }
      return readable.has(hash);
    };
  }

  /**
   * The subset of `hashes` the client must upload before committing.
   * @param {string} user
   * @param {unknown} hashes
   * @returns {string[]} in the order given, without duplicates
   * @throws {StorageError} 400 for malformed input
   */
  missingBlocks(user, hashes) {
    checkUser(user);
    if (!Array.isArray(hashes) || hashes.length > MAX_BLOCKS_PER_VERSION || !hashes.every((h) => typeof h === 'string' && HASH_PATTERN.test(h))) {
      throw new StorageError(400, '"hashes" must be an array of hex SHA-256 strings');
    }
    const usable = this.#usableBy(user);
    return [...new Set(hashes)].filter((h) => !usable(h));
  }

  /**
   * A block's bytes, if the user may read it.
   * @param {string} user
   * @param {string} hash
   * @returns {Buffer}
   * @throws {StorageError} 404
   */
  readBlock(user, hash) {
    if (!this.canUseBlock(user, hash)) throw new StorageError(404, 'block not found');
    return this.blocks.get(hash);
  }

  /**
   * Removes blocks no version uses once they have had no reference for
   * `graceMs` (uploads that were never committed). A user's own claim on a
   * block they sent ends after the same time. Without that, a sender whose
   * block outlived the collector would learn that somebody else uses it.
   * @param {{graceMs?: number}} [options]
   * @returns {number} blocks removed
   */
  collectGarbage({ graceMs = 3_600_000 } = {}) {
    dropOldClaims(this.#uploaded, this.clock.now() - graceMs);
    return this.blocks.collectGarbage({ graceMs });
  }

  // -- files and versions -------------------------------------------------------

  /** Validates a block list and its size; returns the size. */
  #checkContent(user, blocks, size) {
    if (!Array.isArray(blocks) || blocks.length > MAX_BLOCKS_PER_VERSION || !blocks.every((h) => typeof h === 'string' && HASH_PATTERN.test(h))) {
      throw new StorageError(400, '"blocks" must be an array of hex SHA-256 strings');
    }
    const usable = this.#usableBy(user);
    const missing = blocks.filter((h) => !usable(h));
    if (missing.length > 0) throw new StorageError(400, `upload these blocks first: ${[...new Set(missing)].slice(0, 3).join(', ')}`);
    const total = blocks.reduce((sum, h) => sum + this.blocks.size(h), 0);
    // The size is redundant with the blocks; checking it catches a client
    // that chunked one thing and committed another.
    if (size !== total) throw new StorageError(400, `"size" is ${size} but the blocks add up to ${total}`);
    return total;
  }

  #newVersion(file, user, blocks, size, baseVersion) {
    for (const h of blocks) this.blocks.retain(h);
    const version = {
      version: file.versions.length + 1, size, blocks: [...blocks], contentHash: contentHash(blocks),
      author: user, basedOn: baseVersion, createdAt: new Date(this.clock.now()).toISOString(),
    };
    file.versions.push(version);
    return version;
  }

  /**
   * Creates a file with its first version.
   * @param {string} user the owner
   * @param {{name?: unknown, blocks?: unknown, size?: unknown}} input
   * @returns {object} the file's metadata
   * @throws {StorageError} 400 on bad input
   */
  create(user, { name, blocks = [], size } = {}) {
    checkUser(user);
    if (typeof name !== 'string' || name.trim() === '' || name.length > 255 || /[/\\\0]/.test(name)) {
      throw new StorageError(400, 'name must be 1-255 characters without / \\ or NUL');
    }
    this.#checkContent(user, blocks, size);
    const file = { id: this.ids(), name, owner: user, shares: new Map(), versions: [], conflictOf: null };
    this.#newVersion(file, user, blocks, size, 0);
    this.#files.set(file.id, file);
    return this.describe(user, file.id);
  }

  /**
   * Saves a new version based on `baseVersion`.
   * @param {string} user an owner or editor
   * @param {string} id
   * @param {{baseVersion?: unknown, blocks?: unknown, size?: unknown}} input
   * @returns {{status: 'saved'|'unchanged', file: object} | {status: 'conflict', file: object, conflictedCopy: object}}
   * @throws {StorageError} 400, 403 for viewers, 404 without access
   */
  commit(user, id, { baseVersion, blocks, size } = {}) {
    const file = this.#require(user, id, 'write');
    if (!Number.isInteger(baseVersion) || baseVersion < 1 || baseVersion > file.versions.length) {
      throw new StorageError(400, `"baseVersion" must be 1-${file.versions.length}`);
    }
    this.#checkContent(user, blocks, size);
    const head = file.versions.at(-1);
    // Same bytes as the newest version: nothing to save, and no conflict
    // even from an old base (two devices made the identical edit).
    if (contentHash(blocks) === head.contentHash) return { status: 'unchanged', file: this.describe(user, id) };
    if (baseVersion !== head.version) {
      // Someone saved since this client last synced. Keep theirs, keep
      // ours as a separate file; never overwrite.
      const copy = {
        id: this.ids(), name: conflictedCopyName(file.name, user, this.clock.now()), owner: file.owner,
        // Same audience as the original, so everyone who saw the conflict can resolve it.
        shares: new Map(file.shares), versions: [], conflictOf: file.id,
      };
      if (user !== file.owner) copy.shares.set(user, 'editor');
      this.#newVersion(copy, user, blocks, size, 0);
      this.#files.set(copy.id, copy);
      return { status: 'conflict', file: this.describe(user, id), conflictedCopy: this.describe(user, copy.id) };
    }
    this.#newVersion(file, user, blocks, size, baseVersion);
    return { status: 'saved', file: this.describe(user, id) };
  }

  /**
   * Metadata of a file with its newest (or a given) version.
   * @param {string} user needs read access
   * @param {string} id
   * @param {number} [version]
   * @returns {object}
   * @throws {StorageError} 404
   */
  describe(user, id, version) {
    const f = this.#require(user, id, 'read');
    const v = this.#version(f, version);
    return {
      id: f.id, name: f.name, owner: f.owner, role: this.#role(f, user), conflictOf: f.conflictOf,
      version: v.version, latestVersion: f.versions.length, size: v.size, blocks: [...v.blocks], contentHash: v.contentHash,
      author: v.author, createdAt: v.createdAt,
    };
  }

  /**
   * @param {string} user
   * @param {string} id
   * @returns {object[]} every version, oldest first, without block lists
   */
  versions(user, id) {
    const f = this.#require(user, id, 'read');
    return f.versions.map(({ version, size, contentHash: ch, author, basedOn, createdAt, blocks }) => ({
      version, size, blocks: blocks.length, contentHash: ch, author, basedOn, createdAt,
    }));
  }

  /**
   * Assembles a version's bytes from its blocks.
   * @param {string} user
   * @param {string} id
   * @param {number} [version]
   * @returns {Buffer}
   */
  read(user, id, version) {
    const v = this.#version(this.#require(user, id, 'read'), version);
    return Buffer.concat(v.blocks.map((h) => this.blocks.get(h)));
  }

  /**
   * @param {string} user
   * @returns {object[]} files the user can read, by id
   */
  list(user) {
    return [...this.#files.values()].filter((f) => this.#role(f, user)).map((f) => this.describe(user, f.id));
  }

  // -- sharing ------------------------------------------------------------------

  /**
   * Grants (or changes) a role. Only the owner may share.
   * @param {string} user the owner
   * @param {string} id
   * @param {unknown} target
   * @param {unknown} role 'viewer' | 'editor'
   * @returns {{user: string, role: string}[]} the access list
   * @throws {StorageError} 400, 403 for non-owners, 404 without access
   */
  share(user, id, target, role) {
    const f = this.#require(user, id, 'share');
    checkUser(target, 'user to share with');
    if (!ROLES.includes(role)) throw new StorageError(400, `"role" must be one of ${ROLES.join(', ')}`);
    if (target === f.owner) throw new StorageError(400, 'the owner already has full access');
    f.shares.set(target, role);
    return this.access(user, id);
  }

  /**
   * Revokes a user's access.
   * @param {string} user the owner
   * @param {string} id
   * @param {string} target
   * @returns {{user: string, role: string}[]} the access list
   */
  unshare(user, id, target) {
    const f = this.#require(user, id, 'share');
    if (!f.shares.delete(target)) throw new StorageError(404, 'not shared with that user');
    return this.access(user, id);
  }

  /**
   * @param {string} user needs read access
   * @param {string} id
   * @returns {{user: string, role: string}[]} owner first, then shares by name
   */
  access(user, id) {
    const f = this.#require(user, id, 'read');
    return [{ user: f.owner, role: 'owner' }, ...[...f.shares].sort(([a], [b]) => a.localeCompare(b)).map(([u, role]) => ({ user: u, role }))];
  }

  #role(file, user) {
    return file.owner === user ? 'owner' : file.shares.get(user) ?? null;
  }

  /**
   * Looks a file up and enforces the permission for `action`:
   *   read: any role; write: owner or editor; share: owner.
   */
  #require(user, id, action) {
    checkUser(user);
    const f = this.#files.get(id);
    const role = f ? this.#role(f, user) : null;
    if (!role) throw new StorageError(404, 'file not found');
    if (action === 'write' && role === 'viewer') throw new StorageError(403, 'viewers cannot save new versions');
    if (action === 'share' && role !== 'owner') throw new StorageError(403, 'only the owner can change sharing');
    return f;
  }

  #version(file, version) {
    if (version === undefined) return file.versions.at(-1);
    const v = Number.isInteger(version) ? file.versions[version - 1] : undefined;
    if (!v) throw new StorageError(404, 'version not found');
    return v;
  }
}
