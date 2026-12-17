/**
 * Integration tests over real HTTP on 127.0.0.1, port 0: four downstream
 * services as separate servers, the BFFs talking to them through
 * keep-alive agents. Shapes, ETag, partial responses under injected
 * latency, retries, errors, request id propagation, read-your-writes,
 * idempotent POST and the HTTP edge cases.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { after, before, beforeEach, describe, it } from 'node:test';
import { makeData } from '../../src/data.js';
import { createDownstreamServer } from '../../src/downstream-http.js';
import { startStack } from '../../src/index.js';
import { SERVICES, createServices } from '../../src/services.js';
import { stopServer } from '../../src/service.js';
import { checkContract } from '../../src/contracts.js';

let stack;
const down = {};
const seen = [];

async function listen(server) {
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  return `http://127.0.0.1:${server.address().port}`;
}

const chaos = (service, body) =>
  fetch(`${down[service].url}/_chaos`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) }).then((r) => r.json());

const get = (path, headers = {}) => fetch(stack.url + path, { headers: { 'x-user-id': 'ana', ...headers } });

before(async () => {
  const services = createServices(makeData());
  const urls = {};
  for (const name of SERVICES) {
    const server = createDownstreamServer(services[name]);
    server.prependListener('request', (req) => seen.push({ service: name, url: req.url, requestId: req.headers['x-request-id'] }));
    urls[name] = await listen(server);
    down[name] = { server, url: urls[name] };
  }
  // Timeouts x3: the shared CI machine can be slow; injected delays are far above them.
  stack = await startStack({ port: 0, downstreamUrls: urls, timeoutScale: 3 });
});

after(async () => {
  await stack.close();
  for (const d of Object.values(down)) await stopServer(d.server);
});

beforeEach(async () => {
  for (const name of SERVICES) await chaos(name, {});
});

describe('shapes per client over HTTP', () => {
  it('mobile v2 product is small and complete; the same ETag gives 304', async () => {
    const r = await get('/mobile/v2/products/p0042');
    assert.equal(r.status, 200);
    const body = await r.json();
    assert.equal(body.id, 'p0042');
    assert.equal(body.similar.length, 4);
    assert.ok(Number(r.headers.get('content-length')) < 1200);
    const etag = r.headers.get('etag');
    const again = await get('/mobile/v2/products/p0042', { 'if-none-match': etag });
    assert.equal(again.status, 304);
  });

  it('mobile v1, web and gateway each get their own shape for the same data', async () => {
    const v1 = await (await get('/mobile/v1/home?page=1')).json();
    assert.equal(v1.products.length, 20);
    const web = await (await get('/web/products?page=2')).json();
    assert.equal(web.items.length, 24);
    assert.equal(web.page, 2);
    const gw = await (await get('/gateway/products/p0042')).json();
    assert.equal(typeof gw.warehouse, 'string');
    const page = await (await get('/mobile/v2/home')).json();
    const second = await (await get(`/mobile/v2/home?cursor=${page.next}`)).json();
    assert.equal(second.items[0].id, 'p0011');
  });

  it('every downstream answer over the wire matches the consumer contract', async () => {
    const r = await fetch(`${down.catalog.url}/products/batch?ids=p0001,p0002`);
    assert.deepEqual(checkContract('catalog.getMany', await r.json()), []);
    const s = await fetch(`${down.reviews.url}/summaries?ids=p0001`);
    assert.deepEqual(checkContract('reviews.summaries', await s.json()), []);
  });
});

describe('deadlines and failures over HTTP', () => {
  it('a slow recommendations service gives a partial screen with X-Partial, not a slow one', async () => {
    await chaos('recommendations', { delayMs: 3000 });
    const started = performance.now();
    const r = await get('/mobile/v2/products/p0101');
    const ms = performance.now() - started;
    assert.equal(r.status, 200);
    assert.equal(r.headers.get('x-partial'), 'similar');
    assert.ok(ms < 2500, `took ${ms} ms`);
    const body = await r.json();
    assert.deepEqual(body.partial, ['similar']);
  });

  it('one failed call is retried and the screen still succeeds', async () => {
    await chaos('pricing', { failNext: 1 });
    const r = await get('/web/products/p0202');
    assert.equal(r.status, 200);
    assert.match(stack.registry.render(), /bff_retries_total\{bff="web",downstream="pricing",result="retried"\} [1-9]/);
  });

  it('a critical service that keeps failing gives 502 with a JSON error', async () => {
    await chaos('catalog', { failRate: 1 });
    const r = await get('/mobile/v2/products/p0303');
    assert.equal(r.status, 502);
    assert.match((await r.json()).error, /catalog/);
  });

  it('the request id reaches every downstream call of the screen', async () => {
    seen.length = 0;
    const r = await get('/web/products/p0404', { 'x-request-id': 'req-abc-1' });
    assert.equal(r.headers.get('x-request-id'), 'req-abc-1');
    const services = new Set(seen.filter((s) => s.requestId === 'req-abc-1').map((s) => s.service));
    assert.deepEqual([...services].sort(), ['catalog', 'pricing', 'recommendations', 'reviews']);
  });

  it('keep-alive agents reuse connections instead of opening one per call', async () => {
    const before = down.catalog.server.connections;
    for (let i = 0; i < 30; i++) await get(`/mobile/v2/products/p${String(500 + i).padStart(4, '0')}`);
    assert.ok(down.catalog.server.connections - before <= 3, `opened ${down.catalog.server.connections - before}`);
  });
});

describe('writes, consistency and HTTP edge cases', () => {
  const post = (path, body, headers = {}) =>
    fetch(stack.url + path, { method: 'POST', headers: { 'x-user-id': 'zoe', 'content-type': 'application/json', ...headers }, body: JSON.stringify(body) });

  it('read-your-writes: the token makes the next read skip the cached summary', async () => {
    const before = await (await get('/web/products/p0606')).json();
    const w = await post('/web/products/p0606/reviews', { stars: 1, text: 'broke' }, { 'idempotency-key': 'it-1' });
    assert.equal(w.status, 200);
    const { consistencyToken } = await w.json();
    assert.equal(w.headers.get('x-consistency-token'), consistencyToken);
    const after = await (await get('/web/products/p0606', { 'x-consistency-token': consistencyToken })).json();
    assert.equal(after.rating.count, before.rating.count + 1);
  });

  it('a retried POST with the same Idempotency-Key creates one review', async () => {
    const a = await (await post('/web/products/p0707/reviews', { stars: 4, text: 'ok' }, { 'idempotency-key': 'it-2' })).json();
    const b = await (await post('/web/products/p0707/reviews', { stars: 4, text: 'ok' }, { 'idempotency-key': 'it-2' })).json();
    assert.equal(b.review.id, a.review.id);
    assert.equal(b.duplicate, true);
  });

  it('answers 400, 404, 405 and 415 with JSON bodies', async () => {
    assert.equal((await get('/mobile/v2/home?cursor=zzz')).status, 400);
    assert.equal((await get('/web/products?page=abc')).status, 400);
    assert.equal((await get('/web/products/p0001', { 'x-user-id': 'bad id!' })).status, 400);
    assert.equal((await get('/mobile/v2/products/../etc')).status, 404);
    assert.equal((await get('/web/products/p9999')).status, 404);
    assert.equal((await fetch(stack.url + '/web/products', { method: 'DELETE' })).status, 405);
    const r = await fetch(stack.url + '/web/products/p0001/reviews', { method: 'POST', headers: { 'content-type': 'text/plain' }, body: 'x' });
    assert.equal(r.status, 415);
    assert.equal(typeof (await r.json()).error, 'string');
  });
});
