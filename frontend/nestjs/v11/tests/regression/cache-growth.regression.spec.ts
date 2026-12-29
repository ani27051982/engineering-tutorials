/**
 * Regression tests for cache-growth.regression.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import request from 'supertest';
import Keyv from 'keyv';
import { createApp, tokenFor } from '../support/app';

/**
 * Bug guarded: CacheInterceptor's default key is the whole URL, query string
 * included, and `new Keyv()` keeps its entries in a Map that drops an expired
 * one only when the same key is read again. Every `?n=1`, `?n=2`, ... on a
 * public cached route therefore stayed in memory for good. (Nest 10's
 * cache-manager 5 store was an LRU with at most 500 entries.)
 */
describe('regression: a cached route keeps one entry, whatever the query string', () => {
  let app: INestApplication;
  beforeAll(async () => {
    app = await createApp();
  });
  afterEach(() => jest.restoreAllMocks());
  afterAll(() => app.close());

  it('stores /cached-clock and /dashboard under one fixed key each', async () => {
    const stored = jest.spyOn(Keyv.prototype, 'set');
    const http = request(app.getHttpServer());
    const token = await tokenFor(app, 'cache@example.com');
    for (let n = 0; n < 5; n++) {
      await http.get(`/api/whats-new/cached-clock?n=${n}`).expect(200);
      await http.get(`/api/dashboard?n=${n}`).set('Authorization', `Bearer ${token}`).expect(200);
    }
    expect([...new Set(stored.mock.calls.map(([key]) => key))].sort()).toEqual(['cached-clock', 'dashboard']);
  });
});
