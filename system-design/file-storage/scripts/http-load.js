/**
 * A short real HTTP load run against the Drive API: the server on
 * 127.0.0.1 (port 0, so it never clashes with anything), N concurrent
 * clients, a few thousand requests. Each client uploads files through
 * resumable sessions into its own drive and a shared drive; some content
 * repeats (de-duplication), and some parts are cut off half-way by closing
 * the socket (a real dropped connection), after which the client asks for
 * the session's status and resumes. A watcher device long-polls the shared
 * drive and pulls its journal.
 *
 * It reports req/s and p50 / p95 / p99, which depend on the machine, and
 * checks only correctness: no unexpected status, every dropped part shows
 * as missing and is then accepted, every file downloads with the right
 * content hash, the watcher saw every shared change, and the counters in
 * /metrics add up.
 * @module http-load
 *
 * @author Animesh Kumar Dubey
 */

import { createHash } from 'node:crypto';
import http from 'node:http';
import { mulberry32, randomBytes } from '../src/errors.js';
import { contentHash } from '../src/files.js';
import { buildDrive } from '../src/index.js';
import { percentile } from '../src/metrics.js';
import { createServer } from '../src/service.js';

const sha = (b) => createHash('sha256').update(b).digest('hex');

/** Cuts downloaded bytes back into the uploaded blocks' sizes and hashes them. */
function splitLike(bytes, sizes) {
  const out = [];
  let o = 0;
  for (const n of sizes) {
    out.push(sha(bytes.subarray(o, o + n)));
    o += n;
  }
  return out;
}

/**
 * Sends half of a part's bytes and then closes the socket.
 * @returns {Promise<void>}
 */
function dropMidBody(base, path, user, bytes) {
  return new Promise((resolve) => {
    const req = http.request(`${base}${path}`, {
      method: 'PUT',
      headers: { 'x-user-id': user, 'content-type': 'application/octet-stream', 'content-length': bytes.length },
    });
    req.on('error', () => resolve());
    req.on('response', (res) => {
      res.resume();
      resolve();
    });
    req.write(bytes.subarray(0, bytes.length >> 1), () => setTimeout(() => {
      req.destroy();
      resolve();
    }, 5));
  });
}

/**
 * @param {{clients?: number, filesPerClient?: number, seed?: number}} [options]
 * @returns {Promise<object>} the report; `problems` lists every correctness failure
 */
export async function httpLoad({ clients = 16, filesPerClient = 20, seed = 11 } = {}) {
  const linkSeq = { n: 0 };
  const { files, drive, metrics } = buildDrive({ linkTokens: () => `link${++linkSeq.n}` });
  const server = createServer(files, { drive, metrics });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  const problems = [];
  const latencies = [];
  let requests = 0;
  const call = async (user, method, path, { json, bytes, expect = [200, 201] } = {}) => {
    const headers = { 'x-user-id': user };
    let body;
    if (json !== undefined) {
      headers['content-type'] = 'application/json';
      body = JSON.stringify(json);
    } else if (bytes !== undefined) {
      headers['content-type'] = 'application/octet-stream';
      body = bytes;
    }
    const t = performance.now();
    const res = await fetch(`${base}${path}`, { method, headers, body });
    const out = res.headers.get('content-type')?.startsWith('application/json') ? await res.json() : Buffer.from(await res.arrayBuffer());
    latencies.push(performance.now() - t);
    requests++;
    if (!expect.includes(res.status)) problems.push(`${method} ${path}: ${res.status} ${JSON.stringify(out).slice(0, 120)}`);
    return { status: res.status, body: out };
  };

  try {
    const users = Array.from({ length: clients }, (_, i) => `user${i}`);
    for (const u of users) await call(u, 'GET', '/drive/namespaces');
    const shared = (await call(users[0], 'POST', '/drive/namespaces', { json: { name: 'Load test' } })).body.id;
    for (const u of users.slice(1)) await call(users[0], 'PUT', `/drive/ns/${shared}/nodes/root/permissions/${u}`, { json: { role: 'editor' } });
    const startSeq = Number((await call(users[0], 'GET', `/drive/ns/${shared}/snapshot`)).body.cursor.split(':')[1]);

    // The watcher: long-poll the shared drive, pull its journal, until told to stop.
    const watcher = { cursor: `${shared}:${startSeq}`, created: new Set(), stop: false, polls: 0 };
    const watch = (async () => {
      while (!watcher.stop) {
        const r = await fetch(`${base}/drive/notify?cursor=${watcher.cursor}&timeoutMs=200`, { headers: { 'x-user-id': 'user0', 'x-device-id': 'watcher' } });
        watcher.polls++;
        const { changed } = await r.json();
        if (changed.length === 0) continue;
        for (let more = true; more; ) {
          const page = (await call('user0', 'GET', `/drive/journal?cursor=${watcher.cursor}`)).body;
          for (const e of page.entries) if (e.op === 'create' && e.node.type === 'file') watcher.created.add(e.node.id);
          watcher.cursor = page.cursor;
          more = page.hasMore;
        }
      }
    })();

    const started = performance.now();
    const requestsBefore = requests;
    const committed = []; // {user, ns, id, contentHash}
    let drops = 0;
    let dropsSeenMissing = 0;
    let parts = 0;
    let sharedCreates = 0;
    await Promise.all(users.map(async (user, ci) => {
      const rand = mulberry32(seed + ci);
      const own = `u.${user}`;
      const previous = [];
      for (let f = 0; f < filesPerClient; f++) {
        const ns = rand() < 0.5 ? shared : own;
        // Every fourth file repeats an earlier one of this client: its blocks are de-duplicated.
        const pieces = f % 4 === 3 && previous.length ? previous[Math.floor(rand() * previous.length)]
          : Array.from({ length: 2 + Math.floor(rand() * 5) }, (_, i) => randomBytes(4096 + Math.floor(rand() * 8192), seed * 1000 + ci * 100 + f * 10 + i));
        previous.push(pieces);
        const start = await call(user, 'POST', '/drive/uploads', {
          json: { ns, parentId: 'root', name: `f${f}.bin`, onConflict: 'rename', blocks: pieces.map((p) => ({ hash: sha(p), size: p.length })) },
        });
        const id = start.body.uploadId;
        for (const index of start.body.missing) {
          parts++;
          if (rand() < 0.1) {
            drops++;
            await dropMidBody(base, `/drive/uploads/${id}/parts/${index}`, user, pieces[index]);
            const status = await call(user, 'GET', `/drive/uploads/${id}`);
            if (status.body.missing.includes(index)) dropsSeenMissing++;
            else problems.push(`part ${index} of ${id} counted as received after a dropped connection`);
          }
          await call(user, 'PUT', `/drive/uploads/${id}/parts/${index}`, { bytes: pieces[index] });
        }
        const done = await call(user, 'POST', `/drive/uploads/${id}/commit`);
        const blocks = pieces.map(sha);
        if (done.body.file?.contentHash !== contentHash(blocks)) problems.push(`commit of ${id}: wrong content hash`);
        committed.push({ user, ns, id: done.body.file.id, contentHash: contentHash(blocks), size: pieces.reduce((s, p) => s + p.length, 0), sizes: pieces.map((p) => p.length) });
        if (ns === shared) sharedCreates++;
      }
    }));

    // Every file downloads with the right bytes.
    await Promise.all(users.map(async (user) => {
      for (const c of committed.filter((x) => x.user === user)) {
        const r = await call(c.user, 'GET', `/drive/ns/${c.ns}/nodes/${c.id}/content`);
        if (r.status !== 200 || r.body.length !== c.size || contentHash(splitLike(r.body, c.sizes)) !== c.contentHash) problems.push(`download ${c.ns}/${c.id}: ${r.status}, ${r.body.length} bytes`);
      }
    }));

    const seconds = (performance.now() - started) / 1000;
    const timedRequests = requests - requestsBefore;

    // The watcher catches up, then stops.
    const deadline = Date.now() + 5000;
    while (watcher.created.size < sharedCreates && Date.now() < deadline) await new Promise((r) => setTimeout(r, 20));
    watcher.stop = true;
    await watch;
    if (watcher.created.size !== sharedCreates) problems.push(`watcher saw ${watcher.created.size} shared files, ${sharedCreates} were created`);

    const text = (await (await fetch(`${base}/metrics`)).text());
    const metric = (re) => Number(text.match(re)?.[1] ?? 0);
    const createdMetric = metric(/^drive_uploads_total\{result="created"\} (\d+)$/m);
    if (createdMetric !== committed.length) problems.push(`/metrics counts ${createdMetric} uploads, ${committed.length} were committed`);
    const storedParts = metric(/^drive_upload_parts_total\{result="stored"\} (\d+)$/m);
    if (storedParts !== parts) problems.push(`/metrics counts ${storedParts} stored parts, ${parts} were sent whole`);
    if (dropsSeenMissing !== drops) problems.push(`${drops} drops, ${dropsSeenMissing} seen as missing`);
    return {
      clients,
      requests,
      files: committed.length,
      partsSent: parts,
      droppedParts: drops,
      dedupMiB: Math.round(metric(/^drive_upload_bytes_total\{kind="deduplicated"\} (\d+)$/m) / 1048576 * 100) / 100,
      seconds: Math.round(seconds * 1000) / 1000,
      reqPerSec: Math.round(timedRequests / seconds),
      p50Ms: Math.round(percentile(latencies, 50) * 100) / 100,
      p95Ms: Math.round(percentile(latencies, 95) * 100) / 100,
      p99Ms: Math.round(percentile(latencies, 99) * 100) / 100,
      watcherSaw: watcher.created.size,
      sharedCreates,
      metricsUploads: createdMetric,
      clientAborts: metric(/^http_client_aborts_total\{route="upload_part"\} (\d+)$/m),
      problems,
    };
  } finally {
    server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
  }
}
