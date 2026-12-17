/**
 * Deterministic scenarios of the Drive-scale part of the lesson (golden
 * files drive_*.json, durability.json, metadata_sharding.json,
 * consistency.json, capacity_at_scale.json, load_test.json). Same rules as
 * scenarios.js: a manual clock, counter ids, seeded data, no sockets.
 * @module drive-scenarios
 *
 * @author Animesh Kumar Dubey
 */

import { BlockStore, sha256 } from '../src/blockstore.js';
import { scaleEstimate } from '../src/capacity.js';
import { ManualClock } from '../src/clock.js';
import { DriveService } from '../src/drive.js';
import { DriveClient, LocalDriveTransport, withDroppedParts } from '../src/drive-client.js';
import { DurableBlockStore, durabilityMath } from '../src/durability.js';
import { StorageError, counterIds, mulberry32, randomBytes } from '../src/errors.js';
import { MetadataCluster } from '../src/metadata.js';
import { ROOT } from '../src/namespace.js';
import { Notifier } from '../src/notify.js';
import { QuotaService } from '../src/quota.js';
import { runAll } from '../src/simulation.js';
/** 2026-03-02 09:00:00 UTC, as in scenarios.js (kept here to avoid an import cycle). */
const START_MS = Date.UTC(2026, 2, 2, 9, 0, 0);

/**
 * A Drive service on a manual clock with predictable ids.
 * @param {object} [options] extra DriveService options (and `shards`, `replication`)
 * @returns {{drive: DriveService, clock: ManualClock, blocks: object}}
 */
export function makeDrive({ shards = 4, replication = 'sync', blocks, ...options } = {}) {
  const clock = new ManualClock(START_MS);
  const store = blocks ?? new BlockStore({ clock });
  const cluster = new MetadataCluster({ shards, clock, blocks: store, replication });
  const drive = new DriveService({ clock, blocks: store, cluster, uploadIds: counterIds('up'), linkTokens: counterIds('link-'), ...options });
  return { drive, clock, blocks: store };
}

/** Splits bytes into fixed pieces (the scenarios do not need CDC). */
export function pieces(data, size = 4096) {
  const out = [];
  for (let o = 0; o < data.length; o += size) out.push(data.subarray(o, o + size));
  return out;
}

/**
 * A whole upload, in process: start, send the missing parts, commit.
 * @returns {{start: object, result: object, sent: number}}
 */
export function uploadNow(drive, user, input, parts) {
  const start = drive.startUpload(user, { ...input, blocks: parts.map((p) => ({ hash: sha256(p), size: p.length })) });
  let sent = 0;
  for (const i of start.missing) {
    drive.putPart(user, start.uploadId, i, parts[i]);
    sent += parts[i].length;
  }
  return { start, result: drive.commitUpload(user, start.uploadId), sent };
}

const statusOf = (fn) => {
  try {
    fn();
    return 200;
  } catch (err) {
    if (!(err instanceof StorageError)) throw err;
    return err.status;
  }
};

/**
 * The versioned tree: folders, metadata-only moves and renames, unique paths
 * under concurrent creates, the journal.
 */
export function treeScenario() {
  const { drive, blocks } = makeDrive();
  const ns = drive.ensureUser('ana');
  const projects = drive.mkdir('ana', ns, ROOT, 'Projects');
  const archive = drive.mkdir('ana', ns, ROOT, 'Archive');
  for (let i = 0; i < 50; i++) uploadNow(drive, 'ana', { ns, parentId: projects.id, name: `doc-${i}.txt` }, pieces(randomBytes(6000, 100 + i)));
  const before = { blocks: blocks.stats().blocks, puts: blocks.stats().puts, seq: drive.cluster.get(ns).seq };
  const renamed = drive.move('ana', ns, projects.id, { name: 'Projects 2026' });
  const moved = drive.move('ana', ns, projects.id, { parentId: archive.id });
  const after = { blocks: blocks.stats().blocks, puts: blocks.stats().puts, seq: drive.cluster.get(ns).seq };
  const someFile = drive.list('ana', ns, projects.id)[0];

  // Two clients create "report.pdf" in one folder at the same time.
  const data = pieces(randomBytes(3000, 7));
  const first = uploadNow(drive, 'ana', { ns, parentId: archive.id, name: 'report.pdf' }, data).result;
  const failing = drive.startUpload('ana', { ns, parentId: archive.id, name: 'Report.PDF', blocks: data.map((p) => ({ hash: sha256(p), size: p.length })) });
  const secondStatus = statusOf(() => drive.commitUpload('ana', failing.uploadId));
  drive.abortUpload('ana', failing.uploadId);
  const third = uploadNow(drive, 'ana', { ns, parentId: archive.id, name: 'report.pdf', onConflict: 'rename' }, data);

  const journal = drive.journal('ana', `${ns}:0`, { limit: 2000 });
  const ops = {};
  for (const e of journal.entries) ops[e.op] = (ops[e.op] ?? 0) + 1;
  return {
    filesInFolder: 50,
    renameAndMove: {
      journalEntries: after.seq - before.seq,
      blocksWritten: after.puts - before.puts,
      blocksStored: { before: before.blocks, after: after.blocks },
      folderPathAfter: drive.stat('ana', ns, projects.id).path,
      revAfter: moved.rev,
      renameRev: renamed.rev,
      childPathAfter: drive.stat('ana', ns, someFile.id).path,
    },
    concurrentCreates: {
      first: first.file.name,
      secondCaseOnlyDifferent: secondStatus,
      thirdWithRename: third.result.file.name,
      deduplicatedBytesOfThird: third.start.deduplicatedBytes,
    },
    cycle: statusOf(() => drive.move('ana', ns, archive.id, { parentId: projects.id })),
    staleIfRev: statusOf(() => drive.move('ana', ns, projects.id, { name: 'x', ifRev: 1 })),
    caseOnlyRename: drive.move('ana', ns, first.file.id, { name: 'Report.pdf' }).name,
    journal: { entries: journal.entries.length, cursor: journal.cursor, ops },
  };
}

/** Resumable upload: drops, resume, idempotent commit, expiry, grace-period GC, de-duplication rules. */
export function resumableScenario() {
  const { drive, clock, blocks } = makeDrive({ uploadTtlMs: 3_600_000, gcGraceMs: 600_000 });
  const ns = drive.ensureUser('ana');
  drive.ensureUser('bob');
  drive.ensureUser('eve');
  const parts = pieces(randomBytes(8 * 4096, 21));
  const start = drive.startUpload('ana', { ns, parentId: ROOT, name: 'video.mp4', blocks: parts.map((p) => ({ hash: sha256(p), size: p.length })) });
  const steps = [{ step: 'start', missing: start.missing.length, offsets: start.parts.map((p) => p.offset) }];
  // Parts 0-2 arrive; the connection drops while part 3 is on the way.
  for (const i of [0, 1, 2]) drive.putPart('ana', start.uploadId, i, parts[i]);
  const afterDrop = drive.uploadStatus('ana', start.uploadId);
  steps.push({ step: 'connection dropped during part 3', receivedBytes: afterDrop.receivedBytes, resumeFrom: afterDrop.missing[0] });
  const duplicate = drive.putPart('ana', start.uploadId, 2, parts[2]); // the client was not sure part 2 arrived
  const corrupt = Buffer.from(parts[3]);
  corrupt[0] ^= 1;
  const corruptStatus = statusOf(() => drive.putPart('ana', start.uploadId, 3, corrupt));
  const early = statusOf(() => drive.commitUpload('ana', start.uploadId));
  for (const i of afterDrop.missing) drive.putPart('ana', start.uploadId, i, parts[i]);
  const commit = drive.commitUpload('ana', start.uploadId);
  const retried = drive.commitUpload('ana', start.uploadId);
  steps.push({ step: 'resumed and committed', status: commit.status, cursor: commit.cursor });

  // De-duplication: who may skip sending blocks that are already stored?
  const again = drive.startUpload('ana', { ns, parentId: ROOT, name: 'video copy.mp4', blocks: parts.map((p) => ({ hash: sha256(p), size: p.length })) });
  drive.share('ana', ns, ROOT, 'bob', 'viewer');
  const bobNs = drive.ensureUser('bob');
  const bob = drive.startUpload('bob', { ns: bobNs, parentId: ROOT, name: 'video.mp4', blocks: parts.map((p) => ({ hash: sha256(p), size: p.length })) });
  const eve = drive.startUpload('eve', { ns: 'u.eve', parentId: ROOT, name: 'guess.mp4', blocks: parts.map((p) => ({ hash: sha256(p), size: p.length })) });
  drive.abortUpload('ana', again.uploadId);
  drive.abortUpload('bob', bob.uploadId);
  drive.abortUpload('eve', eve.uploadId);

  // An upload abandoned half-way: expiry, then collection after the grace period.
  const orphan = pieces(randomBytes(4 * 4096, 22));
  const lost = drive.startUpload('ana', { ns, parentId: ROOT, name: 'abandoned.iso', blocks: orphan.map((p) => ({ hash: sha256(p), size: p.length })) });
  drive.putPart('ana', lost.uploadId, 0, orphan[0]);
  drive.putPart('ana', lost.uploadId, 1, orphan[1]);
  const gc = [];
  const note = (label) => gc.push({ at: label, openSessions: drive.openUploads(), blocks: blocks.stats().blocks, quotaReserved: drive.quota.get('ana').reserved });
  note('2 of 4 parts sent');
  clock.advance(30 * 60_000);
  drive.collectGarbage();
  note('after 30 min (session still open)');
  clock.advance(31 * 60_000);
  drive.collectGarbage();
  note('after 61 min (session expired, blocks in grace period)');
  clock.advance(11 * 60_000);
  drive.collectGarbage();
  note('after 72 min (grace period over)');
  return {
    parts: parts.length,
    steps,
    duplicatePart: duplicate,
    corruptPartStatus: corruptStatus,
    commitWithMissingPartsStatus: early,
    retriedCommitSameResult: JSON.stringify(retried) === JSON.stringify(commit),
    dedup: {
      sameUserAgain: { deduplicatedBytes: again.deduplicatedBytes, missing: again.missing.length },
      memberWhoCanRead: { deduplicatedBytes: bob.deduplicatedBytes, missing: bob.missing.length },
      strangerWhoKnowsTheHashes: { deduplicatedBytes: eve.deduplicatedBytes, missing: eve.missing.length },
    },
    garbageCollection: gc,
    expiredSessions: drive.stats.expired,
    quota: drive.quota.get('ana'),
  };
}

/** Replication against erasure coding on 12 racks: overhead, rack failures, repair. */
export function durabilityScenario() {
  const out = { racks: 12, nodesPerRack: 2, blocks: 300, blockBytes: 6144, schemes: [] };
  for (const scheme of ['replication', 'ec']) {
    const row = { scheme: scheme === 'ec' ? 'erasure 6+3' : 'replication x3' };
    const store = new DurableBlockStore({ scheme, racks: 12, nodesPerRack: 2, clock: new ManualClock(START_MS) });
    const hashes = Array.from({ length: 300 }, (_, i) => store.put(randomBytes(6144, 500 + i)).hash);
    const s = store.stats();
    Object.assign(row, { rawBytes: s.rawBytes, overhead: s.overhead });
    const lostAfter = [];
    for (const n of [1, 2, 3, 4]) {
      const trial = new DurableBlockStore({ scheme, racks: 12, nodesPerRack: 2, clock: new ManualClock(START_MS) });
      for (let i = 0; i < 300; i++) trial.put(randomBytes(6144, 500 + i));
      for (let r = 0; r < n; r++) trial.failRack(`r${r * 3}`);
      lostAfter.push({ racksLost: n, blocksLost: hashes.filter((h) => trial.get(h) === null).length });
    }
    row.lostAfterRackFailures = lostAfter;
    store.failRack('r0');
    const degraded = hashes.filter((h) => store.get(h) !== null).length;
    const repair = store.repair();
    store.corrupt(hashes[0], 1);
    const readable = store.get(hashes[0]) !== null;
    const scrub = store.repair();
    Object.assign(row, {
      oneRackLost: { readable: degraded, ...repair },
      bitRot: { readableBeforeScrub: readable, corruptFragmentsSeen: store.corruptFragmentsSeen, repairedByScrub: scrub.fragmentsRepaired },
    });
    out.schemes.push(row);
  }
  out.atScale = durabilityMath({ diskTB: 16 });
  return out;
}

/** Namespaces on shards: spread, adding a shard, rebalancing around a hot namespace. */
export function shardingScenario() {
  const clock = new ManualClock(START_MS);
  const blocks = new BlockStore({ clock });
  const cluster = new MetadataCluster({ shards: 8, clock, blocks });
  const ids = Array.from({ length: 4000 }, (_, i) => `u.user${i}`);
  for (const ns of ids) cluster.create(ns, { kind: 'user', owner: ns.slice(2) });
  cluster.create('s1', { kind: 'shared', owner: 'user0' });
  const perShard = [...cluster.shards.values()].map((s) => s.namespaces.size);
  const moved = cluster.addShard('m8');
  // Load: Zipf-skewed users, plus one shared drive as busy as 600 users.
  const rand = mulberry32(5);
  const load = new Map(ids.map((ns, i) => [ns, Math.round(100 / (1 + i) ** 0.6 + rand() * 3)]));
  load.set('s1', 3000);
  const beforeLoad = [...cluster.shardLoad(load).values()];
  const plan = cluster.planRebalance({ load, maxOverMean: 1.1, maxMoves: 1000 });
  for (const m of plan) cluster.moveNamespace(m.ns, m.to);
  const afterLoad = [...cluster.shardLoad(load).values()];
  const mean = (a) => a.reduce((x, y) => x + y, 0) / a.length;
  const hotShard = cluster.shardFor('s1');
  return {
    namespaces: ids.length + 1,
    shards: 8,
    namespacesPerShard: { min: Math.min(...perShard), max: Math.max(...perShard) },
    addShard: { moved, movedPct: Math.round((1000 * moved) / (ids.length + 1)) / 10, idealPct: Math.round(1000 / 9) / 10 },
    rebalance: {
      maxOverMeanBefore: Math.round((100 * Math.max(...beforeLoad)) / mean(beforeLoad)) / 100,
      maxOverMeanAfter: Math.round((100 * Math.max(...afterLoad)) / mean(afterLoad)) / 100,
      moves: plan.length,
      hotNamespaceMoved: plan.some((m) => m.ns === 's1'),
      namespacesSharingTheHotShard: cluster.shards.get(hotShard).namespaces.size - 1,
      hotShardLoad: cluster.shardLoad(load).get(hotShard),
      meanLoad: Math.round(mean(afterLoad)),
    },
  };
}

/** Strong vs weaker choices, and the anomalies the weaker ones allow. */
export function consistencyScenario() {
  // Read-your-writes on followers.
  const { drive } = makeDrive({ replication: 'manual' });
  const ns = drive.ensureUser('ana');
  drive.cluster.replicate();
  const r = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'a.txt' }, [Buffer.from('hello')]).result;
  const stale = drive.journal('ana', `${ns}:0`, { policy: 'any' });
  const ryw = drive.journal('ana', `${ns}:0`, { policy: 'follower', minSeq: r.seq });
  drive.cluster.replicate();
  const later = drive.journal('ana', `${ns}:0`, { policy: 'follower', minSeq: r.seq });

  // Path uniqueness: client A creates plan.md; client B checks a lagging
  // follower, sees no plan.md and creates it too. Only the unique index on
  // the primary stops the duplicate.
  const { drive: d2 } = makeDrive({ replication: 'manual' });
  const ns2 = d2.ensureUser('ana');
  d2.cluster.replicate();
  const a = statusOf(() => d2.mkdir('ana', ns2, ROOT, 'plan.md'));
  const followerView = d2.journal('ana', `${ns2}:0`, { policy: 'any' });
  const bSawIt = followerView.entries.some((e) => e.node?.name === 'plan.md');
  const b = statusOf(() => d2.mkdir('ana', ns2, ROOT, 'plan.md'));
  const named = d2.list('ana', ns2, ROOT).filter((c) => c.name === 'plan.md').length;

  // Quota: check-then-charge against reserve-on-start.
  const quota = new QuotaService({ defaultLimit: 100 });
  const naiveBoth = [quota.naiveCheck('ana', 60), quota.naiveCheck('ana', 60)];
  const reserved = [statusOf(() => quota.reserve('ana', 60, 'up1')), statusOf(() => quota.reserve('ana', 60, 'up2'))];

  // Lost update: two saves from version 1.
  const { drive: d3 } = makeDrive();
  const ns3 = d3.ensureUser('ana');
  d3.share('ana', ns3, ROOT, 'bob', 'editor');
  const f = uploadNow(d3, 'ana', { ns: ns3, parentId: ROOT, name: 'notes.txt' }, [Buffer.from('v1')]).result.file;
  const bobSave = uploadNow(d3, 'bob', { ns: ns3, fileId: f.id, baseVersion: 1 }, [Buffer.from('v1 + bob')]).result;
  const anaSave = uploadNow(d3, 'ana', { ns: ns3, fileId: f.id, baseVersion: 1 }, [Buffer.from('v1 + ana')]).result;
  return {
    readYourWrites: {
      anyFollower: { entries: stale.entries.length, servedBy: stale.servedBy },
      followerWithMinSeq: { entries: ryw.entries.length, servedBy: ryw.servedBy },
      afterReplication: { entries: later.entries.length, servedBy: later.servedBy },
      primaryFallbacks: drive.cluster.primaryFallbacks,
    },
    pathUniqueness: { clientA: a, followerShowedPlanMdToB: bSawIt, clientBOnPrimary: b, filesNamedPlanMd: named },
    quota: { limit: 100, naiveCheckBothPass: naiveBoth, reserveStatuses: reserved, usedPlusReserved: quota.get('ana').reserved },
    lostUpdate: { bob: bobSave.status, ana: anaSave.status, copy: anaSave.conflictedCopy.name, headAuthor: anaSave.file.author },
  };
}

/** Long polls and coalescing, offline edits, an expired cursor. */
export async function syncScenario() {
  // Coalescing: 20 changes in 2 s, one device long-polling.
  const signals = {};
  for (const coalesceMs of [0, 1000]) {
    const clock = new ManualClock(START_MS);
    const pending = [];
    const timers = { setTimeout: (fn, ms) => pending.push({ t: clock.now() + ms, fn }) && pending.at(-1), clearTimeout: (e) => { e.fn = () => {}; } };
    let head = 0;
    const notifier = new Notifier({ head: () => head, clock, timers, coalesceMs, jitter: 0 });
    let cursor = 0;
    let pulls = 0;
    const listen = () => notifier.subscribe({ cursors: new Map([['s1', cursor]]), timeoutMs: 60_000, device: 'phone', onChange: (r) => {
      if (r.changed.length) {
        pulls++;
        cursor = head;
      }
      listen();
    } });
    listen();
    for (let i = 0; i < 20; i++) {
      clock.set(START_MS + i * 100);
      for (const p of pending.filter((x) => x.t <= clock.now())) {
        pending.splice(pending.indexOf(p), 1);
        p.fn();
      }
      head++;
      notifier.publish('s1', head);
    }
    clock.set(START_MS + 10_000);
    for (const p of pending.filter((x) => x.t <= clock.now())) p.fn();
    signals[coalesceMs ? `coalesce ${coalesceMs} ms` : 'no coalescing'] = { changes: 20, pulls, caughtUp: cursor === head };
  }

  // Offline edits on a laptop while a colleague edits the same file.
  const { drive } = makeDrive();
  const team = drive.createSharedDrive('ana', 'Team').id;
  drive.share('ana', team, ROOT, 'bob', 'editor');
  const laptop = new DriveClient({ transport: withDroppedParts(new LocalDriveTransport(drive, 'ana'), (i, n) => i === 0 && n === 1), sleep: async () => {}, rand: mulberry32(1) });
  const bob = new DriveClient({ transport: new LocalDriveTransport(drive, 'bob'), sleep: async () => {}, rand: mulberry32(2) });
  await laptop.start();
  await bob.start();
  const doc = Buffer.from('Quarterly plan\n'.repeat(2000));
  const first = await laptop.upload(team, ROOT, 'plan.txt', doc);
  await laptop.sync();
  await bob.sync();
  laptop.goOffline();
  const queued = await laptop.save(team, first.file.id, Buffer.concat([doc, Buffer.from('laptop: offline edit\n')]));
  const newFile = await laptop.upload(team, ROOT, 'plan.txt', Buffer.from('a different file, same name'));
  const bobSave = await bob.save(team, first.file.id, Buffer.concat([Buffer.from('bob: '), doc]));
  const replayed = await laptop.goOnline();
  await bob.sync();
  const names = bob.nodes(team).filter((n) => n.type === 'file').map((n) => n.name).sort();

  // A device offline so long that its cursor was compacted away.
  const { drive: d2 } = makeDrive();
  const ns = d2.ensureUser('ana');
  for (let i = 0; i < 30; i++) d2.mkdir('ana', ns, ROOT, `folder ${i}`);
  d2.cluster.get(ns).compact(21);
  const expired = statusOf(() => d2.journal('ana', `${ns}:5`));
  const fresh = d2.snapshot('ana', ns);
  return {
    coalescing: signals,
    offline: {
      queued: [queued.status, newFile.status],
      bobSaved: bobSave.status,
      replayed: replayed.map((r) => r.status),
      filesBobSees: names,
      droppedPartsResumed: laptop.stats.resumes,
    },
    expiredCursor: { status: expired, resyncNodes: fresh.nodes.length, resyncCursor: fresh.cursor },
  };
}

/** Roles, inheritance down a folder tree, links, revocation, block reads. */
export function aclScenario() {
  const { drive } = makeDrive();
  const ns = drive.ensureUser('ana');
  const eng = drive.mkdir('ana', ns, ROOT, 'Engineering');
  const specs = drive.mkdir('ana', ns, eng.id, 'Specs');
  const file = uploadNow(drive, 'ana', { ns, parentId: specs.id, name: 'design.md' }, [Buffer.from('# Design\n'.repeat(200))]).result.file;
  drive.share('ana', ns, eng.id, 'bob', 'editor'); // on the parent folder: inherited
  drive.share('ana', ns, specs.id, 'cara', 'commenter');
  drive.share('ana', ns, file.id, 'dan', 'viewer'); // on the file only
  const link = drive.createLink('ana', ns, specs.id, 'viewer');
  const hash = file.blocks[0];
  const tree = drive.stat('ana', ns, file.id).path;
  const actions = {
    read: (u, o) => drive.stat(u, ns, file.id, o),
    readBlock: (u, o) => drive.readBlock(u, ns, file.id, hash, o),
    comment: (u, o) => drive.comment(u, ns, file.id, 'looks good', o),
    rename: (u) => drive.move(u, ns, file.id, { name: `design-${u}.md` }),
    share: (u) => drive.share(u, ns, file.id, 'erin', 'viewer'),
    listParent: (u, o) => drive.list(u, ns, specs.id, o),
    sync: (u) => drive.journal(u, `${ns}:0`),
  };
  const who = { 'ana (owner)': ['ana'], 'bob (editor on Engineering)': ['bob'], 'cara (commenter on Specs)': ['cara'], 'dan (viewer on the file)': ['dan'], 'link holder (viewer link on Specs)': [null, { link: link.token }], 'eve (no access)': ['eve'] };
  const matrix = {};
  for (const [label, [u, o]] of Object.entries(who)) {
    matrix[label] = Object.fromEntries(Object.entries(actions).map(([name, fn]) => [name, statusOf(() => fn(u, o))]));
  }
  const otherHash = sha256(Buffer.from('a block from another file'));
  const blockOfAnotherFile = statusOf(() => drive.readBlock('dan', ns, file.id, otherHash));
  drive.unshare('ana', ns, eng.id, 'bob');
  const bobAfterRevoke = statusOf(() => drive.readBlock('bob', ns, file.id, hash));
  drive.removeLink('ana', link.token);
  const linkAfterRemove = statusOf(() => drive.stat(null, ns, file.id, { link: link.token }));
  return {
    tree,
    grants: drive.grants('ana', ns, file.id),
    matrix,
    blockOfAnotherFile,
    bobReadBlockAfterRevoke: bobAfterRevoke,
    linkAfterRemove,
  };
}

/** Trash, version retention and quota accounting. */
export function retentionScenario() {
  const day = 86_400_000;
  const { drive, clock, blocks } = makeDrive({ retention: { maxVersions: 3, versionMs: 30 * day, trashMs: 30 * day }, gcGraceMs: 0, quota: new QuotaService({ defaultLimit: 200_000 }) });
  const ns = drive.ensureUser('ana');
  const rows = [];
  const note = (step) => rows.push({ step, used: drive.quota.get('ana').used, blocks: blocks.stats().blocks });
  const base = randomBytes(40_000, 31);
  const f = uploadNow(drive, 'ana', { ns, parentId: ROOT, name: 'budget.xlsx' }, pieces(base)).result.file;
  note('upload 40,000 B');
  for (let v = 2; v <= 5; v++) {
    clock.advance(day);
    const edited = Buffer.from(base);
    edited.fill(v, 0, 10);
    uploadNow(drive, 'ana', { ns, fileId: f.id, baseVersion: v - 1 }, pieces(edited));
  }
  note('4 edits (5 versions of 40,000 B)');
  const tooBig = statusOf(() => drive.startUpload('ana', { ns, parentId: ROOT, name: 'big.iso', blocks: Array.from({ length: 25 }, (_, i) => ({ hash: sha256(Buffer.from(`x${i}`)), size: 4096 })) }));
  const s = drive.sweep();
  drive.collectGarbage();
  note('retention keeps 3 versions');
  drive.trash('ana', ns, f.id);
  note('moved to the trash (still counted)');
  const restored = drive.restore('ana', ns, f.id).name;
  drive.trash('ana', ns, f.id);
  clock.advance(31 * day);
  const s2 = drive.sweep();
  drive.collectGarbage();
  note('31 days in the trash: purged');
  return { quotaLimit: 200_000, rows, uploadOverQuota: tooBig, firstSweep: s, restoredName: restored, secondSweep: s2, versionsKept: 3 };
}

/** All Drive golden files: name -> value. */
export async function driveAll() {
  return {
    drive_tree: treeScenario(),
    drive_resumable_upload: resumableScenario(),
    drive_sharing: aclScenario(),
    drive_retention: retentionScenario(),
    drive_sync: await syncScenario(),
    durability: durabilityScenario(),
    metadata_sharding: shardingScenario(),
    consistency: consistencyScenario(),
    capacity_at_scale: scaleEstimate(),
    load_test: runAll(),
  };
}
