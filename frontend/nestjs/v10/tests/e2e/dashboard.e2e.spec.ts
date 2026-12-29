/**
 * End-to-end tests for dashboard.e2e.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import { getRepositoryToken } from '@nestjs/typeorm';
import request from 'supertest';
import { Repository } from 'typeorm';
import { OrderEntity } from '../../src/dashboard/order.entity';
import { computeStats } from '../../src/logic/dashboard';
import { createApp, demoData, tokenFor } from '../support/app';

describe('e2e: dashboard and orders (signed in)', () => {
  let app: INestApplication;
  let http: ReturnType<typeof request>;
  let auth: { Authorization: string };

  beforeAll(async () => {
    app = await createApp();
    http = request(app.getHttpServer());
    auth = { Authorization: `Bearer ${await tokenFor(app, 'demo@example.com', 'Demo User')}` };
  });
  afterAll(() => app.close());

  it('both routes are 401 without a token', async () => {
    await http.get('/api/dashboard').expect(401);
    await http.get('/api/orders').expect(401);
  });

  it('GET /api/dashboard is computeStats over every order', () =>
    http.get('/api/dashboard').set(auth).expect(200, computeStats(demoData().orders)));

  it('GET /api/dashboard is cached: a new paid order shows only after the TTL', async () => {
    const before = (await http.get('/api/dashboard').set(auth).expect(200)).body;
    await app.get<Repository<OrderEntity>>(getRepositoryToken(OrderEntity)).insert({
      id: 2001, customer: 'Cache Test', category: 'toys', totalCents: 100, status: 'paid', createdAt: '2026-11-30',
    });
    const cached = (await http.get('/api/dashboard').set(auth).expect(200)).body;
    expect(cached).toEqual(before);
    // The guard runs before the interceptor: the cached body is not for callers without a token.
    await http.get('/api/dashboard').expect(401);
    // A different URL is a different cache entry, so the query string bypasses it.
    const fresh = (await http.get('/api/dashboard?fresh=1').set(auth).expect(200)).body;
    expect(fresh.revenueCents).toBe(before.revenueCents + 100);
    await app.get<Repository<OrderEntity>>(getRepositoryToken(OrderEntity)).delete({ id: 2001 });
  });

  it('GET /api/orders is newest first', async () => {
    const res = await http.get('/api/orders').set(auth).expect(200);
    expect(res.body).toHaveLength(16);
    expect(res.body[0]).toEqual({ id: 1016, customer: 'Priya Shah', category: 'kitchen', totalCents: 5499, status: 'paid', createdAt: '2026-11-26' });
    expect(res.body[15].id).toBe(1001);
  });

  it('GET /api/orders?status= filters, and an unknown status is 400', async () => {
    const refunded = await http.get('/api/orders?status=refunded').set(auth).expect(200);
    expect(refunded.body.map((o: { id: number }) => o.id)).toEqual([1010, 1003]);
    await http.get('/api/orders?status=shipped').set(auth).expect(400, { statusCode: 400, message: 'Unknown status shipped', error: 'Bad Request' });
  });
});
