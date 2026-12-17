/**
 * End-to-end tests for graphql.e2e.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import request from 'supertest';
import { createApp } from '../support/app';

/** GraphQL over HTTP: POST /graphql with a JSON body, no token needed. */
describe('e2e: GraphQL /graphql (public)', () => {
  let app: INestApplication;
  const query = (q: string, variables?: object) =>
    request(app.getHttpServer()).post('/graphql').send({ query: q, variables }).expect(200);

  beforeAll(async () => {
    app = await createApp();
  });
  afterAll(() => app.close());

  it('products with defaults, filters and sort', async () => {
    const all = await query('{ products { id } }');
    expect(all.body.data.products).toHaveLength(12);
    const res = await query('{ products(search: "set", sort: "price-asc") { name priceCents } }');
    expect(res.body.data.products).toEqual([
      { name: 'Pour-Over Coffee Set', priceCents: 2999 },
      { name: 'Building Blocks Set', priceCents: 4999 },
    ]);
  });

  it('product(id) returns the product or null', async () => {
    const res = await query('query P($a: Int!, $b: Int!) { found: product(id: $a) { name } missing: product(id: $b) { name } }', { a: 3, b: 404 });
    expect(res.body.data).toEqual({ found: { name: 'Designing Data-Intensive Applications' }, missing: null });
  });

  it('categories', async () => {
    const res = await query('{ categories }');
    expect(res.body.data.categories).toEqual(['books', 'electronics', 'kitchen', 'toys']);
  });

  it('an unknown sort is an error in the GraphQL response', async () => {
    const res = await query('{ products(sort: "nope") { id } }');
    expect(res.body.data).toBeNull();
    expect(res.body.errors[0].message).toBe('Unknown sort nope');
  });

  it('is not under the /api prefix', () => request(app.getHttpServer()).post('/api/graphql').send({ query: '{ categories }' }).expect(404));
});
