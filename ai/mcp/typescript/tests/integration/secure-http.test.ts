// Integration: lesson 05's bearer auth and scopes over a real local HTTP server.
// Author: Animesh Kumar Dubey
import { after, before, describe, it } from 'node:test';
import assert from 'node:assert/strict';
import type { CallToolResult } from '@modelcontextprotocol/sdk/types.js';
import { Catalogue } from '../../shared/catalogue.js';
import { connectHttp } from '../../03-transports/connect.js';
import type { RunningHttpServer } from '../../03-transports/http-server.js';
import { DEMO_TOKENS } from '../../05-security/auth.js';
import { rawInitialize } from '../../05-security/demo.js';
import { startSecureHttpServer } from '../../05-security/secure-http.js';
import type { AuditEntry } from '../../05-security/secure-server.js';

describe('[integration] secure HTTP server', () => {
  let srv: RunningHttpServer;
  const audit: AuditEntry[] = [];
  const catalogue = new Catalogue();
  before(async () => {
    srv = await startSecureHttpServer({ catalogue, audit: (e) => audit.push(e) });
  });
  after(() => srv.close());

  const bearer = (token: string) => ({ authorization: `Bearer ${token}` });

  it('401 with a WWW-Authenticate challenge when the token is missing, unknown or expired', async () => {
    const missing = await rawInitialize(srv.url);
    assert.equal(missing.status, 401);
    assert.match(missing.wwwAuthenticate ?? '', /^Bearer error="invalid_token"/);
    assert.match(missing.wwwAuthenticate ?? '', /resource_metadata="https:\/\/library\.example\/\.well-known\/oauth-protected-resource"/);
    assert.equal((await rawInitialize(srv.url, 'not-a-token')).status, 401);
    const expired = await rawInitialize(srv.url, DEMO_TOKENS.expired);
    assert.equal(expired.status, 401);
    assert.match(expired.wwwAuthenticate ?? '', /Token has expired/);
  });

  it('401 for a token issued to another resource (audience check)', async () => {
    const r = await rawInitialize(srv.url, DEMO_TOKENS.otherAudience);
    assert.equal(r.status, 401);
    assert.match(r.wwwAuthenticate ?? '', /not issued for this resource/);
  });

  it('403 insufficient_scope for a valid token without the read scope', async () => {
    const r = await rawInitialize(srv.url, DEMO_TOKENS.noScopes);
    assert.equal(r.status, 403);
    assert.match(r.wwwAuthenticate ?? '', /insufficient_scope.*scope="catalogue:read"/);
  });

  it('a reader can search but sees no reserve tool and cannot call it', async () => {
    const conn = await connectHttp(srv.url, {}, bearer(DEMO_TOKENS.reader));
    try {
      assert.deepEqual((await conn.client.listTools()).tools.map((t) => t.name), ['search_books']);
      const r = (await conn.client.callTool({ name: 'reserve_book', arguments: { id: 'bk-002' } })) as CallToolResult;
      assert.equal(r.isError, true);
      assert.equal(catalogue.get('bk-002')?.available, true);
    } finally {
      await conn.close();
    }
  });

  it('a librarian can reserve, and the audit log names the client', async () => {
    const conn = await connectHttp(srv.url, {}, bearer(DEMO_TOKENS.librarian));
    try {
      const r = (await conn.client.callTool({ name: 'reserve_book', arguments: { id: 'bk-002' } })) as CallToolResult;
      assert.equal(r.isError, undefined);
      assert.equal(catalogue.get('bk-002')?.available, false);
      assert.deepEqual(audit.at(-1), { clientId: 'librarian-app', tool: 'reserve_book', outcome: 'ok', detail: 'bk-002' });
    } finally {
      await conn.close();
    }
  });
});
