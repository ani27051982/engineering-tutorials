/**
 * Deterministic scenarios behind the regression golden files. The generator
 * (generate-golden.js) writes their output to tests/regression/golden and
 * the regression tests run them again and compare, so both always share
 * one script. Everything is seeded: a manual clock, counter ids, seeded
 * pseudo-random file contents and no sockets. The Drive-scale scenarios
 * live in drive-scenarios.js and are merged in by all().
 * @module scenarios
 *
 * @author Animesh Kumar Dubey
 */

import { BlockStore, sha256 } from '../src/blockstore.js';
import { estimate } from '../src/capacity.js';
import { cdcChunks, fixedChunks, split } from '../src/chunking.js';
import { ManualClock } from '../src/clock.js';
import { StorageError, counterIds, mulberry32, randomBytes } from '../src/errors.js';
import { FileService } from '../src/files.js';
import { DEFAULT_CHUNKING, LocalTransport, SyncClient } from '../src/sync.js';
import { driveAll } from './drive-scenarios.js';

/** 2026-03-02 09:00:00 UTC, the start of every scenario. */
export const START_MS = Date.UTC(2026, 2, 2, 9, 0, 0);
/** Fixed block size used next to CDC in the comparisons (CDC's average is 8 KiB too). */
export const FIXED_SIZE = 8192;

/**
 * A file service on a manual clock with predictable file ids.
 * @returns {{files: FileService, clock: ManualClock}}
 */
export function makeFiles() {
  const clock = new ManualClock(START_MS);
  return { files: new FileService({ clock, ids: counterIds('f'), blocks: new BlockStore() }), clock };
}

/**
 * A sync client for `user` on an in-process transport.
 * @param {FileService} files
 * @param {string} user
 * @returns {SyncClient}
 */
export function device(files, user) {
  return new SyncClient({ transport: new LocalTransport(files, user) });
}

/**
 * Edits used throughout: each returns new bytes and leaves the input alone.
 * @type {Record<string, (data: Buffer) => Buffer>}
 */
export const EDITS = {
  'insert 10 bytes at offset 100': (d) => Buffer.concat([d.subarray(0, 100), Buffer.from('0123456789'), d.subarray(100)]),
  'overwrite 10 bytes at the middle': (d) => {
    const out = Buffer.from(d);
    out.fill(0x2a, d.length >> 1, (d.length >> 1) + 10);
    return out;
  },
  'append 5,000 bytes': (d) => Buffer.concat([d, randomBytes(5000, 99)]),
  'delete 1,000 bytes at offset 50,000': (d) => Buffer.concat([d.subarray(0, 50_000), d.subarray(51_000)]),
};

/**
 * Blocks of `after` that `before` does not have: what delta sync uploads.
 * @param {Buffer} before
 * @param {Buffer} after
 * @param {(data: Buffer) => {offset: number, length: number}[]} chunker
 * @returns {{blocksBefore: number, blocksAfter: number, newBlocks: number, uploadBytes: number}}
 */
export function compareChunking(before, after, chunker) {
  const hashes = (data) => chunker(data).map(({ offset, length }) => ({ hash: sha256(data.subarray(offset, offset + length)), length }));
  const old = new Set(hashes(before).map((b) => b.hash));
  const now = hashes(after);
  const fresh = now.filter((b) => !old.has(b.hash));
  return { blocksBefore: old.size, blocksAfter: now.length, newBlocks: fresh.length, uploadBytes: fresh.reduce((s, b) => s + b.length, 0) };
}

/**
 * Fixed-size vs content-defined chunking on a 256 KiB file under four edits.
 * The headline: one 10-byte insert near the start changes every fixed block
 * after it, but only one CDC block.
 */
export function chunkingScenario() {
  const data = randomBytes(256 * 1024, 7);
  const fixed = (d) => fixedChunks(d, FIXED_SIZE);
  const cdc = (d) => cdcChunks(d, DEFAULT_CHUNKING);
  const lengths = cdc(data).map((s) => s.length);
  return {
    fileBytes: data.length,
    fixedSize: FIXED_SIZE,
    cdc: { minSize: DEFAULT_CHUNKING.minSize, avgSize: DEFAULT_CHUNKING.avgSize, maxSize: DEFAULT_CHUNKING.maxSize },
    cdcBlockLengths: lengths,
    cdcBlockStats: {
      blocks: lengths.length,
      min: Math.min(...lengths),
      max: Math.max(...lengths),
      mean: Math.round(data.length / lengths.length),
    },
    edits: Object.entries(EDITS).map(([edit, apply]) => {
      const after = apply(data);
      return { edit, fixed: compareChunking(data, after, fixed), cdc: compareChunking(data, after, cdc) };
    }),
  };
}

/**
 * Block de-duplication: versions of one file share blocks, and two users
 * storing the same file store its blocks once. Upload traffic is *not*
 * de-duplicated across users on purpose (see files.js: answering "does
 * anyone have block X?" would leak other users' data).
 */
export async function dedupScenario() {
  const { files, clock } = makeFiles();
  const report = randomBytes(96 * 1024, 11);
  const ana = device(files, 'ana');
  const bob = device(files, 'bob');
  const steps = [];
  const record = (step, stats) => {
    const s = files.blocks.stats();
    steps.push({ step, uploadedBytes: stats.uploadedBytes, storedBlocks: s.blocks, storedBytes: s.storedBytes, duplicatePuts: s.duplicatePuts });
  };
  const first = await ana.upload('report.pdf', report);
  record('ana uploads report.pdf (v1)', first.stats);
  clock.advance(60_000);
  const v2 = await ana.save(first.file.id, EDITS['overwrite 10 bytes at the middle'](report));
  record('ana saves v2 (10 bytes changed)', v2.stats);
  clock.advance(60_000);
  const v3 = await ana.save(first.file.id, EDITS['append 5,000 bytes'](report));
  record('ana saves v3 (v1 plus 5,000 bytes)', v3.stats);
  const copy = await ana.upload('report copy.pdf', report);
  record('ana uploads the same bytes as a second file', copy.stats);
  const theirs = await bob.upload('report.pdf', report);
  record('bob uploads the same bytes', theirs.stats);
  const logical = files.list('ana').concat(files.list('bob')).reduce((sum, f) => sum + f.size, 0)
    + files.versions('ana', first.file.id).slice(0, -1).reduce((sum, v) => sum + v.size, 0);
  return {
    steps,
    logicalBytes: logical,
    storedBytes: files.blocks.stats().storedBytes,
    savedPct: Math.round(1000 * (1 - files.blocks.stats().storedBytes / logical)) / 10,
    refsOfFirstBlock: files.blocks.refs(first.file.blocks[0]),
  };
}

/**
 * Delta sync between two devices of one user: the laptop saves four edits
 * of a 1 MiB document, the phone pulls after the first and the last.
 */
export async function deltaSyncScenario() {
  const { files, clock } = makeFiles();
  const laptop = device(files, 'ana');
  const phone = device(files, 'ana');
  let data = randomBytes(1024 * 1024, 21);
  const created = await laptop.upload('thesis.docx', data);
  const id = created.file.id;
  const saves = [{ edit: 'first upload', version: created.file.version, ...created.stats }];
  const firstPull = await phone.pull(id);
  for (const [edit, apply] of Object.entries(EDITS)) {
    clock.advance(300_000);
    data = apply(data);
    const r = await laptop.save(id, data);
    saves.push({ edit, version: r.file.version, ...r.stats });
  }
  const unchanged = await laptop.save(id, data);
  const lastPull = await phone.pull(id);
  return {
    saves,
    unchangedSave: { status: unchanged.status, uploadedBytes: unchanged.stats.uploadedBytes },
    phone: {
      firstPull: { version: firstPull.version, ...firstPull.stats },
      lastPull: { version: lastPull.version, ...lastPull.stats, matchesLaptop: lastPull.data.equals(data) },
    },
    versions: files.versions('ana', id).map(({ version, size, blocks, basedOn }) => ({ version, size, blocks, basedOn })),
  };
}

/**
 * Two editors save concurrently from the same base. The second save is
 * kept as a conflicted copy, never written over the first.
 */
export async function conflictScenario() {
  const { files, clock } = makeFiles();
  const anaLaptop = device(files, 'ana');
  const bobLaptop = device(files, 'bob');
  const base = Buffer.from('Agenda\n1. Budget\n2. Hiring\n'.repeat(400));
  const { file } = await anaLaptop.upload('agenda.txt', base);
  files.share('ana', file.id, 'bob', 'editor');
  files.share('ana', file.id, 'cara', 'viewer');
  await bobLaptop.pull(file.id);
  clock.advance(120_000);
  // Both edit version 1 while offline; bob reconnects first.
  const bobSave = await bobLaptop.save(file.id, Buffer.concat([base, Buffer.from('3. Bob: offsite dates\n')]));
  clock.advance(30_000);
  const anaSave = await anaLaptop.save(file.id, Buffer.concat([Buffer.from('DRAFT\n'), base]));
  // Ana catches up, then saves on top of bob's version: no conflict now.
  const pulled = await anaLaptop.pull(file.id);
  const merged = await anaLaptop.save(file.id, Buffer.concat([Buffer.from('DRAFT\n'), pulled.data]));
  let caraSave;
  try {
    files.commit('cara', file.id, { baseVersion: 3, blocks: [], size: 0 });
  } catch (err) {
    caraSave = { status: err.status, error: err.message };
  }
  return {
    bob: { status: bobSave.status, version: bobSave.file.version },
    ana: { status: anaSave.status, headStillBobs: anaSave.file.author === 'bob', conflictedCopy: anaSave.conflictedCopy.name, copyOf: anaSave.conflictedCopy.conflictOf },
    anaAfterPull: { pulledVersion: pulled.version, status: merged.status, version: merged.file.version, basedOn: files.versions('ana', file.id).at(-1).basedOn },
    caraSave,
    filesSeenByCara: files.list('cara').map((f) => `${f.name} (${f.role})`),
    versions: files.versions('ana', file.id).map(({ version, author, basedOn }) => ({ version, author, basedOn })),
  };
}

/** Which role may do what: the HTTP status each action gets (200 = allowed). */
export async function sharingScenario() {
  const { files } = makeFiles();
  const owner = device(files, 'ana');
  const { file } = await owner.upload('plan.md', Buffer.from('# Plan\n'.repeat(100)));
  files.share('ana', file.id, 'bob', 'editor');
  files.share('ana', file.id, 'cara', 'viewer');
  const head = () => files.describe('ana', file.id);
  const actions = {
    read: (u) => files.read(u, file.id),
    versions: (u) => files.versions(u, file.id),
    save: (u) => files.commit(u, file.id, { baseVersion: head().version, blocks: head().blocks.slice(0, 1), size: files.blocks.size(head().blocks[0]) }),
    share: (u) => files.share(u, file.id, 'dan', 'viewer'),
    readBlock: (u) => files.readBlock(u, head().blocks[0]),
  };
  const matrix = {};
  for (const user of ['ana', 'bob', 'cara', 'eve']) {
    matrix[`${user} (${user === 'ana' ? 'owner' : user === 'bob' ? 'editor' : user === 'cara' ? 'viewer' : 'no access'})`] = Object.fromEntries(
      Object.entries(actions).map(([name, run]) => {
        try {
          run(user);
          return [name, 200];
        } catch (err) {
          if (!(err instanceof StorageError)) throw err;
          return [name, err.status];
        }
      }),
    );
  }
  files.unshare('ana', file.id, 'cara');
  let afterRevoke;
  try {
    files.read('cara', file.id);
    afterRevoke = 200;
  } catch (err) {
    afterRevoke = err.status;
  }
  return { matrix, access: files.access('ana', file.id), caraReadAfterRevoke: afterRevoke };
}

/** Words for `pseudoText`. */
const WORDS = ['the', 'block', 'store', 'sync', 'file', 'version', 'hash', 'client', 'server', 'upload', 'share', 'conflict',
  'copy', 'delta', 'chunk', 'rolling', 'window', 'boundary', 'metadata', 'editor', 'viewer', 'owner', 'cache', 'disk'];

/**
 * Reproducible English-like text: seeded words, spaces, full stops and
 * newlines. Text has few distinct byte values, which is why chunking.js maps
 * bytes through BYTE_TABLE before hashing.
 * @param {number} words
 * @param {number} seed
 * @returns {Buffer}
 */
export function pseudoText(words, seed) {
  const rand = mulberry32(seed);
  const out = [];
  for (let i = 0; i < words; i++) {
    out.push(WORDS[Math.floor(rand() * WORDS.length)]);
    const r = rand();
    out.push(r < 0.08 ? '.\n' : r < 0.15 ? '. ' : ' ');
  }
  return Buffer.from(out.join(''));
}

/** CDC block lengths and hash prefixes of 20,000 words of text, so the chunker's output is pinned. */
export function splitSample() {
  return split(pseudoText(20_000, 5), DEFAULT_CHUNKING).map((b) => ({ length: b.length, sha256: sha256(b).slice(0, 16) }));
}

/** All golden files: name -> value. */
export async function all() {
  return {
    chunking: chunkingScenario(),
    split_sample: splitSample(),
    dedup: await dedupScenario(),
    delta_sync: await deltaSyncScenario(),
    conflicts: await conflictScenario(),
    sharing: await sharingScenario(),
    capacity: estimate(),
    ...(await driveAll()),
  };
}
