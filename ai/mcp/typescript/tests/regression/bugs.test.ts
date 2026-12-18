// Named regressions. Each test name says what must keep working; the comment says what went
// wrong (in this code, or in the SDK behaviour the lessons depend on).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import type { AuthInfo } from '@modelcontextprotocol/sdk/server/auth/types.js';
import { ElicitRequestSchema, ErrorCode, McpError, type CallToolResult } from '@modelcontextprotocol/sdk/types.js';
import { Catalogue } from '../../shared/catalogue.js';
import { CLIENT_INFO, linkInMemory } from '../../shared/harness.js';
import { createLibraryServer } from '../../01-first-server/server.js';
import { connectStdio, stdioParams } from '../../03-transports/connect.js';
import { createAdvancedClient } from '../../04-advanced-features/client.js';
import { withOrderedDelivery } from '../../04-advanced-features/ordered-transport.js';
import { createAdvancedLibraryServer } from '../../04-advanced-features/server.js';
import { DEMO_TOKENS, FakeTokenVerifier } from '../../05-security/auth.js';
import { rawInitialize } from '../../05-security/demo.js';
import { startSecureHttpServer } from '../../05-security/secure-http.js';
import { createBatchingPair } from '../support/batching-transport.js';

const NOISY = fileURLToPath(new URL('../support/noisy-stdio-server.ts', import.meta.url));
const text = (r: CallToolResult) => (r.content[0]?.type === 'text' ? r.content[0].text : '');

describe('[regression] named bugs', () => {
  it('unknown tools and bad arguments are isError results, not JSON-RPC errors (SDK 1.32 behaviour)', async () => {
    // A client written for older SDKs caught McpError for these and missed the isError result.
    const { client, close } = await linkInMemory(createLibraryServer());
    try {
      const unknown = (await client.callTool({ name: 'nope', arguments: {} })) as CallToolResult;
      assert.deepEqual([unknown.isError, text(unknown)], [true, 'MCP error -32602: Tool nope not found']);
      const bad = (await client.callTool({ name: 'reserve_book', arguments: {} })) as CallToolResult;
      assert.equal(bad.isError, true);
      assert.match(text(bad), /Input validation error/);
    } finally {
      await close();
    }
  });

  it('an aborted request rejects with McpError RequestTimeout, not a DOM AbortError', async () => {
    // Code that checked `err.name === "AbortError"` never matched.
    const server = createLibraryServer();
    server.registerTool('wait', {}, (extra) => new Promise((resolve) => extra.signal.addEventListener('abort', () => resolve({ content: [] }))));
    const { client, close } = await linkInMemory(server);
    try {
      const c = new AbortController();
      const p = client.callTool({ name: 'wait', arguments: {} }, undefined, { signal: c.signal });
      c.abort(new Error('user left'));
      await assert.rejects(p, (e: unknown) => e instanceof McpError && e.code === ErrorCode.RequestTimeout && e.message.includes('user left'));
    } finally {
      await close();
    }
  });

  it('two concurrent reserve_book calls for one book reserve it exactly once', async () => {
    // A check-then-await-then-write version let both calls succeed.
    const { client, close } = await linkInMemory(createLibraryServer(new Catalogue()));
    try {
      const results = (await Promise.all(
        [1, 2, 3].map(() => client.callTool({ name: 'reserve_book', arguments: { id: 'bk-005' } }))
      )) as CallToolResult[];
      assert.equal(results.filter((r) => !r.isError).length, 1);
    } finally {
      await close();
    }
  });

  it('progress notifications batched with the response are lost unless delivery is ordered', async () => {
    // The client handles responses synchronously and notifications in a microtask; when both
    // arrive in one read, the response deletes the progress handler first (see ordered-transport.ts).
    for (const ordered of [false, true]) {
      const server = createAdvancedLibraryServer(new Catalogue());
      const [clientSide, serverSide] = createBatchingPair();
      const client = createAdvancedClient({});
      client.onerror = () => {}; // the SDK reports each dropped notification here
      await server.connect(serverSide);
      await client.connect(ordered ? withOrderedDelivery(clientSide) : clientSide);
      let seen = 0;
      await client.callTool({ name: 'export_catalogue', arguments: {} }, undefined, { onprogress: () => (seen += 1) });
      await client.close();
      await server.close();
      assert.equal(seen, ordered ? 6 : 0, ordered ? 'ordered delivery' : 'plain delivery');
    }
  });

  it('an empty elicitation capability still means form mode, so reserve_with_confirmation works', async () => {
    // The tool checks `elicitation.form`. Older clients send `elicitation: {}`; the SDK's
    // capability schema normalises that to { form: {} } at initialize, and this pins it.
    const server = createAdvancedLibraryServer(new Catalogue());
    const client = new Client(CLIENT_INFO, { capabilities: { elicitation: {} } });
    client.setRequestHandler(ElicitRequestSchema, async () => ({ action: 'accept', content: { confirm: true, branch: 'central' } }));
    const { close } = await linkInMemory(server, {}, undefined, client);
    try {
      assert.deepEqual(server.server.getClientCapabilities()?.elicitation, { form: {} });
      const r = (await client.callTool({ name: 'reserve_with_confirmation', arguments: { id: 'bk-001' } })) as CallToolResult;
      assert.equal((r.structuredContent as { status: string }).status, 'reserved');
    } finally {
      await close();
    }
  });

  it('requireBearerAuth rejects a verified token that has no expiresAt', async () => {
    // A verifier that "forgot" expiresAt made every request 401 with "Token has no expiration time".
    const base = new FakeTokenVerifier();
    const srv = await startSecureHttpServer({
      verifier: {
        verifyAccessToken: async (token: string): Promise<AuthInfo> => {
          const { expiresAt: _dropped, ...rest } = await base.verifyAccessToken(token);
          return rest;
        }
      }
    });
    try {
      const r = await rawInitialize(srv.url, DEMO_TOKENS.librarian);
      assert.equal(r.status, 401);
      assert.match(r.wwwAuthenticate ?? '', /Token has no expiration time/);
    } finally {
      await srv.close();
    }
  });

  it('console.log inside a stdio server does not corrupt the protocol stream', async () => {
    // Before serveStdio redirected console.log, this line went to stdout and the client failed to
    // parse it as JSON-RPC.
    const conn = await connectStdio(stdioParams(NOISY));
    try {
      const r = (await conn.client.callTool({ name: 'noisy', arguments: {} })) as CallToolResult;
      assert.equal(text(r), 'still fine');
    } finally {
      await conn.close();
    }
    assert.match(conn.stderr(), /debug output that must not reach stdout/);
  });

  it('templated resource reads do not match the static index URI and vice versa', async () => {
    // catalogue://books (static) and catalogue://books/{id} (template) must not shadow each other.
    const { client, close } = await linkInMemory(createLibraryServer());
    try {
      const index = await client.readResource({ uri: 'catalogue://books' });
      const one = await client.readResource({ uri: 'catalogue://books/bk-001' });
      const a = index.contents[0];
      const b = one.contents[0];
      assert.ok(a && 'text' in a && Array.isArray(JSON.parse(a.text)));
      assert.ok(b && 'text' in b && JSON.parse(b.text).id === 'bk-001');
    } finally {
      await close();
    }
  });
});
