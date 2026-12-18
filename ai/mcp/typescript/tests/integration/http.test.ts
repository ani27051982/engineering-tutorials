// Integration: Streamable HTTP on a real local port, stateful and stateless (lessons 01-04).
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { StreamableHTTPClientTransport } from '@modelcontextprotocol/sdk/client/streamableHttp.js';
import { LATEST_PROTOCOL_VERSION, type CallToolResult } from '@modelcontextprotocol/sdk/types.js';
import { Catalogue } from '../../shared/catalogue.js';
import { CLIENT_INFO } from '../../shared/harness.js';
import { createLibraryServer } from '../../01-first-server/server.js';
import { LibraryClient } from '../../02-client/library-client.js';
import { connectHttp } from '../../03-transports/connect.js';
import { startHttpServer, type HttpServerOptions } from '../../03-transports/http-server.js';
import { createAdvancedClient } from '../../04-advanced-features/client.js';
import { FakeSamplingModel, ScriptedUser } from '../../04-advanced-features/fakes.js';
import { withOrderedDelivery } from '../../04-advanced-features/ordered-transport.js';
import { createAdvancedLibraryServer } from '../../04-advanced-features/server.js';

async function withHttp(options: HttpServerOptions, fn: (url: URL, srv: Awaited<ReturnType<typeof startHttpServer>>) => Promise<void>) {
  const srv = await startHttpServer(options);
  try {
    await fn(srv.url, srv);
  } finally {
    await srv.close();
  }
}

const initializeBody = {
  jsonrpc: '2.0',
  id: 1,
  method: 'initialize',
  params: { protocolVersion: LATEST_PROTOCOL_VERSION, capabilities: {}, clientInfo: CLIENT_INFO }
};
const post = (url: URL, body: unknown, headers: Record<string, string> = {}) =>
  fetch(url, {
    method: 'POST',
    headers: { 'content-type': 'application/json', accept: 'application/json, text/event-stream', ...headers },
    body: JSON.stringify(body)
  });

describe('[integration] streamable HTTP, stateful', () => {
  it('issues a session id and keeps one server per session', async () => {
    const shared = new Catalogue();
    await withHttp({ mode: 'stateful', createServer: () => createLibraryServer(shared) }, async (url, srv) => {
      const a = await connectHttp(url);
      const b = await connectHttp(url);
      try {
        assert.ok(a.transport.sessionId && b.transport.sessionId);
        assert.notEqual(a.transport.sessionId, b.transport.sessionId);
        assert.equal(srv.openSessions(), 2);
        assert.equal(srv.serversCreated(), 2);
        const libA = new LibraryClient(a.client);
        assert.equal((await libA.reserveBook('bk-001')).ok, true);
        assert.equal((await new LibraryClient(b.client).reserveBook('bk-001')).ok, false, 'shared catalogue');
        assert.equal(srv.serversCreated(), 2, 'later requests reuse the session server');
      } finally {
        await a.close();
        await b.close();
      }
      assert.equal(srv.openSessions(), 0, 'DELETE ended both sessions');
    });
  });

  it('answers 404 for an ended session and 400 for a non-initialize request without one', async () => {
    await withHttp({ mode: 'stateful', createServer: () => createLibraryServer() }, async (url) => {
      const conn = await connectHttp(url);
      const sid = conn.transport.sessionId ?? '';
      await conn.close();
      const after = await post(url, { jsonrpc: '2.0', id: 2, method: 'tools/list' }, { 'mcp-session-id': sid, 'mcp-protocol-version': LATEST_PROTOCOL_VERSION });
      assert.equal(after.status, 404);
      const noSession = await post(url, { jsonrpc: '2.0', id: 3, method: 'tools/list' });
      assert.equal(noSession.status, 400);
    });
  });

  it('rejects a Host header that is not localhost (DNS rebinding protection)', async () => {
    await withHttp({ mode: 'stateful', createServer: () => createLibraryServer() }, async (url) => {
      const { request } = await import('node:http');
      const status = await new Promise<number>((resolve, reject) => {
        const req = request(url, { method: 'POST', headers: { host: 'evil.example', 'content-type': 'application/json' } }, (res) => {
          res.resume();
          resolve(res.statusCode ?? 0);
        });
        req.on('error', reject);
        req.end(JSON.stringify(initializeBody));
      });
      assert.equal(status, 403);
    });
  });

  it('streams sampling, elicitation and progress over SSE within one session', async () => {
    await withHttp({ mode: 'stateful', createServer: () => createAdvancedLibraryServer(new Catalogue()) }, async (url) => {
      const client = createAdvancedClient({
        sample: new FakeSamplingModel().handle,
        elicit: new ScriptedUser([{ action: 'accept', content: { confirm: true, branch: 'north' } }]).handle
      });
      const transport = withOrderedDelivery(new StreamableHTTPClientTransport(url));
      await client.connect(transport);
      try {
        const rec = (await client.callTool({ name: 'recommend_book', arguments: { mood: 'romance' } })) as CallToolResult;
        assert.equal((rec.structuredContent as { book: { id: string } }).book.id, 'bk-001');
        const res = (await client.callTool({ name: 'reserve_with_confirmation', arguments: { id: 'bk-001' } })) as CallToolResult;
        assert.equal((res.structuredContent as { status: string }).status, 'reserved');
        const progress: number[] = [];
        await client.callTool({ name: 'export_catalogue', arguments: {} }, undefined, { onprogress: (p) => progress.push(p.progress) });
        assert.deepEqual(progress, [1, 2, 3, 4, 5, 6]);
      } finally {
        await transport.terminateSession();
        await client.close();
      }
    });
  });
});

describe('[integration] streamable HTTP, stateless', () => {
  it('has no session, builds a server per POST and refuses GET', async () => {
    await withHttp({ mode: 'stateless', createServer: () => createLibraryServer(new Catalogue()) }, async (url, srv) => {
      const conn = await connectHttp(url);
      try {
        assert.equal(conn.transport.sessionId, undefined);
        const before = srv.serversCreated();
        await conn.client.listTools();
        await conn.client.listTools();
        assert.equal(srv.serversCreated() - before, 2);
        assert.equal(srv.openSessions(), 0);
      } finally {
        await conn.close();
      }
      const get = await fetch(url, { headers: { accept: 'text/event-stream' } });
      assert.equal(get.status, 405);
      await get.body?.cancel();
    });
  });

  it('can answer with plain JSON instead of an SSE stream', async () => {
    await withHttp({ mode: 'stateless', jsonResponse: true, createServer: () => createLibraryServer() }, async (url) => {
      const res = await post(url, initializeBody);
      assert.equal(res.status, 200);
      assert.match(res.headers.get('content-type') ?? '', /application\/json/);
      const body = (await res.json()) as { result: { serverInfo: { name: string } } };
      assert.equal(body.result.serverInfo.name, 'library-catalogue');
    });
  });

  it('a client works against both modes without code changes', async () => {
    for (const mode of ['stateful', 'stateless'] as const) {
      await withHttp({ mode, createServer: () => createLibraryServer(new Catalogue()) }, async (url) => {
        const conn = await connectHttp(url);
        try {
          const lib = new LibraryClient(conn.client);
          assert.deepEqual((await lib.searchBooks('dracula')).books.map((b) => b.id), ['bk-006'], mode);
        } finally {
          await conn.close();
        }
      });
    }
  });
});
