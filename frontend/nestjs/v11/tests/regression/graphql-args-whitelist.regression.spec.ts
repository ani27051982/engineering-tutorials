/**
 * Regression tests for graphql-args-whitelist.regression.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import { GraphQLSchemaHost } from '@nestjs/graphql';
import { graphql } from 'graphql';
import { createApp } from '../support/app';

/**
 * Bug guarded: the global ValidationPipe runs with `whitelist: true` and also
 * validates GraphQL @ArgsType classes. A field without a class-validator
 * decorator is silently stripped, so `products(search: "kite")` returned
 * every product. ProductsArgs must keep @IsOptional()/@IsString().
 */
describe('regression: GraphQL arguments survive the whitelisting ValidationPipe', () => {
  let app: INestApplication;
  beforeAll(async () => {
    app = await createApp();
  });
  afterAll(() => app.close());

  it('filters by search and category', async () => {
    const result = await graphql({
      schema: app.get(GraphQLSchemaHost).schema,
      source: '{ products(search: "kite", category: "toys", sort: "price-desc") { name } }',
      contextValue: { req: { headers: {} } },
    });
    expect(result.data).toEqual({ products: [{ name: 'Kite' }] });
  });
});
