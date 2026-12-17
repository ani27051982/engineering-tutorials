/**
 * End-to-end tests for whats-new.e2e.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import request from 'supertest';
import { createApp } from '../support/app';

/** The Nest 10 demos, over HTTP. */
describe('e2e: what’s new in NestJS 10', () => {
  let app: INestApplication;
  let http: ReturnType<typeof request>;

  beforeAll(async () => {
    app = await createApp();
    http = request(app.getHttpServer());
  });
  afterAll(() => app.close());

  it('GET /api/whats-new lists the features', async () => {
    const res = await http.get('/api/whats-new').expect(200);
    expect(res.body.version).toBe('10');
    expect(res.body.features.map((f: { id: string }) => f.id)).toContain('swc-builder');
  });

  it('GET /api/whats-new/build reports the compiler (ts-jest here, swc after make build)', () =>
    http.get('/api/whats-new/build').expect(200, { builder: 'ts-node/ts-jest (no build)' }));

  it('GET /api/whats-new/runtime checks the Node.js minimum', async () => {
    const res = await http.get('/api/whats-new/runtime').expect(200);
    expect(res.body.meetsMinimum).toBe(true);
    expect(res.body.node).toBe(process.versions.node);
  });

  it('GET /api/whats-new/cached-clock is served from @nestjs/cache-manager the second time', async () => {
    const first = (await http.get('/api/whats-new/cached-clock').expect(200)).body;
    const second = (await http.get('/api/whats-new/cached-clock').expect(200)).body;
    expect(second).toEqual(first);
    expect(first.reads).toBe(1);
  });
});
