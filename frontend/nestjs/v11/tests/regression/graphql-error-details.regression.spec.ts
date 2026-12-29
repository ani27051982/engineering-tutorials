/**
 * Regression tests for graphql-error-details.regression.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication, Logger } from '@nestjs/common';
import request from 'supertest';
import { CatalogService } from '../../src/catalog/catalog.service';
import { createApp } from '../support/app';

/**
 * Bug guarded: `/graphql` told anonymous callers more than REST does. Apollo
 * Server adds the stack trace (with the server's file paths) to every error
 * unless NODE_ENV is "production" or "test", and passes on the text of an
 * unexpected error, such as a database driver's host name, in every environment.
 */
describe('regression: GraphQL errors do not leak server internals', () => {
  const nodeEnv = process.env.NODE_ENV;
  let app: INestApplication;
  const ask = (query: string) => request(app.getHttpServer()).post('/graphql').send({ query });

  beforeAll(async () => {
    // Jest sets "test", which hides the leak; `npm run start:prod` sets nothing.
    process.env.NODE_ENV = 'development';
    app = await createApp();
  });
  afterEach(() => jest.restoreAllMocks());
  afterAll(async () => {
    process.env.NODE_ENV = nodeEnv;
    await app.close();
  });

  it('sends no stack trace with a client error, and keeps its message', async () => {
    const { body } = await ask('{ products(sort: "nope") { id } }').expect(200);
    expect(body.errors[0].message).toBe('Unknown sort nope');
    expect(JSON.stringify(body)).not.toContain('stacktrace');
  });

  it('replaces the text of an unexpected error, as REST does', async () => {
    jest.spyOn(Logger, 'error').mockImplementation(() => undefined);
    jest.spyOn(process.stderr, 'write').mockImplementation(() => true);
    jest.spyOn(app.get(CatalogService), 'categories').mockRejectedValue(new Error('connect ECONNREFUSED 10.0.0.5:5432'));
    const { body } = await ask('{ categories }').expect(200);
    expect(body.errors).toEqual([
      { message: 'Internal server error', path: ['categories'], extensions: { code: 'INTERNAL_SERVER_ERROR' } },
    ]);
  });
});
