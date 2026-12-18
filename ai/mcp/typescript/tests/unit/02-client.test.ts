// Unit tests for lesson 02 (the LibraryClient), over InMemoryTransport.
// Author: Animesh Kumar Dubey
import { after, before, describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { InMemoryTransport } from '@modelcontextprotocol/sdk/inMemory.js';
import { Server } from '@modelcontextprotocol/sdk/server/index.js';
import { ErrorCode, ListToolsRequestSchema, McpError } from '@modelcontextprotocol/sdk/types.js';
import { Catalogue } from '../../shared/catalogue.js';
import { linkInMemory } from '../../shared/harness.js';
import { createLibraryServer } from '../../01-first-server/server.js';
import { LibraryClient, ToolCallError, classifyFailure } from '../../02-client/library-client.js';
import { addHangingTool } from '../../02-client/demo.js';

async function connected(): Promise<{ lib: LibraryClient; close: () => Promise<void> }> {
  const server = createLibraryServer(new Catalogue());
  addHangingTool(server);
  const [c, s] = InMemoryTransport.createLinkedPair();
  await server.connect(s);
  const lib = await LibraryClient.connect(c);
  return { lib, close: async () => { await lib.close(); await server.close(); } };
}

describe('[unit] 02-client', () => {
  let lib: LibraryClient;
  let close: () => Promise<void>;
  before(async () => ({ lib, close } = await connected()));
  after(() => close());

  it('searchBooks returns typed structured content and passes options through', async () => {
    const r = await lib.searchBooks('a', { availableOnly: true, limit: 1 });
    assert.deepEqual(r.books.map((b) => b.id), ['bk-001']);
    assert.equal(r.total, 5);
  });

  it('reserveBook turns a tool error into a value, not an exception', async () => {
    assert.equal((await lib.reserveBook('bk-002')).ok, true);
    const second = await lib.reserveBook('bk-002');
    assert.equal(second.ok, false);
    assert.match(second.ok ? '' : second.reason, /ALREADY_RESERVED/);
  });

  it('readBook maps resource-not-found to undefined', async () => {
    assert.equal((await lib.readBook('bk-002'))?.available, false);
    assert.equal(await lib.readBook('bk-404'), undefined);
  });

  it('summarisePrompt passes style only when given', async () => {
    const short = await lib.summarisePrompt('bk-005');
    const text = short.messages[1]?.content;
    assert.match(text?.type === 'text' ? text.text : '', /two sentences/);
  });

  it('call() throws ToolCallError for isError results, classified as "tool"', async () => {
    await assert.rejects(lib.call('reserve_book', { id: 'bk-404' }), (e: unknown) => e instanceof ToolCallError && classifyFailure(e) === 'tool');
  });

  it('classifies protocol errors, timeouts and transport loss', async () => {
    const protocol = await lib.client.getPrompt({ name: 'missing' }).catch((e: unknown) => e);
    assert.equal(classifyFailure(protocol), 'protocol');
    const timeout = await lib.call('hang', {}, { timeout: 20 }).catch((e: unknown) => e);
    assert.equal(classifyFailure(timeout), 'timeout');
    assert.equal(classifyFailure(new McpError(ErrorCode.ConnectionClosed, 'gone')), 'transport');
    assert.equal(classifyFailure(new Error('Not connected')), 'transport');
    assert.equal(classifyFailure('weird'), 'unknown');
  });

  it('an aborted call rejects as a RequestTimeout McpError carrying the abort reason', async () => {
    const controller = new AbortController();
    const pending = lib.call('hang', {}, { signal: controller.signal });
    controller.abort('stop');
    await assert.rejects(pending, (e: unknown) => e instanceof McpError && e.code === ErrorCode.RequestTimeout && /stop/.test(e.message));
  });
});

describe('[unit] 02-client pagination', () => {
  it('listAllTools follows nextCursor across pages', async () => {
    // Low-level Server: we answer tools/list ourselves, two tools per page.
    const server = new Server({ name: 'paged', version: '1' }, { capabilities: { tools: {} } });
    const all = ['a', 'b', 'c', 'd', 'e'].map((name) => ({ name, inputSchema: { type: 'object' as const } }));
    server.setRequestHandler(ListToolsRequestSchema, (req) => {
      const start = Number(req.params?.cursor ?? 0);
      const next = start + 2;
      return { tools: all.slice(start, next), ...(next < all.length ? { nextCursor: String(next) } : {}) };
    });
    const link = await linkInMemory(server);
    try {
      const lib = new LibraryClient(link.client);
      assert.deepEqual((await lib.listAllTools()).map((t) => t.name), ['a', 'b', 'c', 'd', 'e']);
      // A first-page-only client would have seen two.
      assert.equal((await link.client.listTools()).tools.length, 2);
    } finally {
      await link.close();
    }
  });

  it('listAllTools stops a server that never ends the list', async () => {
    const server = new Server({ name: 'endless', version: '1' }, { capabilities: { tools: {} } });
    server.setRequestHandler(ListToolsRequestSchema, () => ({ tools: [], nextCursor: 'again' }));
    const link = await linkInMemory(server);
    try {
      await assert.rejects(new LibraryClient(link.client).listAllTools(3), /did not finish after 3 pages/);
    } finally {
      await link.close();
    }
  });
});
