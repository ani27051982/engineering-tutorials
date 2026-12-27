/**
 * Integration: the real service on a 127.0.0.1 node:http server. A small
 * "player" reads the HLS playlists, picks renditions with the ABR
 * controller and fetches segments through two edge PoPs; byte ranges,
 * HEAD and the error statuses are checked on the wire.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import net from 'node:net';
import { after, before, describe, it } from 'node:test';
import { AbrController } from '../../src/abr.js';
import { ManualClock } from '../../src/clock.js';
import { parsePlaylist } from '../../src/hls.js';
import { buildApp } from '../../src/index.js';
import { segmentBytes } from '../../src/segmenter.js';
import { createServer } from '../../src/service.js';
import { START_MS } from '../../scripts/scenarios.js';

async function startServer(options = {}) {
  const app = buildApp({ clock: new ManualClock(START_MS), edgeCapacityBytes: 32 * 2 ** 20, ...options });
  const server = createServer(app);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  const upload = (body, headers = { 'content-type': 'application/json' }) =>
    fetch(`${base}/videos`, { method: 'POST', headers, body: typeof body === 'string' ? body : JSON.stringify(body) });
  const get = (path, headers = {}, method = 'GET') => fetch(`${base}${path}`, { headers, method });
  return { app, base, upload, get, close: () => new Promise((resolve) => server.close(resolve)) };
}

describe('video streaming over HTTP', () => {
  let s;
  let id;
  before(async () => {
    s = await startServer();
    const r = await s.upload({ title: 'Demo', width: 1280, height: 720, durationMs: 10_000 });
    assert.equal(r.status, 202);
    id = (await r.json()).id;
    assert.equal(r.headers.get('location'), `/videos/${id}`);
  });
  after(() => s.close());

  it('plays the video like an HLS player: master, media playlists, segments', async () => {
    const masterRes = await s.get(`/videos/${id}/master.m3u8`);
    assert.equal(masterRes.headers.get('content-type'), 'application/vnd.apple.mpegurl');
    const master = parsePlaylist(await masterRes.text());
    assert.deepEqual(master.variants.map((v) => `${v.width}x${v.height}`), ['426x240', '640x360', '854x480', '1280x720']);
    // The player picks renditions per segment; the network model is
    // scripted (no wall-clock timing): fast, then slow.
    const abr = new AbrController({ renditions: master.variants.map((v) => ({ name: v.uri.split('/')[0], bandwidth: v.bandwidth })), upSwitchBufferMs: 0 });
    const networkKbps = [8000, 8000, 900];
    let current = null;
    const fetched = [];
    for (let i = 0; i < 3; i++) {
      current = abr.choose({ bufferMs: 4000 * i + 6000, current });
      const name = abr.renditions[current].name;
      const media = parsePlaylist(await (await s.get(`/videos/${id}/${name}/index.m3u8`)).text());
      assert.equal(media.endList, true);
      const res = await s.get(`/videos/${id}/${name}/${media.segments[i].uri}`);
      assert.equal(res.status, 200);
      assert.equal(res.headers.get('content-type'), 'video/mp2t');
      const body = Buffer.from(await res.arrayBuffer());
      assert.equal(body.length, Number(res.headers.get('content-length')));
      assert.deepEqual(body, segmentBytes(id, name, i, body.length));
      abr.estimator.sample(networkKbps[i]);
      fetched.push(name);
    }
    assert.deepEqual(fetched, ['240p', '360p', '480p']);
    // fast EWMA = 0.5 x 900 + 0.5 x 8000 = 4450 kbps; 0.85 x 4450 still carries 720p.
    assert.equal(abr.estimator.estimate(), 4450);
    current = abr.choose({ bufferMs: 20_000, current });
    assert.equal(abr.renditions[current].name, '720p');
    // Two more slow segments: the estimate falls to 1787.5 kbps and the
    // player drops straight from 720p to 360p (not one rung at a time).
    abr.estimator.sample(900);
    abr.estimator.sample(900);
    assert.equal(abr.renditions[abr.choose({ bufferMs: 20_000, current })].name, '360p');
  });

  it('caches segments at the edge and in the shield', async () => {
    const path = `/videos/${id}/720p/segment-1.ts`;
    const first = await s.get(path, { 'x-edge-pop': 'pop-1' });
    assert.deepEqual([first.headers.get('x-cache'), first.headers.get('x-served-by')], ['MISS', 'origin']);
    await first.arrayBuffer();
    const again = await s.get(path, { 'x-edge-pop': 'pop-1' });
    assert.deepEqual([again.headers.get('x-cache'), again.headers.get('x-served-by')], ['HIT', 'edge']);
    await again.arrayBuffer();
    const otherPop = await s.get(path, { 'x-edge-pop': 'pop-2' });
    assert.equal(otherPop.headers.get('x-served-by'), 'shield');
    await otherPop.arrayBuffer();
    assert.match(again.headers.get('cache-control'), /immutable/);
    const stats = await (await s.get('/cdn/stats')).json();
    assert.ok(stats.edges['pop-1'].hits >= 1);
    assert.ok(stats.shield.hits >= 1);
  });

  it('answers byte ranges with 206, 416 and Content-Range', async () => {
    const path = `/videos/${id}/240p/segment-0.ts`;
    const whole = Buffer.from(await (await s.get(path)).arrayBuffer());
    const size = whole.length;
    const part = await s.get(path, { range: 'bytes=100-199' });
    assert.equal(part.status, 206);
    assert.equal(part.headers.get('content-range'), `bytes 100-199/${size}`);
    assert.deepEqual(Buffer.from(await part.arrayBuffer()), whole.subarray(100, 200));
    const tail = await s.get(path, { range: 'bytes=-50' });
    assert.equal(tail.headers.get('content-range'), `bytes ${size - 50}-${size - 1}/${size}`);
    assert.deepEqual(Buffer.from(await tail.arrayBuffer()), whole.subarray(size - 50));
    const open = await s.get(path, { range: `bytes=${size - 10}-` });
    assert.equal(Number(open.headers.get('content-length')), 10);
    await open.arrayBuffer();
    const bad = await s.get(path, { range: `bytes=${size}-` });
    assert.equal(bad.status, 416);
    assert.equal(bad.headers.get('content-range'), `bytes */${size}`);
    await bad.arrayBuffer();
    const multi = await s.get(path, { range: 'bytes=0-1,5-6' });
    assert.equal(multi.status, 200);
    assert.equal(Number(multi.headers.get('content-length')), size);
    await multi.arrayBuffer();
  });

  it('supports HEAD with the same headers and no body', async () => {
    const res = await s.get(`/videos/${id}/240p/segment-0.ts`, { range: 'bytes=0-9' }, 'HEAD');
    assert.equal(res.status, 206);
    assert.equal(res.headers.get('content-length'), '10');
    assert.equal(res.headers.get('accept-ranges'), 'bytes');
    assert.equal((await res.arrayBuffer()).byteLength, 0);
  });

  it('reports status while transcoding and serves only finished renditions', async () => {
    const lazy = await startServer({ autoTranscode: false });
    try {
      const r = await lazy.upload({ title: 'Queued', width: 854, height: 480, durationMs: 4000 });
      const { id: vid, status } = await r.json();
      assert.equal(status, 'processing');
      assert.equal((await lazy.get(`/videos/${vid}/master.m3u8`)).status, 404);
      lazy.app.pipeline.runNext();
      const master = await lazy.get(`/videos/${vid}/master.m3u8`);
      assert.equal(master.headers.get('cache-control'), 'no-cache');
      assert.equal(parsePlaylist(await master.text()).variants.length, 1);
      assert.equal((await lazy.get(`/videos/${vid}/360p/index.m3u8`)).status, 404);
      lazy.app.pipeline.runUntilIdle();
      const done = await (await lazy.get(`/videos/${vid}`)).json();
      assert.equal(done.status, 'ready');
      assert.equal((await lazy.get(`/videos/${vid}/master.m3u8`)).headers.get('cache-control'), 'public, max-age=3600');
    } finally {
      await lazy.close();
    }
  });

  it('maps bad requests to the right status codes', async () => {
    assert.equal((await s.upload('{nope')).status, 400);
    assert.equal((await s.upload({ title: 'x', width: 320, height: 180, durationMs: 1000 })).status, 400);
    assert.equal((await s.upload({ title: 'x' }, { 'content-type': 'text/plain' })).status, 415);
    assert.equal((await s.upload({ title: 'x'.repeat(10_000) })).status, 413);
    assert.equal((await s.get('/videos')).status, 405);
    assert.equal((await s.get('/videos/v404')).status, 404);
    assert.equal((await s.get(`/videos/${id}/240p/segment-99.ts`)).status, 404);
    assert.equal((await s.get(`/videos/${id}/240p/segment-0.ts`, { 'x-edge-pop': 'mars' })).status, 400);
    assert.equal((await s.get(`/videos/${id}/240p/other.ts`)).status, 404);
    assert.equal((await fetch(`${s.base}/videos/${id}`, { method: 'DELETE' })).status, 405);
    assert.equal((await s.get('/videos/%E0%A4%A')).status, 400);
    assert.equal((await (await s.get('/health')).json()).status, 'ok');
  });

  it('answers 400 to a request target that is not a URL', async () => {
    // fetch cleans up odd targets, so this writes the request line itself.
    const { hostname, port } = new URL(s.base);
    const answer = await new Promise((resolve, reject) => {
      const socket = net.connect(port, hostname, () => socket.write('GET // HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n'));
      let text = '';
      socket.on('data', (d) => { text += d; });
      socket.on('error', reject);
      socket.on('close', () => resolve(text));
    });
    assert.match(answer, /^HTTP\/1\.1 400 /);
    assert.match(answer, /bad request target/);
  });
});
