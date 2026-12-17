/**
 * Unit tests for the mobile BFF, the web BFF and the generic gateway, on a
 * virtual clock: shapes, pagination, versions, partial responses, budgets,
 * errors and read-your-writes.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { FULL, NAIVE } from '../../src/client.js';
import { DirectClient } from '../../src/direct.js';
import { GenericGateway } from '../../src/gateway.js';
import { MOBILE, MobileBff, scaleTimeouts } from '../../src/mobile-bff.js';
import { runScreen } from '../../src/observability.js';
import { LocalTransport } from '../../src/transport.js';
import { WebBff, parseConsistencyTokens } from '../../src/web-bff.js';
import { world } from '../helpers.js';

const screen = (w, bff, method, query, req) => w.timers.settle(() => runScreen({ bff, method, query, req }));

describe('mobile BFF', () => {
  it('home: 10 small cards, a cursor to the next page and a "for you" strip in one response', async () => {
    const w = world();
    const bff = new MobileBff({ transport: w.transport, timers: w.timers });
    const r = await screen(w, bff, 'home', { userId: 'ana' });
    assert.equal(r.status, 200);
    assert.equal(r.body.items.length, 10);
    assert.deepEqual(Object.keys(r.body.items[1]).filter((k) => k !== 'off'), ['id', 'name', 'price', 'thumb', 'rating']);
    assert.match(r.body.items[0].price, /^\$\d/);
    assert.match(r.body.items[0].thumb, /\?w=200$/);
    assert.equal(r.body.forYou.length, 4);
    assert.equal(r.body.partial, undefined);
    const next = await screen(w, bff, 'home', { userId: 'ana', cursor: r.body.next });
    assert.equal(next.body.items[0].id, 'p0011');
  });

  it('product: one image sized for the phone, rating, one short review, 4 similar', async () => {
    const w = world();
    const r = await screen(w, new MobileBff({ transport: w.transport, timers: w.timers }), 'product', { id: 'p0042', userId: 'ana' });
    assert.equal(r.body.id, 'p0042');
    assert.match(r.body.image, /\?w=750$/);
    assert.ok(r.body.topReview.text.length <= 140);
    assert.equal(r.body.similar.length, 4);
    assert.ok(Buffer.byteLength(r.text) < 1200);
  });

  it('v1 keeps the old shape for old app builds: page numbers, cents, full image', async () => {
    const w = world();
    const bff = new MobileBff({ transport: w.transport, timers: w.timers });
    const r = await screen(w, bff, 'homeV1', { page: 2 });
    assert.equal(r.body.products.length, 20);
    assert.equal(r.body.products[0].id, 'p0021');
    assert.equal(typeof r.body.products[0].priceCents, 'number');
    assert.equal(r.body.hasMore, true);
    const d = await screen(w, bff, 'productV1', { id: 'p0003' });
    assert.deepEqual(Object.keys(d.body), ['id', 'title', 'priceCents', 'imageUrl', 'description']);
  });

  it('a slow recommendations service drops only the optional sections, inside the budget', async () => {
    const w = world({ latency: { catalog: 10, pricing: 5, reviews: 12, recommendations: 2000 } });
    const r = await screen(w, new MobileBff({ transport: w.transport, timers: w.timers }), 'product', { id: 'p0042', userId: 'ana' });
    assert.equal(r.status, 200);
    assert.deepEqual(r.body.partial, ['similar']);
    assert.deepEqual(r.body.similar, []);
    assert.equal(r.ms, 150, 'cut at the recommendations call deadline');
  });

  it('a slow critical service fails the screen fast with 504, not at the slow service\'s pace', async () => {
    const w = world({ latency: { catalog: 900, pricing: 5, reviews: 12, recommendations: 30 } });
    const r = await screen(w, new MobileBff({ transport: w.transport, timers: w.timers }), 'product', { id: 'p0042', userId: 'ana' });
    assert.equal(r.status, 504);
    assert.equal(r.ms, 200);
  });

  it('rejects a cursor that is not ours, and answers 404 for an unknown product', async () => {
    const w = world();
    const bff = new MobileBff({ transport: w.transport, timers: w.timers });
    assert.equal((await screen(w, bff, 'home', { userId: 'ana', cursor: 'not-a-cursor!' })).status, 400);
    assert.equal((await screen(w, bff, 'home', { userId: 'ana', cursor: Buffer.from('{"o":-5}').toString('base64url') })).status, 400);
    assert.equal((await screen(w, bff, 'product', { id: 'p1999x', userId: 'ana' })).status, 404);
    assert.equal((await screen(w, bff, 'product', { id: 'p9999', userId: 'ana' })).status, 404);
  });

  it('scaleTimeouts multiplies every time limit', () => {
    const s = scaleTimeouts(MOBILE, 5);
    assert.equal(s.budgetMs, 4000);
    assert.equal(s.deadlines.recommendations.similar, 750);
    assert.equal(scaleTimeouts(MOBILE, 1), MOBILE);
  });
});

describe('web BFF', () => {
  it('products: page numbers with totals, 24 rich cards and 12 recommended cards', async () => {
    const w = world();
    const r = await screen(w, new WebBff({ transport: w.transport, timers: w.timers }), 'products', { userId: 'ana', page: 3 });
    assert.equal(r.body.items.length, 24);
    assert.equal(r.body.items[0].id, 'p0049');
    assert.equal(r.body.totalItems, 2000);
    assert.equal(r.body.totalPages, 84);
    assert.equal(r.body.recommended.length, 12);
    assert.ok(r.body.items[0].blurb.length <= 160);
    assert.deepEqual(Object.keys(r.body.items[0].price), ['amount', 'was', 'discountPct']);
  });

  it('validates page and pageSize', async () => {
    const w = world();
    const bff = new WebBff({ transport: w.transport, timers: w.timers });
    assert.equal((await screen(w, bff, 'products', { userId: 'ana', page: 0 })).status, 400);
    assert.equal((await screen(w, bff, 'products', { userId: 'ana', pageSize: 49 })).status, 400);
  });

  it('product: every image in two sizes, the histogram, 5 reviews and 12 similar cards in 3 batch calls', async () => {
    const w = world();
    const r = await screen(w, new WebBff({ transport: w.transport, timers: w.timers }), 'product', { id: 'p0042', userId: 'ana' });
    assert.equal(r.body.product.images.length, 5);
    assert.equal(r.body.rating.histogram.length, 5);
    assert.equal(r.body.reviews.items.length, 5);
    assert.equal(r.body.similar.length, 12);
    assert.equal(r.ctx.stats.calls, 8);
  });

  it('the same page without batching or coalescing makes 41 calls (N+1)', async () => {
    const w = world();
    const r = await screen(w, new WebBff({ transport: w.transport, timers: w.timers, options: NAIVE }), 'product', { id: 'p0042', userId: 'ana' });
    assert.equal(r.ctx.stats.calls, 41);
  });

  it('a review POST returns a consistency token, retries are deduplicated by Idempotency-Key', async () => {
    const w = world();
    const bff = new WebBff({ transport: w.transport, timers: w.timers });
    const q = { id: 'p0042', userId: 'zoe', stars: 5, text: 'Great', idempotencyKey: 'k1' };
    const a = await screen(w, bff, 'addReview', q);
    const b = await screen(w, bff, 'addReview', q);
    assert.equal(a.body.consistencyToken, 'reviews:p0042:2');
    assert.equal(b.body.duplicate, true);
    assert.equal(b.body.review.id, a.body.review.id);
    assert.equal((await screen(w, bff, 'addReview', { ...q, stars: 9 })).status, 400);
    assert.equal((await screen(w, bff, 'addReview', { ...q, idempotencyKey: undefined })).status, 400);
  });

  it('parses consistency tokens and ignores malformed parts', () => {
    const m = parseConsistencyTokens('reviews:p0042:7, pricing:p0001:2,reviews:p0042:3,junk,reviews:x:1');
    assert.deepEqual([...m], [['reviews:p0042', 7], ['pricing:p0001', 2]]);
    assert.equal(parseConsistencyTokens(undefined).size, 0);
  });
});

describe('generic gateway and direct calls', () => {
  it('the gateway returns the union shape for everyone and waits for every part', async () => {
    const w = world({ latency: { catalog: 10, pricing: 5, reviews: 12, recommendations: 600 } });
    const r = await screen(w, new GenericGateway({ transport: w.transport, timers: w.timers }), 'product', { id: 'p0042', userId: 'ana' });
    assert.equal(r.status, 200);
    assert.equal(typeof r.body.supplierId, 'string', 'internal fields leak to every client');
    assert.equal(r.body.reviews.length, 10);
    assert.ok(r.ms >= 600);
  });

  it('the gateway fails the whole screen when an optional part times out', async () => {
    const w = world({ latency: { catalog: 10, pricing: 5, reviews: 12, recommendations: 2000 } });
    const r = await screen(w, new GenericGateway({ transport: w.transport, timers: w.timers }), 'products', { userId: 'ana' });
    assert.equal(r.status, 504);
    assert.equal(r.ms, 1000);
  });

  it('a phone calling services itself makes 6 round trips for the home screen and gets raw documents', async () => {
    const w = world();
    const d = new DirectClient({ kind: 'mobile', transport: new LocalTransport({ services: w.services }) });
    const r = await d.home({ userId: 'ana' });
    assert.equal(r.roundTrips, 6);
    assert.ok(r.bytes > 10 * 1823, 'an order of magnitude more than the mobile BFF');
    assert.equal(typeof r.body.page.list.items[0].warehouse, 'string');
  });

  it('FULL is the default and every BFF keeps its own caches', () => {
    const w = world();
    const a = new MobileBff({ transport: w.transport, timers: w.timers });
    const b = new MobileBff({ transport: w.transport, timers: w.timers, options: FULL });
    assert.notEqual(a.clients.catalog.cache, b.clients.catalog.cache);
    assert.equal(a.clients.catalog.options.batching, true);
    assert.equal(a.clients.pricing.options.cacheTtlMs.getMany, 1000);
  });
});
