/**
 * The service over real HTTP on 127.0.0.1, port 0.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { subscribe, unsubscribe } from 'node:diagnostics_channel';
import { once } from 'node:events';
import { Agent, request } from 'node:http';
import { createServer as createTcpServer, connect } from 'node:net';
import { after, before, describe, it } from 'node:test';
import { startServer } from '../../src/index.js';

const TOKEN = { 'x-admin-token': 'dev-admin-token' };
const PAGE = '/products?category=shoes&limit=3';

/** A server with a small shop, and helpers to talk to it. */
async function start(options = {}) {
  const lines = [];
  const service = await startServer({ shop: { categories: 3, perCategory: 30 }, write: (l) => lines.push(JSON.parse(l)), ...options });
  const call = async (method, path, { body, headers = {} } = {}) => {
    const res = await fetch(service.url + path, { method, headers, body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body) });
    const text = await res.text();
    return { status: res.status, headers: res.headers, cache: res.headers.get('x-cache'), lsn: Number(res.headers.get('x-lsn')), text, json: res.headers.get('content-type').startsWith('application/json') ? JSON.parse(text) : null };
  };
  const drained = async () => {
    while (service.cache.applied < service.table.lsn && !service.feed.stalled) await new Promise((r) => setTimeout(r, 2));
  };
  return { ...service, lines, call, drained };
}

/** The next request that a server in this process starts to handle, seen from the server's side. */
const nextRequest = () => new Promise((resolve) => {
  const channel = 'http.server.request.start';
  const seen = ({ request: incoming }) => {
    unsubscribe(channel, seen);
    resolve(incoming);
  };
  subscribe(channel, seen);
});

describe('reads and writes', () => {
  let s;
  before(async () => {
    s = await start({ cache: { maxStaleMs: 0 } });
  });
  after(() => s.close());

  it('miss, then hit, with the snapshot in the headers', async () => {
    const first = await s.call('GET', PAGE);
    const second = await s.call('GET', '/products?limit=3&category=shoes&sort=price&offset=0');
    assert.deepEqual([first.status, first.cache, second.cache], [200, 'miss', 'hit'], 'another spelling of the same query is the same entry');
    assert.deepEqual(first.json, second.json);
    assert.equal(first.json.products.length, 3);
    assert.equal(first.lsn, 90);
    assert.equal(second.headers.get('x-applied-lsn'), '90');
  });

  it('a new product, a price change and a delete reach the page and the count through the feed', async () => {
    const count = async () => (await s.call('GET', '/products/count?category=shoes&maxPrice=400')).json.count;
    assert.equal(await count(), 0);
    const made = await s.call('POST', '/products', { body: { name: 'clogs', category: 'shoes', price: 1 } });
    assert.equal(made.status, 201);
    assert.equal(made.json.product.inStock, false);
    await s.drained();
    assert.equal((await s.call('GET', PAGE)).json.products[0].name, 'clogs');
    assert.equal(await count(), 1);

    const { id } = made.json.product;
    const moved = await s.call('PATCH', `/products/${id}`, { body: { price: 900_000 } });
    assert.equal(moved.json.lsn, made.json.lsn + 1);
    await s.drained();
    assert.notEqual((await s.call('GET', PAGE)).json.products[0].name, 'clogs');
    assert.equal((await s.call('GET', '/products?category=shoes&sort=-price&limit=1')).json.products[0].name, 'clogs');

    assert.equal((await s.call('DELETE', `/products/${id}`)).json.product, null);
    await s.drained();
    assert.notEqual((await s.call('GET', '/products?category=shoes&sort=-price&limit=1')).json.products[0].name, 'clogs');
    assert.deepEqual((await s.call('GET', '/_cache/verify', { headers: TOKEN })).json.wrong, []);
  });

  it('explain shows what an entry depends on', async () => {
    const missing = await s.call('GET', '/_cache/explain?category=bags&limit=7', { headers: TOKEN });
    assert.equal(missing.json.cached, false);
    const page = await s.call('GET', '/products?category=phones&limit=2&offset=1');
    const e = (await s.call('GET', '/_cache/explain?category=phones&limit=2&offset=1', { headers: TOKEN })).json;
    assert.equal(e.cached, true);
    assert.deepEqual([e.first.id, e.boundary.id], page.json.products.map((p) => p.id));
    assert.deepEqual(e.priceRange, [0, page.json.products[1].price]);
    assert.equal(e.rowIds.length, 3, 'the skipped row counts too');
    await s.call('GET', '/products/count?category=phones');
    assert.equal((await s.call('GET', '/_cache/explain?kind=count&category=phones', { headers: TOKEN })).json.shareOfPrices, 1);
  });

  it('explain does not show an entry past its TTL, because no reader would get it', async () => {
    const short = await start({ cache: { ttlMs: 0 } });
    try {
      await short.call('GET', PAGE);
      assert.equal(short.cache.entries.size, 1);
      assert.equal((await short.call('GET', '/_cache/explain?category=shoes&limit=3', { headers: TOKEN })).json.cached, false);
    } finally {
      await short.close();
    }
  });

  it('bad input is 400, an unknown thing 404, a missing token 401, a huge body 413', async () => {
    const cases = [
      ['GET', '/products?categry=shoes', 400], ['GET', '/products?limit=ten', 400], ['GET', '/products?sort=name', 400], ['GET', '/products?sort=-price&sort=rating', 400],
      ['GET', '/products/count?inStock=yes', 400], ['GET', '/products/count?inStock=', 400], ['GET', '/products/count?minPrice=9&maxPrice=1', 400],
      ['GET', '/nothing', 404], ['PUT', '/products/1', 404], ['GET', '/_cache/nothing', 404, undefined, TOKEN], ['GET', '/_cache/verify', 401],
      ['POST', '/products', 400, 'not json'], ['POST', '/products', 400, '[]'], ['POST', '/products', 400, { category: 'shoes' }], ['POST', '/products', 400, { category: 'shoes', price: 1, id: 5 }],
      ['PATCH', '/products/1', 400, { price: 'cheap' }], ['PATCH', '/products/999999', 404, { price: 1 }], ['DELETE', '/products/999999', 404],
      ['POST', '/products', 413, { name: 'x'.repeat(20_000) }], ['GET', PAGE, 400, undefined, { 'x-min-lsn': 'soon' }], ['GET', PAGE, 400, undefined, { 'x-min-lsn': '999999' }],
    ];
    const lsn = s.table.lsn;
    for (const [method, path, status, body, headers] of cases) {
      const r = await s.call(method, path, { body, headers });
      assert.equal(r.status, status, `${method} ${path}: ${r.text}`);
      assert.equal(typeof r.json.error, 'string');
    }
    assert.equal(s.table.lsn, lsn, 'nothing was written');
  });

  it('inStock is on or off, and nothing in between', async () => {
    const count = async (v) => (await s.call('GET', `/products/count?category=shoes&inStock=${v}`)).json.count;
    const [on, off] = [await count('1'), await count('0')];
    assert.ok(on < off, `${on} in stock of ${off}`);
    assert.deepEqual([await count('true'), await count('false')], [on, off]);
  });

  it('a request target that is not a URL is answered, not fatal', async () => {
    const socket = connect(new URL(s.url).port, '127.0.0.1');
    socket.end('GET // HTTP/1.1\r\nhost: x\r\nconnection: close\r\n\r\n');
    let text = '';
    for await (const chunk of socket) text += chunk;
    assert.match(text, /^HTTP\/1.1 400 /);
    assert.equal((await s.call('GET', '/health')).status, 200);
  });

  it('metrics add up and the log has one line per request with its id', async () => {
    const r = await s.call('GET', PAGE, { headers: { 'x-request-id': 'trace-7' } });
    assert.equal(r.headers.get('x-request-id'), 'trace-7');
    const line = s.lines.find((l) => l.requestId === 'trace-7');
    assert.deepEqual([line.path, line.status, line.cache], ['/products', 200, r.cache]);
    const m = await s.call('GET', '/metrics');
    assert.match(m.headers.get('content-type'), /version=0\.0\.4/);
    const value = (name) => Number(m.text.split('\n').find((l) => l.startsWith(`${name} `)).split(' ').pop());
    const sources = ['hit', 'stale', 'miss', 'coalesced', 'bypass'].map((x) => value(`query_cache_reads_total{source="${x}"}`));
    assert.equal(sources.reduce((a, b) => a + b), Object.values(s.cache.stats).slice(0, 5).reduce((a, b) => a + b));
    assert.equal(value('query_cache_applied_lsn'), s.table.lsn);
    assert.equal(value('query_cache_feed_lag_changes'), 0);
    assert.equal(value('db_queries_total'), s.db.stats.queries);
    assert.equal(value('http_requests_total{route="write",status="201"}'), 1);
    assert.equal(value('query_duration_seconds_count{source="hit"}'), sources[0]);
  });

  it('an unexpected error is a 500 without its details', async () => {
    const real = s.cache.read;
    s.cache.read = async () => {
      throw new Error('secret detail');
    };
    const r = await s.call('GET', PAGE);
    s.cache.read = real;
    assert.deepEqual([r.status, r.json], [500, { error: 'internal error' }]);
    assert.ok(s.lines.some((l) => l.msg === 'error' && l.error === 'secret detail'));
  });
});

describe('request bodies', () => {
  let s;
  before(async () => {
    s = await start();
  });
  after(() => s.close());

  it('a name whose bytes arrive in two pieces is stored as it was sent', async () => {
    const body = Buffer.from(JSON.stringify({ name: 'S\u00fc\u00dfe Schuhe', category: 'phones', price: 77 }));
    const cut = body.indexOf(0xbc); // the second byte of the letter after S
    const seen = nextRequest();
    const req = request(`${s.url}/products`, { method: 'POST' });
    const answered = once(req, 'response');
    req.write(body.subarray(0, cut));
    const incoming = await seen;
    while (!incoming.readableDidRead) await new Promise(setImmediate); // the server has taken the first piece
    req.end(body.subarray(cut));
    const [res] = await answered;
    let text = '';
    for await (const chunk of res.setEncoding('utf8')) text += chunk;
    assert.equal(JSON.parse(text).product.name, 'S\u00fc\u00dfe Schuhe');
  });

  it('a body far over the limit gets its 413, and the connection still works', async () => {
    const agent = new Agent({ keepAlive: true, maxSockets: 1 });
    const send = async (method, path, body) => {
      const req = request(s.url + path, { method, agent }).end(body);
      const [res] = await once(req, 'response');
      res.resume();
      await once(res, 'end');
      return [res.statusCode, req.reusedSocket];
    };
    try {
      assert.deepEqual(await send('POST', '/products', 'x'.repeat(2_000_000)), [413, false]);
      assert.deepEqual(await send('GET', '/health'), [200, true]);
    } finally {
      agent.destroy();
    }
  });

  it('a client that goes away in the middle of its body is not an error of the server', async () => {
    const logged = s.lines.length;
    const seen = nextRequest();
    const socket = connect(new URL(s.url).port, '127.0.0.1');
    socket.write('POST /products HTTP/1.1\r\nhost: x\r\ncontent-length: 100\r\n\r\n{"name":');
    await seen;
    socket.destroy();
    while (s.lines.length === logged) await new Promise((r) => setTimeout(r, 2));
    assert.deepEqual(s.lines.slice(logged).map((l) => [l.msg, l.status]), [['request', 400]]);
  });
});

describe('faults', () => {
  it('read your own writes, while the feed is stalled', async () => {
    const s = await start();
    try {
      await s.call('GET', PAGE);
      assert.equal((await s.call('POST', '/_cache/faults', { headers: TOKEN, body: { stallFeed: true } })).json.feedStalled, true);
      const { lsn } = await s.call('POST', '/products', { body: { name: 'mine', category: 'shoes', price: 1 } });
      const mine = await s.call('GET', PAGE, { headers: { 'x-min-lsn': String(lsn) } });
      assert.deepEqual([mine.cache, mine.json.products[0].name], ['bypass', 'mine']);
      const other = await s.call('GET', PAGE);
      assert.notEqual(other.json.products[0].name, 'mine');
      await new Promise((r) => setTimeout(r, 20)); // the change reaches the stalled feed
      await s.call('POST', '/_cache/faults', { headers: TOKEN, body: { stallFeed: false } });
      await s.drained();
      const later = await s.call('GET', PAGE, { headers: { 'x-min-lsn': String(lsn) } });
      assert.equal(later.json.products[0].name, 'mine');
    } finally {
      await s.close();
    }
  });

  it('a lost change is repaired by the gap at the next one', async () => {
    const s = await start();
    try {
      await s.call('GET', PAGE);
      await s.call('POST', '/_cache/faults', { headers: TOKEN, body: { loseNextChange: true } });
      await s.call('POST', '/products', { body: { name: 'lost', category: 'shoes', price: 1 } });
      await s.call('POST', '/products', { body: { category: 'phones', price: 500 } });
      await s.drained();
      assert.equal(s.cache.stats.gaps, 1);
      assert.equal((await s.call('GET', PAGE)).json.products[0].name, 'lost');
    } finally {
      await s.close();
    }
  });

  it('database outage: cached pages answer, others are 503, then it recovers', async () => {
    const s = await start();
    try {
      await s.call('GET', PAGE);
      await s.call('POST', '/_cache/faults', { headers: TOKEN, body: { dbDown: true } });
      assert.equal((await s.call('GET', PAGE)).cache, 'hit');
      const r = await s.call('GET', '/products?category=phones');
      assert.deepEqual([r.status, r.json.error], [503, 'database unavailable']);
      await s.call('POST', '/_cache/faults', { headers: TOKEN, body: { dbDown: false } });
      assert.equal((await s.call('GET', '/products?category=phones')).status, 200);
    } finally {
      await s.close();
    }
  });
});

describe('starting and stopping', () => {
  it('refuses an unknown strategy, an empty admin token and a port in use', async () => {
    await assert.rejects(startServer({ strategy: 'magic' }), /STRATEGY must be one of ttl, rows, ranges, groups, inplace/);
    await assert.rejects(startServer({ adminToken: '' }), /ADMIN_TOKEN must not be empty/, 'or an empty header would be an admin');
    const taken = createTcpServer().listen(0, '127.0.0.1');
    await once(taken, 'listening');
    await assert.rejects(startServer({ port: taken.address().port }), { code: 'EADDRINUSE' });
    taken.close();
  });

  it('runs as a program and stops cleanly on SIGTERM', async () => {
    const child = spawn(process.execPath, [new URL('../../src/index.js', import.meta.url).pathname], { env: { ...process.env, PORT: '0', STRATEGY: 'inplace' }, stdio: ['ignore', 'pipe', 'inherit'] });
    const exited = once(child, 'exit');
    const [line] = await once(child.stdout, 'data');
    const { url, strategy } = JSON.parse(line);
    assert.equal(strategy, 'inplace');
    assert.equal((await (await fetch(`${url}/health`)).json()).strategy, 'inplace');
    child.kill('SIGTERM');
    assert.deepEqual(await exited, [0, null]);
  });
});
