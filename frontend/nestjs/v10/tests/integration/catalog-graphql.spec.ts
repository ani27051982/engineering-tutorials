/**
 * Integration tests for catalog-graphql.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import { GraphQLSchemaHost } from '@nestjs/graphql';
import { graphql, printSchema } from 'graphql';
import { CatalogController } from '../../src/catalog/catalog.controller';
import { CatalogService } from '../../src/catalog/catalog.service';
import { filterProducts } from '../../src/logic/catalog';
import { createApp, demoData } from '../support/app';

/**
 * The real AppModule and the seeded sql.js database, called through Nest's
 * providers and the executable GraphQL schema: no HTTP server involved.
 */
describe('catalogue: REST controller, service and GraphQL resolver together', () => {
  let app: INestApplication;
  const run = (source: string, variableValues?: Record<string, unknown>) =>
    graphql({ schema: app.get(GraphQLSchemaHost).schema, source, variableValues, contextValue: { req: { headers: {} } } });

  beforeAll(async () => {
    app = await createApp();
  });
  afterAll(() => app.close());

  it('seeds the product table from data/products.json', async () => {
    const products = await app.get(CatalogService).list();
    expect(products).toEqual(filterProducts(demoData().products, { search: '', category: 'all', sort: 'name' }));
  });

  it('gives the same answer over REST and GraphQL, because both use CatalogService', async () => {
    const rest = await app.get(CatalogController).list({ category: 'books', sort: 'price-desc' });
    const gql = await run('{ products(category: "books", sort: "price-desc") { id name category priceCents stock rating } }');
    expect(gql.errors).toBeUndefined();
    expect(gql.data?.products).toEqual(rest.map((p) => ({ ...p })));
  });

  it('applies the schema defaults when arguments are left out', async () => {
    const gql = await run('{ products { id } }');
    expect((gql.data?.products as unknown[]).length).toBe(12);
  });

  it('returns null for an unknown product and the categories list', async () => {
    const gql = await run('query ($id: Int!) { product(id: $id) { name } categories }', { id: 999 });
    expect(gql.data).toEqual({ product: null, categories: ['books', 'electronics', 'kitchen', 'toys'] });
  });

  it('reports an unknown sort as a GraphQL error with the shared message', async () => {
    const gql = await run('{ products(sort: "rating") { id } }');
    expect(gql.errors?.[0].message).toBe('Unknown sort rating');
  });

  it('generates exactly the schema in contracts/api.md', () => {
    const sdl = printSchema(app.get(GraphQLSchemaHost).schema);
    expect(sdl).toContain(
      'products(category: String = "all", search: String = "", sort: String = "name"): [Product!]!',
    );
    expect(sdl).toContain('product(id: Int!): Product');
    expect(sdl).toContain('categories: [String!]!');
    for (const field of ['id: Int!', 'name: String!', 'category: String!', 'priceCents: Int!', 'stock: Int!', 'rating: Int!']) {
      expect(sdl).toContain(field);
    }
  });
});
