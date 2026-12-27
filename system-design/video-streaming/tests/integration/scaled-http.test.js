/**
 * Integration: the YouTube style endpoints on a real 127.0.0.1 server
 * (port 0). A resumable upload is interrupted and resumed with HEAD, a
 * chunk at the wrong offset gets 409 with the real offset, views are
 * reported and aggregated, the feed and up next are read, a video is
 * taken down, and /metrics plus the request-id log lines are checked.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { after, before, describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { buildApp } from '../../src/index.js';
import { createLogger } from '../../src/log.js';
import { PROMETHEUS_CONTENT_TYPE } from '../../src/metrics.js';
import { createServer } from '../../src/service.js';
import { START_MS } from '../../scripts/scenarios.js';

const META = { title: 'Pasta', width: 1280, height: 720, durationMs: 90_000, channel: 'cooking', category: 'food' };
const file = Buffer.from(Array.from({ length: 50_000 }, (_, i) => (i * 13 + 7) % 256));
const PART = 'application/offset+octet-stream';

describe('YouTube style API over HTTP', () => {
  let base;
  let server;
  let app;
  const lines = [];
  before(async () => {
    const clock = new ManualClock(START_MS);
    let n = 0;
    app = buildApp({ clock, edgeCapacityBytes: 16 * 2 ** 20, adminToken: 'admin-secret', logger: createLogger({ clock, sink: (l) => lines.push(JSON.parse(l)) }) });
    server = createServer(app, { requestIds: () => `gen-${++n}` });
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    base = `http://127.0.0.1:${server.address().port}`;
  });
  after(() => new Promise((resolve) => server.close(resolve)));

  const json = (method, path, body, headers = {}) => fetch(`${base}${path}`, { method, headers: { 'content-type': 'application/json', ...headers }, body: JSON.stringify(body) });
  const patch = (path, offset, chunk, headers = {}) => fetch(`${base}${path}`, { method: 'PATCH', headers: { 'content-type': PART, 'upload-offset': String(offset), ...headers }, body: chunk });

  let videoId;
  it('uploads in chunks, survives a lost response, resumes with HEAD', async () => {
    const created = await json('POST', '/uploads', { ...META, sizeBytes: file.length });
    assert.equal(created.status, 201);
    const location = created.headers.get('location');
    assert.equal(created.headers.get('upload-offset'), '0');
    assert.equal(created.headers.get('upload-length'), String(file.length));

    assert.equal((await patch(location, 0, file.subarray(0, 20_000))).status, 204);
    // The response to the next chunk is "lost": the client does not know whether it arrived.
    await patch(location, 20_000, file.subarray(20_000, 40_000));
    const head = await fetch(`${base}${location}`, { method: 'HEAD' });
    assert.equal(head.status, 200);
    assert.equal(head.headers.get('upload-offset'), '40000');
    assert.equal(head.headers.get('cache-control'), 'no-store');

    // A chunk from the wrong place is refused, and the reply says where to continue.
    const wrong = await patch(location, 30_000, file.subarray(30_000, 35_000));
    assert.equal(wrong.status, 409);
    assert.equal(wrong.headers.get('upload-offset'), '40000');
    assert.deepEqual(await wrong.json(), { error: 'offset mismatch: the server has 40000 bytes', offset: 40_000 });

    const bad = await patch(location, 40_000, file.subarray(40_000), { 'upload-checksum': `sha256 ${createHash('sha256').update('x').digest('base64')}` });
    assert.equal(bad.status, 460);

    const last = await patch(location, 40_000, file.subarray(40_000), { 'upload-checksum': `sha256 ${createHash('sha256').update(file.subarray(40_000)).digest('base64')}` });
    assert.equal(last.status, 201);
    const video = await last.json();
    videoId = video.id;
    assert.equal(last.headers.get('location'), `/videos/${videoId}`);
    assert.deepEqual([video.status, video.publishState, video.channel], ['ready', 'ready', 'cooking']);

    const again = await patch(location, 40_000, file.subarray(40_000));
    assert.equal(again.status, 201, 'a retried last chunk returns the same video');
    assert.equal((await again.json()).id, videoId);

    const wrongType = await fetch(`${base}${location}`, { method: 'PATCH', headers: { 'content-type': 'application/octet-stream', 'upload-offset': '0' }, body: 'x' });
    assert.equal(wrongType.status, 415);
  });

  it('reports views, shows them after aggregation and exactly on request', async () => {
    for (const [userId, eventId] of [['ann', 'e1'], ['ann', 'e1'], ['ann', 'e2'], ['bob', 'e3']]) {
      const r = await json('POST', `/videos/${videoId}/views`, { userId, watchMs: 45_000, eventId });
      assert.equal(r.status, 202);
    }
    assert.equal((await (await fetch(`${base}/videos/${videoId}`)).json()).views, 0);
    const strong = await (await fetch(`${base}/videos/${videoId}?consistency=strong`)).json();
    assert.deepEqual([strong.views, strong.viewsConsistency], [2, 'strong']);
    app.aggregateViews();
    assert.equal((await (await fetch(`${base}/videos/${videoId}`)).json()).views, 2);
    assert.equal((await json('POST', `/videos/${videoId}/views`, { userId: 'bad user', watchMs: 1 })).status, 400);
  });

  it('serves the home feed and up next', async () => {
    const other = await (await json('POST', '/videos', { ...META, title: 'Risotto' })).json();
    const music = await (await json('POST', '/videos', { ...META, title: 'Song', channel: 'music', category: 'music' })).json();
    assert.equal((await fetch(`${base}/users/ann/subscriptions/cooking`, { method: 'PUT' })).status, 204);
    const feed = await (await fetch(`${base}/feed?user=ann`)).json();
    assert.deepEqual(feed.items.map((i) => i.videoId), [other.id, music.id], 'ann already watched the first video');
    assert.equal(feed.degraded, false);
    const next = await (await fetch(`${base}/videos/${videoId}/next?user=ann`)).json();
    assert.equal(next.items[0].videoId, other.id);
    assert.equal(next.items[0].reason, 'same_channel');
    assert.equal((await fetch(`${base}/feed`)).status, 400);
  });

  it('takes a video down: 403 without the token, then 451 on playback', async () => {
    assert.equal((await json('POST', `/videos/${videoId}/takedown`, {})).status, 403);
    const r = await json('POST', `/videos/${videoId}/takedown`, {}, { 'x-admin-token': 'admin-secret' });
    assert.equal(r.status, 200);
    assert.equal((await r.json()).publishState, 'blocked');
    assert.equal((await fetch(`${base}/videos/${videoId}/master.m3u8`)).status, 451);
    assert.equal((await fetch(`${base}/videos/${videoId}/240p/segment-0.ts`)).status, 451);
  });

  it('blocks the file of the video that was taken down, and lets it in again after a reinstatement', async () => {
    const send = async () => {
      const { headers } = await json('POST', '/uploads', { ...META, sizeBytes: file.length });
      return patch(headers.get('location'), 0, file);
    };
    const blocked = await send();
    assert.equal(blocked.status, 201);
    const copy = await blocked.json();
    assert.equal(copy.publishState, 'blocked');
    assert.equal((await fetch(`${base}/videos/${copy.id}/master.m3u8`)).status, 451);
    assert.match(await (await fetch(`${base}/metrics`)).text(), /^blocked_fingerprints 1$/m);
    assert.equal((await json('POST', `/videos/${videoId}/reinstate`, {})).status, 403);
    assert.equal((await fetch(`${base}/videos/${videoId}/reinstate`)).status, 405);
    const r = await (await json('POST', `/videos/${videoId}/reinstate`, {}, { 'x-admin-token': 'admin-secret' })).json();
    assert.deepEqual([r.publishState, r.contentBlocked, r.liveCopies], ['ready', false, []]);
    assert.equal((await fetch(`${base}/videos/${videoId}/master.m3u8`)).status, 200);
    assert.equal((await (await send()).json()).publishState, 'ready');
  });

  it('exposes Prometheus metrics with bounded route labels', async () => {
    const r = await fetch(`${base}/metrics`);
    assert.equal(r.headers.get('content-type'), PROMETHEUS_CONTENT_TYPE);
    const text = await r.text();
    assert.match(text, /http_requests_total\{route="upload_patch",status="409"\} 1/);
    assert.match(text, /upload_chunks_total\{result="duplicate"\} 1/);
    assert.match(text, /video_views_total\{result="duplicate_event"\} 1/);
    assert.match(text, /publish_transitions_total\{to="blocked"\} 2/);
    assert.match(text, /cdn_hit_ratio\{tier="edge"\}/);
    assert.doesNotMatch(text, new RegExp(`route="[^"]*${videoId}`), 'no video id in a label');
  });

  it('echoes X-Request-Id and logs one line per request with it', async () => {
    const r = await fetch(`${base}/health`, { headers: { 'x-request-id': 'trace-abc' } });
    assert.equal(r.headers.get('x-request-id'), 'trace-abc');
    const generated = await fetch(`${base}/health`, { headers: { 'x-request-id': 'bad id with spaces' } });
    assert.match(generated.headers.get('x-request-id'), /^gen-\d+$/);
    const line = lines.find((l) => l.requestId === 'trace-abc');
    assert.deepEqual([line.msg, line.route, line.status, line.method], ['request', 'health', 200, 'GET']);
  });
});
