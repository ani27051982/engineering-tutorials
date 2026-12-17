/**
 * Regression tests for express5-wildcard.regression.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import request from 'supertest';
import { createApp } from '../support/app';

/**
 * Bug guarded: after the move to Express 5, an unnamed wildcard (`docs/*`)
 * or reading the wildcard as a string (`req.params[0]`, the Express 4 way)
 * broke nested documentation URLs. The route must match several segments and
 * hand them over as an array.
 */
describe('regression: Express 5 named wildcard matches nested paths', () => {
  let app: INestApplication;
  beforeAll(async () => {
    app = await createApp();
  });
  afterAll(() => app.close());

  it('keeps every segment, URL-decoded', async () => {
    const res = await request(app.getHttpServer()).get('/api/whats-new/docs/a/b%20c/d').expect(200);
    expect(res.body).toEqual({ segments: ['a', 'b c', 'd'], path: 'a/b c/d' });
  });
});
