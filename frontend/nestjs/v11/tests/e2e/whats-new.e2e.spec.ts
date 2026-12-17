/**
 * End-to-end tests for whats-new.e2e.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication } from '@nestjs/common';
import request from 'supertest';
import { createApp } from '../support/app';

/** The Nest 11 demos, over HTTP. */
describe('e2e: what’s new in NestJS 11', () => {
  let app: INestApplication;
  let http: ReturnType<typeof request>;

  beforeAll(async () => {
    app = await createApp();
    http = request(app.getHttpServer());
  });
  afterAll(() => app.close());

  it('GET /api/whats-new lists the features', async () => {
    const res = await http.get('/api/whats-new').expect(200);
    expect(res.body.version).toBe('11');
    expect(res.body.features.map((f: { id: string }) => f.id)).toContain('express-5');
  });

  it('Express 5 named wildcard: GET /api/whats-new/docs/*path gets the segments as an array', async () => {
    await http.get('/api/whats-new/docs/guide/getting-started').expect(200, {
      segments: ['guide', 'getting-started'],
      path: 'guide/getting-started',
    });
    await http.get('/api/whats-new/docs/faq').expect(200, { segments: ['faq'], path: 'faq' });
  });

  it('`*path` needs at least one segment, so /docs alone is a 404', () => http.get('/api/whats-new/docs').expect(404));

  it('GET /api/whats-new/json-log returns the JSON line ConsoleLogger printed', async () => {
    const write = jest.spyOn(process.stdout, 'write').mockImplementation(() => true);
    try {
      const res = await http.get('/api/whats-new/json-log?message=hello').expect(200);
      expect(res.body.parsed).toMatchObject({ level: 'log', context: 'WhatsNew', message: 'hello' });
      expect(JSON.parse(res.body.line)).toEqual(res.body.parsed);
    } finally {
      write.mockRestore();
    }
  });

  it('GET /api/whats-new/runtime checks the Node.js minimum (20)', async () => {
    const res = await http.get('/api/whats-new/runtime').expect(200);
    expect(res.body).toEqual({ node: process.versions.node, nodeMajor: Number(process.versions.node.split('.')[0]), meetsMinimum: true });
  });

  it('GET /api/whats-new/cached-clock is answered from the Keyv store the second time', async () => {
    const first = (await http.get('/api/whats-new/cached-clock').expect(200)).body;
    const second = (await http.get('/api/whats-new/cached-clock').expect(200)).body;
    expect(second).toEqual(first);
    expect(first.reads).toBe(1);
  });
});
