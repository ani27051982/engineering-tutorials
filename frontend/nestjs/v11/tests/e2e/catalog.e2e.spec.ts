/**
 * End-to-end tests for catalog.e2e.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import request from 'supertest';
import { createApp } from '../support/app';

/** Every catalogue route and status code in api.md, over real HTTP. */
describe('e2e: catalogue (public)', () => {
  let app: INestApplication;
  let http: ReturnType<typeof request>;

  beforeAll(async () => {
    app = await createApp();
    http = request(app.getHttpServer());
  });
  afterAll(() => app.close());

  it('GET /api/health is 200 ok', () => http.get('/api/health').expect(200, { status: 'ok' }));

  it('GET /api/products defaults to all products by name', async () => {
    const res = await http.get('/api/products').expect(200);
    expect(res.body).toHaveLength(12);
    expect(res.body[0]).toEqual({ id: 11, name: 'Building Blocks Set', category: 'toys', priceCents: 4999, stock: 1, rating: 49 });
  });

  it('GET /api/products filters, searches and sorts', async () => {
    const res = await http.get('/api/products').query({ search: 'o', category: 'books', sort: 'price-asc' }).expect(200);
    expect(res.body.map((p: { id: number }) => p.id)).toEqual([1, 2, 3]);
    const none = await http.get('/api/products?category=garden').expect(200);
    expect(none.body).toEqual([]);
  });

  it('GET /api/products with an unknown sort is 400', () =>
    http.get('/api/products?sort=cheapest').expect(400, { statusCode: 400, message: 'Unknown sort cheapest', error: 'Bad Request' }));

  it('GET /api/products/:id is 200, 404 or 400', async () => {
    await http.get('/api/products/7').expect(200).expect((res) => expect(res.body.name).toBe("Chef's Knife"));
    await http.get('/api/products/999').expect(404).expect((res) => expect(res.body.error).toBe('Not Found'));
    await http
      .get('/api/products/abc')
      .expect(400, { statusCode: 400, message: 'Validation failed (numeric string is expected)', error: 'Bad Request' });
  });

  it('GET /api/categories is 200', () => http.get('/api/categories').expect(200, ['books', 'electronics', 'kitchen', 'toys']));

  it('answers 404 for an unknown route', () => http.get('/api/nope').expect(404));
});
