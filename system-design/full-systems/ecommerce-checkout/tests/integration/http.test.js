/**
 * The HTTP service on a free port (port 0): every route, the errors a
 * client can get, idempotent replays, a price change, a failing payment
 * processor, read-your-writes, metrics and the JSON request logs.
 *
 * Author: Animesh Kumar Dubey
 */

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import net from 'node:net';
import { after, before, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { startServer } from '../../src/index.js';

const ADMIN = 'test-admin-token';
const ADDRESS = { region: 'NY', zip: '10001' };

describe('HTTP API', () => {
  let app;
  const logs = [];
  let n = 0;

  before(async () => {
    app = await startServer({
      port: 0, adminToken: ADMIN, backgroundMs: 50, logSink: (line) => logs.push(JSON.parse(line)),
      options: { paymentTimeoutMs: 200, reservationTtlMs: 60_000 },
      // The order index lags the order store by 300 ms, so "my orders" right after paying is stale.
      latency: { relayDelayMs: 300 },
    });
  });
  after(() => app.close());

  async function req(method, path, { body, user, guest, key, admin, headers = {} } = {}) {
    const h = { ...headers };
    if (body !== undefined) h['content-type'] = 'application/json';
    if (user) h['x-user-id'] = user;
    if (guest) h['x-guest-id'] = guest;
    if (key) h['idempotency-key'] = key;
    if (admin) h['x-admin-token'] = admin;
    const res = await fetch(app.url + path, { method, headers: h, body: body === undefined ? undefined : typeof body === 'string' ? body : JSON.stringify(body) });
    const text = await res.text();
    let json = null;
    try {
      json = JSON.parse(text);
    } catch {
      json = text;
    }
    return { status: res.status, body: json, headers: res.headers };
  }
  const fresh = () => `u${++n}`;
  const key = () => `key-${n}-${Math.random().toString(36).slice(2, 10)}`;
  async function buy(user, sku = 'sku-mug', qty = 1) {
    await req('POST', '/cart/items', { user, body: { sku, qty } });
    const st = await req('POST', '/checkout', { user, key: key(), body: { address: ADDRESS } });
    assert.equal(st.status, 201, JSON.stringify(st.body));
    const pay = await req('POST', `/checkout/${st.body.checkoutId}/pay`, { user, body: { card: 'ok' } });
    assert.equal(pay.status, 200, JSON.stringify(pay.body));
    return { checkoutId: st.body.checkoutId, orderId: pay.body.orderId, start: st.body };
  }

  it('health, products and an X-Request-Id on every answer (echoed when the client sends one)', async () => {
    const h = await req('GET', '/health');
    assert.equal(h.status, 200);
    assert.ok(h.headers.get('x-request-id'));
    const echoed = await req('GET', '/health', { headers: { 'x-request-id': 'my-trace-123' } });
    assert.equal(echoed.headers.get('x-request-id'), 'my-trace-123');
    const p = await req('GET', '/products');
    const flash = p.body.products.find((x) => x.sku === 'sku-flash');
    assert.equal(flash.limitPerUser, 1);
    assert.ok(p.body.products.every((x) => Number.isInteger(x.available)));
  });

  it('refuses what it cannot serve: 404 route, 405 method, 401 identity, 400 bodies, 403 admin', async () => {
    assert.equal((await req('GET', '/nope')).status, 404);
    assert.equal((await req('DELETE', '/cart')).status, 405);
    assert.equal((await req('GET', '/cart')).status, 401);
    assert.equal((await req('POST', '/checkout', { guest: 'g1', key: 'key-guest-1', body: { address: ADDRESS } })).body.error, 'SIGN_IN');
    assert.equal((await req('GET', '/cart', { user: 'bad id!' })).status, 400);
    assert.equal((await req('POST', '/cart/items', { user: 'u-x', body: '{not json' })).status, 400);
    assert.equal((await req('POST', '/cart/items', { user: 'u-x', body: { sku: 'sku-mug', qty: 0 } })).body.error, 'BAD_QTY');
    assert.equal((await req('POST', '/cart/items', { user: 'u-x', body: { sku: 'sku-nothing' } })).status, 404);
    assert.equal((await req('POST', '/checkout', { user: 'u-x', body: { address: ADDRESS } })).status, 400, 'no Idempotency-Key');
    assert.equal((await req('POST', '/checkout', { user: 'u-x', key: 'short', body: { address: ADDRESS } })).status, 400, 'key too short');
    assert.equal((await req('GET', '/admin/audit')).status, 403);
    assert.equal((await req('GET', '/admin/audit', { admin: 'wrong' })).status, 403);
    assert.equal((await req('POST', '/admin/faults', { admin: ADMIN, body: { error: 2 } })).status, 400);
  });

  it('no single request stops the server: a target that is not a URL, inherited names, wrong types, a large body', async () => {
    const raw = (target) => new Promise((resolve, reject) => {
      const socket = net.connect(new URL(app.url).port, '127.0.0.1', () => socket.write(`GET ${target} HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n`));
      let text = '';
      socket.on('data', (d) => (text += d));
      socket.on('end', () => resolve(text));
      socket.on('error', reject);
    });
    for (const target of ['//', '//[']) assert.match(await raw(target), /^HTTP\/1.1 400 [^]*"error":"BAD_REQUEST"/, target);
    const user = fresh();
    await req('POST', '/cart/items', { user, body: { sku: 'sku-mug' } });
    const hostile = [
      { address: { region: 'constructor', zip: '10001' } }, { address: ADDRESS, shippingOption: 'constructor' }, { address: ADDRESS, shippingOption: '' },
      { address: ADDRESS, promoCodes: '' }, { address: ADDRESS, promoCodes: 0 },
    ];
    for (const body of hostile) assert.equal((await req('POST', '/checkout', { user, key: key(), body })).status, 400, JSON.stringify(body));
    const big = await req('POST', '/cart/items', { user, body: { sku: 'x'.repeat(70_000) } });
    assert.deepEqual([big.status, big.body.error], [413, 'TOO_LARGE']);
    assert.equal((await req('GET', '/health')).status, 200);
    assert.equal((await req('POST', '/checkout', { user, key: key(), body: { address: ADDRESS } })).status, 201);
  });

  it('a checkout call that throws gives its slot back', () => {
    const before = app.shop.pool.inUse;
    assert.throws(() => app.shop.withSlot(() => {
      throw new Error('a bug');
    }, () => {}), /a bug/);
    assert.equal(app.shop.pool.inUse, before);
  });

  it('an empty ADMIN_TOKEN is an unset one: an empty X-Admin-Token does not open the admin routes', async () => {
    const child = spawn(process.execPath, [fileURLToPath(new URL('../../src/index.js', import.meta.url))], { env: { ...process.env, PORT: '0', ADMIN_TOKEN: '' }, stdio: ['ignore', 'pipe', 'inherit'] });
    try {
      const url = await new Promise((resolve, reject) => {
        let out = '';
        child.stdout.on('data', (d) => {
          out += d;
          const m = /"url":"([^"]+)"/.exec(out);
          if (m) resolve(m[1]);
        });
        child.on('exit', (code) => reject(new Error(`exited with ${code}`)));
      });
      assert.equal((await fetch(`${url}/admin/audit`, { headers: { 'x-admin-token': '' } })).status, 403);
      assert.equal((await fetch(`${url}/admin/audit`, { headers: { 'x-admin-token': 'dev-admin-token' } })).status, 200);
    } finally {
      child.kill();
    }
  });

  it('an empty cart cannot check out (409) and a bad address is a 400', async () => {
    const user = fresh();
    assert.deepEqual([(await req('POST', '/checkout', { user, key: key(), body: { address: ADDRESS } })).body.error], ['EMPTY_CART']);
    await req('POST', '/cart/items', { user, body: { sku: 'sku-mug' } });
    const r = await req('POST', '/checkout', { user, key: key(), body: { address: { region: 'Mars' } } });
    assert.equal(r.status, 400);
  });

  it('guest cart, sign-in merge (retried merge is a no-op), quantity change and removal', async () => {
    const user = fresh();
    const guest = `g-${user}`;
    await req('POST', '/cart/items', { guest, body: { sku: 'sku-tee', qty: 2 } });
    await req('POST', '/cart/items', { user, body: { sku: 'sku-tee', qty: 1 } });
    const m1 = await req('POST', '/cart/merge', { user, body: { guestId: guest } });
    assert.equal(m1.status, 200);
    const m2 = await req('POST', '/cart/merge', { user, body: { guestId: guest } });
    const tee = (c) => c.lines.find((l) => l.sku === 'sku-tee')?.qty;
    assert.equal(tee(m1.body.cart), tee(m2.body.cart), 'a retried login does not add the guest cart twice');
    assert.equal((await req('PUT', '/cart/items/sku-tee', { user, body: { qty: 5 } })).body.lines[0].qty, 5);
    assert.equal((await req('PUT', '/cart/items/sku-tee', { user, body: { qty: 0 } })).body.lines.length, 0);
    assert.equal((await req('PUT', '/cart/items/sku-cap', { user, body: { qty: 1 } })).status, 404);
  });

  it('checkout: 201, replay of the same key is 200 with the same checkout, another body under that key is 422', async () => {
    const user = fresh();
    await req('POST', '/cart/items', { user, body: { sku: 'sku-hoodie' } });
    const k = key();
    const a = await req('POST', '/checkout', { user, key: k, body: { address: ADDRESS } });
    assert.equal(a.status, 201);
    assert.ok(Date.parse(a.body.expiresAt) > Date.now(), 'expiresAt is a wall-clock time');
    assert.ok(a.body.totalCents > 4999 && a.body.shipments.length >= 1);
    const b = await req('POST', '/checkout', { user, key: k, body: { address: ADDRESS } });
    assert.equal(b.status, 200);
    assert.equal(b.body.checkoutId, a.body.checkoutId);
    const c = await req('POST', '/checkout', { user, key: k, body: { address: { region: 'CA', zip: '94105' } } });
    assert.equal(c.status, 422);
    // Another user cannot see or pay this checkout.
    assert.equal((await req('GET', `/checkout/${a.body.checkoutId}`, { user: 'someone-else' })).status, 404);
    assert.equal((await req('POST', `/checkout/${a.body.checkoutId}/pay`, { user: 'someone-else', body: {} })).status, 404);
  });

  it('pay twice gives the same order; a declined card is 402 and releases the stock; a cancelled checkout is 410', async () => {
    const user = fresh();
    const { checkoutId, orderId } = await buy(user, 'sku-cap');
    const again = await req('POST', `/checkout/${checkoutId}/pay`, { user, body: { card: 'ok' } });
    assert.equal(again.body.orderId, orderId);
    const order = await req('GET', `/orders/${orderId}`, { user });
    assert.equal(order.status, 200);
    assert.ok(Math.abs(Date.parse(order.body.createdAt) - Date.now()) < 60_000, `createdAt is a wall-clock time: ${order.body.createdAt}`);
    assert.equal((await req('GET', `/orders/${orderId}`, { user: 'someone-else' })).status, 404);

    const u2 = fresh();
    const before = (await req('GET', '/admin/audit', { admin: ADMIN })).body.heldUnits;
    await req('POST', '/cart/items', { user: u2, body: { sku: 'sku-lamp' } });
    const st = await req('POST', '/checkout', { user: u2, key: key(), body: { address: ADDRESS } });
    const d = await req('POST', `/checkout/${st.body.checkoutId}/pay`, { user: u2, body: { card: 'declined' } });
    assert.equal(d.status, 402);
    assert.equal((await req('GET', '/admin/audit', { admin: ADMIN })).body.heldUnits, before, 'the hold is released');

    const u3 = fresh();
    await req('POST', '/cart/items', { user: u3, body: { sku: 'sku-lamp' } });
    const s3 = await req('POST', '/checkout', { user: u3, key: key(), body: { address: ADDRESS } });
    assert.equal((await req('POST', `/checkout/${s3.body.checkoutId}/cancel`, { user: u3 })).status, 200);
    assert.equal((await req('POST', `/checkout/${s3.body.checkoutId}/pay`, { user: u3, body: {} })).status, 410);
  });

  it('a price change after adding to cart: 409 PRICE_CHANGED with the new total, accepted with a new key', async () => {
    const user = fresh();
    await req('POST', '/cart/items', { user, body: { sku: 'sku-bottle' } });
    const shown = (await req('GET', '/cart', { user })).body.lines[0].shownCents;
    const up = await req('PUT', '/admin/products/sku-bottle', { admin: ADMIN, body: { priceCents: shown + 300 } });
    assert.equal(up.status, 200);
    const r = await req('POST', '/checkout', { user, key: key(), body: { address: ADDRESS } });
    assert.equal(r.status, 409);
    assert.equal(r.body.error, 'PRICE_CHANGED');
    assert.equal(r.body.lines[0].unitCents, shown + 300);
    const ok = await req('POST', '/checkout', { user, key: key(), body: { address: ADDRESS, acceptedTotalCents: r.body.totalCents } });
    assert.equal(ok.status, 201);
    assert.equal(ok.body.totalCents, r.body.totalCents);
    await req('PUT', '/admin/products/sku-bottle', { admin: ADMIN, body: { priceCents: shown } });
  });

  it('processor A fails every call: the checkout still completes on B; recommendations can be switched off', async () => {
    await req('POST', '/admin/faults', { admin: ADMIN, body: { provider: 'A', error: 1 } });
    try {
      const { orderId } = await buy(fresh(), 'sku-socks');
      assert.ok(orderId);
      const audit = (await req('GET', '/admin/audit', { admin: ADMIN })).body;
      assert.ok(audit.payments.fallbacks >= 1);
    } finally {
      await req('POST', '/admin/faults', { admin: ADMIN, body: { provider: 'A' } });
    }
    // Both down: this checkout is over (its holds are back), so no Retry-After; a new key starts a new one.
    for (const provider of ['A', 'B']) await req('POST', '/admin/faults', { admin: ADMIN, body: { provider, error: 1 } });
    try {
      const user = fresh();
      await req('POST', '/cart/items', { user, body: { sku: 'sku-cap' } });
      const st = await req('POST', '/checkout', { user, key: key(), body: { address: ADDRESS } });
      for (const replay of [undefined, true]) {
        const r = await req('POST', `/checkout/${st.body.checkoutId}/pay`, { user, body: {} });
        assert.deepEqual([r.status, r.body.error, r.body.replay, r.headers.get('retry-after')], [503, 'PAYMENT_UNAVAILABLE', replay, null]);
      }
    } finally {
      for (const provider of ['A', 'B']) await req('POST', '/admin/faults', { admin: ADMIN, body: { provider } });
    }
    const off = await req('POST', '/admin/degrade', { admin: ADMIN, body: { level: 1 } });
    assert.equal(off.body.level, 1);
    const recs = await req('GET', '/recommendations');
    assert.equal(recs.status, 200);
    assert.equal(recs.body.degraded, true);
    await req('POST', '/admin/degrade', { admin: ADMIN, body: { level: null } });
  });

  it('read-your-writes: "my orders" right after paying misses the order unless the client sends X-Last-Order-Id', async () => {
    const user = fresh();
    const { orderId } = await buy(user, 'sku-tee');
    const plain = await req('GET', '/orders', { user });
    assert.ok(!plain.body.orders.includes(orderId), 'the index lags by 300 ms');
    const ryw = await req('GET', '/orders', { user, headers: { 'x-last-order-id': orderId } });
    assert.ok(ryw.body.orders.includes(orderId));
    assert.equal(ryw.body.source, 'index+primary');
    assert.equal(ryw.body.missing, false);
    assert.equal((await req('GET', '/orders', { user, headers: { 'x-last-order-id': 'o-nobody-1' } })).body.missing, true, 'no such order of this user');
    await new Promise((r) => setTimeout(r, 700));
    assert.ok((await req('GET', '/orders', { user })).body.orders.includes(orderId), 'and the index catches up');
  });

  it('shipping captures every authorization; /metrics shows the funnel, compensations and invariants', async () => {
    const ship = await req('POST', '/admin/ship', { admin: ADMIN });
    assert.ok(ship.body.shipped >= 1);
    // Captures go to the processor after shipping: wait for them to answer.
    let audit;
    for (let i = 0; i < 60; i++) {
      audit = (await req('GET', '/admin/audit', { admin: ADMIN })).body;
      if (audit.openAuths === 0) break;
      await new Promise((r) => setTimeout(r, 50));
    }
    assert.equal(audit.oversold, 0);
    assert.equal(audit.openAuths, 0, 'every authorization captured or voided');
    const m = await req('GET', '/metrics');
    assert.equal(m.status, 200);
    assert.match(m.headers.get('content-type'), /text\/plain/);
    const value = (re) => Number(m.body.split('\n').find((l) => re.test(l))?.split(' ').pop());
    assert.equal(value(/^checkout_funnel_total\{stage="ordered"\}/), audit.funnel.ordered);
    assert.equal(value(/^inventory_oversold_units /), 0);
    assert.ok(value(/^checkout_compensations_total\{action="release_stock"\}/) >= 1);
    for (const name of ['reservation_expiries_total', 'payment_fallbacks_total', 'checkout_idempotent_replays_total', 'http_request_duration_seconds_bucket', 'checkout_step_duration_seconds_bucket', 'degradation_level']) {
      assert.ok(m.body.includes(name), name);
    }
  });

  it('logs one JSON line per request with the request id, and the checkout and order ids where there are some', async () => {
    const user = fresh();
    const { checkoutId, orderId } = await buy(user, 'sku-mug');
    const payLine = logs.find((l) => l.route === 'checkout_pay' && l.checkoutId === checkoutId);
    assert.ok(payLine, 'a log line for the pay request');
    assert.equal(payLine.orderId, orderId);
    assert.ok(payLine.requestId && payLine.status === 200 && typeof payLine.ms === 'number');
    assert.ok(logs.every((l) => l.requestId || l.msg !== 'request'));
    // The same ids go on after the answer: the order, the fallbacks of the test above, and every capture.
    const created = logs.find((l) => l.msg === 'order created' && l.orderId === orderId);
    assert.deepEqual([created.requestId, created.checkoutId], [payLine.requestId, checkoutId]);
    const fallback = logs.find((l) => l.msg === 'payment fallback');
    assert.ok(fallback.requestId && fallback.checkoutId && fallback.orderId);
    await req('POST', '/admin/ship', { admin: ADMIN });
    let captured;
    for (let i = 0; i < 200 && !captured; i++) {
      await new Promise((r) => setTimeout(r, 20));
      captured = logs.find((l) => l.msg === 'payment captured' && l.orderId === orderId);
    }
    assert.equal(captured.requestId, payLine.requestId, 'from the click to the capture');
  });
});

it('the server keeps an idle connection longer than a balancer does, so it never closes one under a request', async () => {
  const own = await startServer({ port: 0 });
  try {
    for (const url of [`${own.url}/health`]) {
      const res = await fetch(url);
      await res.arrayBuffer();
      assert.equal(res.headers.get('keep-alive'), 'timeout=65', 'a balancer usually keeps its connections for 60 s');
    }
  } finally {
    await own.close();
  }
});
