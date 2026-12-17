/**
 * Deterministic load simulation on a virtual clock (`make load-test`, pinned
 * by tests/regression/golden/load_test.json).
 *
 * It drives the REAL code: DriveService (upload sessions, commits,
 * conflicted copies, journals, quotas, garbage collection), MetadataCluster
 * (routing, followers, read-your-writes reads, namespace moves and
 * rebalancing), Notifier (long polls with coalescing) and a
 * DurableBlockStore (6+3 erasure coding over 12 racks, one rack fails
 * mid-run). It models only what one process cannot have:
 *
 *   - time on each metadata node: a FIFO queue with exponential service
 *     times; an operation that would wait longer than `nodeTimeoutMs` is
 *     refused at once (load shedding) and the client retries with
 *     exponential backoff and full jitter;
 *   - the network: a round trip per metadata call, and block transfers at
 *     the client's bandwidth, some of which drop part-way (the client then
 *     asks for the session's status and resumes);
 *   - follower replication lag.
 *
 * Workload: users with Zipf-skewed activity (a few upload a lot), two
 * devices each; a hot shared folder with hundreds of members; new files,
 * edits (new versions that share most blocks) and copies (fully
 * de-duplicated); some uploads abandoned half-way.
 *
 * Each block's payload is a few real bytes (so SHA-256, de-duplication,
 * erasure coding and verification are real) standing for a 4 MiB block in
 * the byte counts.
 * @module simulation
 *
 * @author Animesh Kumar Dubey
 */

import { createHash } from 'node:crypto';
import { ManualClock } from './clock.js';
import { DriveService, userNamespace } from './drive.js';
import { DurableBlockStore } from './durability.js';
import { StorageError, mulberry32 } from './errors.js';
import { contentHash } from './files.js';
import { MetadataCluster } from './metadata.js';
import { Registry, percentile } from './metrics.js';
import { ROOT } from './namespace.js';
import { Notifier } from './notify.js';
import { QuotaService } from './quota.js';

/**
 * Samples ranks 0..n-1 with P(rank k) proportional to 1 / (k+1)^s.
 * @param {number} n @param {number} s @param {() => number} rand
 * @returns {() => number}
 */
export function zipfSampler(n, s, rand) {
  const cdf = new Float64Array(n);
  let total = 0;
  for (let k = 0; k < n; k++) {
    total += 1 / (k + 1) ** s;
    cdf[k] = total;
  }
  return () => {
    const u = rand() * total;
    let lo = 0;
    let hi = n - 1;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (cdf[mid] < u) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  };
}

/** A binary min-heap of events ordered by (time, insertion order). */
export class EventQueue {
  #heap = [];
  #seq = 0;

  get size() {
    return this.#heap.length;
  }

  /** @param {number} t @param {() => void} fn @returns {{cancelled: boolean}} */
  push(t, fn) {
    const e = { t, s: this.#seq++, fn, cancelled: false };
    const h = this.#heap;
    h.push(e);
    for (let i = h.length - 1; i > 0; ) {
      const p = (i - 1) >> 1;
      if (h[p].t < e.t || (h[p].t === e.t && h[p].s < e.s)) break;
      [h[p], h[i]] = [h[i], h[p]];
      i = p;
    }
    return e;
  }

  /** @returns {object|undefined} the earliest event */
  pop() {
    const h = this.#heap;
    if (h.length === 0) return undefined;
    const top = h[0];
    const last = h.pop();
    if (h.length > 0) {
      h[0] = last;
      for (let i = 0; ; ) {
        const l = 2 * i + 1;
        const r = l + 1;
        let m = i;
        const less = (a, b) => h[a].t < h[b].t || (h[a].t === h[b].t && h[a].s < h[b].s);
        if (l < h.length && less(l, m)) m = l;
        if (r < h.length && less(r, m)) m = r;
        if (m === i) break;
        [h[m], h[i]] = [h[i], h[m]];
        i = m;
      }
    }
    return top;
  }
}

/** The modelled deployment and traffic. */
export const WORKLOAD = Object.freeze({
  seed: 2026,
  users: 2000,
  devicesPerUser: 2,
  zipfS: 0.8, // user activity skew
  hotMembers: 400, // members of the hot shared folder
  hotShare: 0.5, // share of a member's uploads that go to the hot folder
  hotSeedFiles: 100,
  uploadsPerSec: 100,
  durationSec: 20,
  editShare: 0.3,
  copyShare: 0.15,
  meanNewBlocks: 3,
  blockMiB: 4, // what one simulated block stands for
  payloadBytes: 48, // real bytes per simulated block
  clientMbps: 40,
  dropRate: 0.03, // per block transfer
  abandonRate: 0.02, // uploads the client gives up on
  rttMs: 20,
  opMs: { start: 1.0, status: 0.5, commit: 2.0, journal: 0.4, perEntry: 0.02 },
  nodeTimeoutMs: 200,
  followers: 2,
  replLagMs: 30,
  retry: { baseMs: 200, capMs: 5000 },
  pollTimeoutMs: 60_000,
  journalLimit: 500,
  uploadTtlSec: 6,
  gcGraceSec: 3,
  gcEverySec: 2,
  racks: 12,
  failRack: 'r3',
  failRackAtSec: 10,
  rebalanceAtSec: 5,
  moveMs: 200,
});

/** The configurations compared. */
export const CONFIGS = Object.freeze([
  { name: 'poll every 30 s', mode: 'poll', pollMs: 30_000, shards: 4, reads: 'primary', coalesceMs: 0, rebalance: false },
  { name: 'long-poll', mode: 'longpoll', shards: 4, reads: 'primary', coalesceMs: 0, rebalance: false },
  { name: 'long-poll + follower reads', mode: 'longpoll', shards: 4, reads: 'follower', coalesceMs: 0, rebalance: false },
  { name: 'long-poll + followers + coalescing + rebalance', mode: 'longpoll', shards: 4, reads: 'follower', coalesceMs: 1000, rebalance: true },
]);

const r1 = (x) => Math.round(x * 10) / 10;
const r2 = (x) => Math.round(x * 100) / 100;

/**
 * Runs one configuration.
 * @param {object} config one of CONFIGS
 * @param {object} [workload]
 * @returns {object} the row for the results table
 */
export function simulate(config, workload = WORKLOAD) {
  const w = workload;
  const rand = mulberry32(w.seed); // traffic: the same for every config
  const svcRand = mulberry32(w.seed + 1); // service times
  const netRand = mulberry32(w.seed + 2); // transfers, drops, jitter
  const clock = new ManualClock(Date.UTC(2026, 6, 1));
  const t0 = clock.now();
  const endT = t0 + w.durationSec * 1000;
  // Devices keep syncing a while after the last upload starts, so every change is seen.
  const syncUntil = endT + Math.max(config.pollMs ?? 0, 15_000);
  const q = new EventQueue();
  const at = (t, fn) => q.push(t, fn);
  const timers = { setTimeout: (fn, ms) => at(clock.now() + ms, fn), clearTimeout: (e) => { e.cancelled = true; } };

  // -- the system under test ---------------------------------------------------------
  const blocks = new DurableBlockStore({ scheme: 'ec', k: 6, m: 3, racks: w.racks, nodesPerRack: 2, clock });
  const cluster = new MetadataCluster({ shards: config.shards, followers: w.followers, replication: 'manual', clock, blocks, journalLimit: 1e9 });
  // Notifications are fed from the replicated log when reads go to
  // followers, so a woken device always finds its entry on a follower.
  const replicatedHead = (ns) => {
    const shard = cluster.shards.get(cluster.shardFor(ns));
    return Math.min(...shard.followers.map((f) => f.applied.get(ns) ?? 0));
  };
  const notifier = new Notifier({
    head: config.reads === 'follower' ? replicatedHead : (ns) => cluster.get(ns).seq, clock, timers,
    coalesceMs: config.coalesceMs, jitter: config.jitter ?? 0.5, rand: mulberry32(w.seed + 3),
  });
  let uploadSeq = 0;
  const drive = new DriveService({
    clock, blocks, cluster, notifier, quota: new QuotaService({ defaultLimit: 1e12 }), metrics: new Registry(),
    uploadIds: () => `up${++uploadSeq}`, linkTokens: () => 'unused', uploadTtlMs: w.uploadTtlSec * 1000, gcGraceMs: w.gcGraceSec * 1000,
  });

  // -- payloads ------------------------------------------------------------------------
  let blockSeq = 0;
  const payload = new Map(); // hash -> bytes
  const freshBlock = () => {
    const id = ++blockSeq;
    const bytes = Buffer.concat([createHash('sha256').update(`a${id}`).digest(), createHash('sha256').update(`b${id}`).digest()]).subarray(0, w.payloadBytes);
    const hash = createHash('sha256').update(bytes).digest('hex');
    payload.set(hash, bytes);
    return hash;
  };
  const geometric = (mean) => 1 + Math.floor(Math.log(1 - rand()) / Math.log(1 - 1 / mean));

  // -- users, devices, namespaces ----------------------------------------------------------
  const users = Array.from({ length: w.users }, (_, i) => `u${i}`);
  for (const u of users) drive.ensureUser(u);
  const shuffled = [...users];
  for (let i = shuffled.length - 1; i > 0; i--) {
    const j = Math.floor(rand() * (i + 1));
    [shuffled[i], shuffled[j]] = [shuffled[j], shuffled[i]];
  }
  const members = new Set(shuffled.slice(0, w.hotMembers));
  const admin = shuffled[0];
  const hot = drive.createSharedDrive(admin, 'Launch').id;
  for (const u of members) if (u !== admin) drive.share(admin, hot, ROOT, u, 'editor');
  const expected = new Map(); // `${ns}/${fileId}#${version}` -> content hash the client sent
  for (let i = 0; i < w.hotSeedFiles; i++) {
    const bl = Array.from({ length: geometric(w.meanNewBlocks) }, freshBlock);
    for (const h of bl) blocks.put(payload.get(h));
    const r = cluster.write(hot, (n) => n.createFile(ROOT, `seed-${i}.doc`, { blocks: bl, size: bl.length * w.payloadBytes, by: admin }));
    drive.quota.adjust(admin, r.bytesAdded);
    expected.set(`${hot}/${r.node.id}#1`, contentHash(bl));
  }
  cluster.replicate();
  const zipf = zipfSampler(w.users, w.zipfS, rand);
  const devices = [];
  for (const u of users) {
    for (let k = 0; k < w.devicesPerUser; k++) {
      const subs = [userNamespace(u), ...(members.has(u) ? [hot] : [])];
      const d = { id: `${u}/d${k}`, user: u, cursors: new Map(), views: new Map(), lastWrite: new Map(), busy: false };
      for (const ns of subs) {
        d.cursors.set(ns, cluster.get(ns).seq);
        d.views.set(ns, new Map(cluster.get(ns).snapshot().filter((x) => x.type === 'file').map((x) => [x.id, { version: x.version, blocks: x.blocks }])));
      }
      devices.push(d);
    }
  }
  const devicesOf = (u) => devices.slice(users.indexOf(u) * w.devicesPerUser, (users.indexOf(u) + 1) * w.devicesPerUser);

  // -- metadata nodes as queues ---------------------------------------------------------------
  const nodeState = new Map();
  const shardOps = new Map([...cluster.shards.keys()].map((s) => [s, 0]));
  const c = { ops: 0, shed: 0, retries: 0, journalReads: 0, uploadsStarted: 0, commits: 0, conflicts: 0, abandoned: 0, drops: 0, uploadedBlocks: 0, dedupBlocks: 0, wastedBlocks: 0, moves503: 0, restarts: 0 };
  const submit = (nodeId, serviceMs, onDone, onShed) => {
    const now = clock.now();
    let n = nodeState.get(nodeId);
    if (!n) nodeState.set(nodeId, (n = { freeAt: 0, ops: 0 }));
    const arrive = now + w.rttMs / 2;
    const start = Math.max(arrive, n.freeAt);
    c.ops++;
    if (start - arrive > w.nodeTimeoutMs) {
      c.shed++;
      at(arrive + w.rttMs / 2, onShed);
      return;
    }
    const svc = -Math.log(1 - svcRand()) * serviceMs;
    n.freeAt = start + svc;
    n.ops++;
    const shard = nodeId.split('/')[0];
    shardOps.set(shard, shardOps.get(shard) + 1);
    at(n.freeAt + w.rttMs / 2, onDone);
  };
  const backoff = (attempt) => netRand() * Math.min(w.retry.capMs, w.retry.baseMs * 2 ** attempt);
  /** Runs `call` on a node of `ns` (primary unless pick says otherwise), retrying sheds and 503s. */
  const metaCall = (ns, serviceMs, call, { pick = () => cluster.shards.get(cluster.shardFor(ns)).primary, attempt = 0 } = {}) => {
    const retry = () => {
      c.retries++;
      at(clock.now() + backoff(attempt + 1), () => metaCall(ns, serviceMs, call, { pick, attempt: attempt + 1 }));
    };
    const nodeId = pick();
    submit(nodeId, serviceMs, () => {
      try {
        call(nodeId);
      } catch (err) {
        if (err instanceof StorageError && err.status === 503) {
          c.moves503++;
          retry();
        } else throw err;
      }
    }, retry);
  };

  // -- sync: journal pulls, latency samples ---------------------------------------------------------
  const commitAt = new Map(); // `${ns}:${seq}` -> {t, device}
  const latencies = [];
  const pullNamespace = (d, ns, minSeq, done) => {
    const after = d.cursors.get(ns);
    const head = cluster.get(ns).seq;
    if (head <= after) return done();
    const entries = Math.min(head - after, w.journalLimit);
    metaCall(ns, w.opMs.journal + w.opMs.perEntry * entries, (nodeId) => {
      c.journalReads++;
      const page = cluster.readJournalFrom(nodeId, ns, d.cursors.get(ns), { limit: w.journalLimit });
      const view = d.views.get(ns);
      for (const e of page.entries) {
        const origin = commitAt.get(`${ns}:${e.seq}`);
        if (origin && origin.device !== d.id) latencies.push(clock.now() - origin.t);
        if (e.node.type === 'file' && e.op !== 'delete' && !e.node.trashed) view.set(e.node.id, { version: e.node.version, blocks: e.node.blocks });
      }
      d.cursors.set(ns, Math.max(d.cursors.get(ns), page.seq));
      if (page.hasMore) pullNamespace(d, ns, minSeq, done);
      else done();
    }, { pick: () => cluster.pickReader(ns, { minSeq: Math.max(minSeq, d.cursors.get(ns), d.lastWrite.get(ns) ?? 0), policy: config.reads }) });
  };
  const pullAll = (d, list, minSeqs, done) => {
    const next = (i) => (i >= list.length ? done() : pullNamespace(d, list[i], minSeqs.get(list[i]) ?? 0, () => next(i + 1)));
    next(0);
  };
  const subscribe = (d) => {
    if (clock.now() >= syncUntil) return;
    notifier.subscribe({
      cursors: d.cursors, timeoutMs: w.pollTimeoutMs * (0.9 + 0.2 * netRand()), device: d.id,
      onChange: ({ changed }) => {
        if (changed.length === 0) return at(clock.now() + w.rttMs, () => subscribe(d));
        const heads = new Map(changed.map((ns) => [ns, notifier.head(ns)]));
        // The signal reaches the device half a round trip later.
        at(clock.now() + w.rttMs / 2, () => pullAll(d, changed, heads, () => subscribe(d)));
      },
    });
  };
  const poll = (d) => {
    if (clock.now() >= syncUntil) return;
    pullAll(d, [...d.cursors.keys()], new Map(), () => {});
    at(clock.now() + config.pollMs, () => poll(d));
  };
  for (const d of devices) {
    if (config.mode === 'poll') at(t0 + netRand() * config.pollMs, () => poll(d));
    else at(t0, () => subscribe(d));
  }

  // -- uploads ---------------------------------------------------------------------------------------
  const transferMs = (w.blockMiB * 8 * 1.048576) / w.clientMbps * 1000; // 4 MiB at 40 Mbps ~ 839 ms
  const startUpload = (d) => {
    const ns = members.has(d.user) && rand() < w.hotShare ? hot : userNamespace(d.user);
    const view = d.views.get(ns);
    const r = rand();
    let input;
    if (r < w.editShare && view.size > 0) {
      const ids = [...view.keys()];
      const fileId = ids[Math.floor(rand() * ids.length)];
      const base = view.get(fileId);
      const bl = [...base.blocks];
      bl[Math.floor(rand() * bl.length)] = freshBlock(); // one block changed
      input = { ns, fileId, baseVersion: base.version, blocks: bl };
    } else if (r < w.editShare + w.copyShare) {
      const source = d.views.get(members.has(d.user) ? hot : ns);
      const ids = [...source.keys()];
      const bl = ids.length ? [...source.get(ids[Math.floor(rand() * ids.length)]).blocks] : [freshBlock()];
      input = { ns, parentId: ROOT, name: `copy-${uploadSeq + 1}.bin`, blocks: bl, onConflict: 'rename' };
    } else {
      input = { ns, parentId: ROOT, name: `file-${uploadSeq + 1}.bin`, blocks: Array.from({ length: Math.min(16, geometric(w.meanNewBlocks)) }, freshBlock), onConflict: 'rename' };
    }
    const abandon = rand() < w.abandonRate;
    c.uploadsStarted++;
    runUpload(d, ns, input, abandon);
  };
  const runUpload = (d, ns, input, abandon) => {
    const hashes = input.blocks;
    metaCall(ns, w.opMs.start, () => {
      const status = drive.startUpload(d.user, { ...input, blocks: hashes.map((h) => ({ hash: h, size: w.payloadBytes })) });
      c.dedupBlocks += status.parts.filter((p) => p.present).length;
      const stopAfter = abandon ? Math.floor(netRand() * status.missing.length) : Infinity;
      let sent = 0;
      const sendNext = (missing) => {
        if (missing.length === 0) return commit();
        if (sent >= stopAfter) {
          c.abandoned++;
          return undefined; // the client is gone; the session will expire
        }
        const index = missing[0];
        const dur = transferMs * (0.75 + 0.5 * netRand());
        if (netRand() < w.dropRate) {
          // Connection dropped part-way: those bytes are wasted. Back off, ask what arrived, resume.
          const frac = netRand();
          c.drops++;
          c.wastedBlocks += frac;
          at(clock.now() + dur * frac + backoff(1), () => metaCall(ns, w.opMs.status, () => sendNext(drive.uploadStatus(d.user, status.uploadId).missing)));
          return undefined;
        }
        at(clock.now() + dur, () => {
          drive.putPart(d.user, status.uploadId, index, payload.get(hashes[index]));
          c.uploadedBlocks++;
          sent++;
          sendNext(missing.slice(1));
        });
        return undefined;
      };
      const commit = () => metaCall(ns, w.opMs.commit, () => {
        let res;
        try {
          res = drive.commitUpload(d.user, status.uploadId);
        } catch (err) {
          if (!(err instanceof StorageError && err.status === 410)) throw err;
          // The session expired while the commit kept being shed: start
          // again. Blocks this user sent are still stored (grace period),
          // so the new session finds them present and nothing is re-sent.
          c.restarts++;
          return runUpload(d, ns, input, false);
        }
        if (res.status === 'unchanged') return;
        c.commits++;
        const file = res.conflictedCopy ?? res.file;
        if (res.status === 'conflict') c.conflicts++;
        expected.set(`${ns}/${file.id}#${file.version}`, contentHash(hashes));
        commitAt.set(`${ns}:${res.seq}`, { t: clock.now(), device: d.id });
        d.views.get(ns).set(file.id, { version: file.version, blocks: hashes });
        d.lastWrite.set(ns, res.seq);
        const seq = res.seq;
        at(clock.now() + w.replLagMs, () => {
          cluster.replicate({ ns, upTo: seq });
          notifier.publish(ns, seq);
        });
      });
      sendNext(status.missing);
    });
  };
  for (let t = t0; ; ) {
    t += (-Math.log(1 - rand()) * 1000) / w.uploadsPerSec;
    if (t >= endT) break;
    const u = users[zipf()];
    const d = devicesOf(u)[Math.floor(rand() * w.devicesPerUser)];
    at(t, () => startUpload(d));
  }

  // -- background jobs and failures -----------------------------------------------------------------
  for (let t = t0 + w.gcEverySec * 1000; t < endT; t += w.gcEverySec * 1000) at(t, () => drive.collectGarbage());
  at(t0 + w.failRackAtSec * 1000, () => blocks.failRack(w.failRack));
  let moves = [];
  if (config.rebalance) {
    at(t0 + w.rebalanceAtSec * 1000, () => {
      moves = cluster.planRebalance({ load: new Map(cluster.namespaceOps) });
      for (const m of moves) {
        cluster.beginMove(m.ns);
        at(clock.now() + w.moveMs, () => cluster.finishMove(m.ns, m.to));
      }
    });
  }

  // -- run ---------------------------------------------------------------------------------------------
  let events = 0;
  const horizon = endT + 120_000;
  for (let e = q.pop(); e; e = q.pop()) {
    if (e.cancelled) continue;
    if (e.t > horizon) break;
    clock.set(Math.max(clock.now(), e.t));
    events++;
    e.fn();
  }

  // -- after the run: expire, collect, repair, verify ----------------------------------------------
  clock.set(Math.max(clock.now(), endT) + w.uploadTtlSec * 1000 + 1);
  drive.collectGarbage(); // abandoned sessions expire
  clock.advance(w.gcGraceSec * 1000 + 1);
  drive.collectGarbage(); // their blocks are collected after the grace period
  const repair = blocks.repair();
  let files = 0;
  let versions = 0;
  let lostFiles = 0;
  let corruptedFiles = 0;
  const referenced = new Set();
  for (const ns of cluster.namespaceIds()) {
    const n = cluster.get(ns);
    for (const node of n.nodes.values()) {
      if (node.type !== 'file') continue;
      files++;
      for (const v of node.versions) {
        versions++;
        for (const h of v.blocks) referenced.add(h);
        const data = v.blocks.map((h) => blocks.get(h));
        if (data.some((x) => !x)) lostFiles++;
        else if (v.contentHash !== expected.get(`${ns}/${node.id}#${v.version}`) || data.some((x, i) => createHash('sha256').update(x).digest('hex') !== v.blocks[i])) corruptedFiles++;
      }
    }
  }
  const orphanBlocks = blocks.stats().blocks - referenced.size;
  let quotaMismatches = 0;
  const usedByOwner = new Map();
  for (const ns of cluster.namespaceIds()) {
    const n = cluster.get(ns);
    usedByOwner.set(n.owner, (usedByOwner.get(n.owner) ?? 0) + n.bytesUsed);
  }
  for (const [u, a] of drive.quota.accounts()) if (a.used !== (usedByOwner.get(u) ?? 0) || a.reserved !== 0) quotaMismatches++;

  const shardLoads = [...shardOps.values()];
  const meanShard = shardLoads.reduce((a, b) => a + b, 0) / shardLoads.length;
  const busiest = Math.max(...[...nodeState.values()].map((n) => n.ops));
  const mib = (blocksCount) => blocksCount * w.blockMiB;
  return {
    config: config.name,
    uploadsStarted: c.uploadsStarted,
    commits: c.commits,
    commitsPerSec: r1(c.commits / w.durationSec),
    conflictedCopies: c.conflicts,
    abandoned: c.abandoned,
    restartedAfterExpiry: c.restarts,
    expiredSessions: drive.stats.expired,
    droppedTransfers: c.drops,
    uploadedMiB: Math.round(mib(c.uploadedBlocks)),
    deduplicatedMiB: Math.round(mib(c.dedupBlocks)),
    dedupPct: r1((100 * c.dedupBlocks) / (c.dedupBlocks + c.uploadedBlocks)),
    wastedMiB: Math.round(mib(c.wastedBlocks)),
    journalReadsPerSec: Math.round(c.journalReads / w.durationSec),
    shedPct: r2((100 * c.shed) / c.ops),
    retries: c.retries,
    notifyToPullP50Ms: Math.round(percentile(latencies, 50)),
    notifyToPullP95Ms: Math.round(percentile(latencies, 95)),
    notifyToPullP99Ms: Math.round(percentile(latencies, 99)),
    samples: latencies.length,
    busiestNodeOpsPerSec: Math.round(busiest / w.durationSec),
    shardLoadMaxOverMean: r2(Math.max(...shardLoads) / meanShard),
    primaryFallbacks: cluster.primaryFallbacks,
    namespacesMoved: moves.length,
    writesRefusedDuringMoves: c.moves503,
    files,
    versions,
    lostFiles,
    corruptedFiles,
    orphanBlocks,
    quotaMismatches,
    openSessions: drive.openUploads(),
    blocksCollected: blocks.collected,
    rackFailed: w.failRack,
    fragmentsRepaired: repair.fragmentsRepaired,
    events,
  };
}

/** Runs every configuration. @returns {{workload: object, results: object[]}} */
export function runAll(workload = WORKLOAD) {
  return { workload: { ...workload }, results: CONFIGS.map((c) => simulate(c, workload)) };
}
