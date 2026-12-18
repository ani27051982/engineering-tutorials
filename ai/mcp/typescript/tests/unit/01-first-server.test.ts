// Unit tests for lesson 01, over the SDK's InMemoryTransport.
// Author: Animesh Kumar Dubey
import { after, before, describe, it } from 'node:test';
import assert from 'node:assert/strict';
import * as z from 'zod';
import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { McpError, type CallToolResult } from '@modelcontextprotocol/sdk/types.js';
import { Catalogue } from '../../shared/catalogue.js';
import { linkInMemory, type Linked } from '../../shared/harness.js';
import { RESOURCE_NOT_FOUND, createLibraryServer } from '../../01-first-server/server.js';

describe('[unit] 01-first-server', () => {
  let link: Linked;
  before(async () => {
    link = await linkInMemory(createLibraryServer(new Catalogue()));
  });
  after(() => link.close());
  const call = (name: string, args: Record<string, unknown>) =>
    link.client.callTool({ name, arguments: args }) as Promise<CallToolResult>;

  it('advertises the tools with input and output schemas and annotations', async () => {
    const { tools } = await link.client.listTools();
    assert.deepEqual(tools.map((t) => t.name), ['search_books', 'reserve_book']);
    const search = tools[0];
    assert.deepEqual(search?.inputSchema.required ?? [], ['query']);
    assert.ok(search?.outputSchema, 'structured output needs an outputSchema');
    assert.equal(search?.annotations?.readOnlyHint, true);
    assert.equal(tools[1]?.annotations?.idempotentHint, false);
  });

  it('negotiates capabilities and sends instructions at initialize', () => {
    const caps = link.client.getServerCapabilities();
    assert.ok(caps?.tools && caps.resources && caps.prompts && caps.completions);
    assert.match(link.client.getInstructions() ?? '', /search_books before reserve_book/);
  });

  it('search_books applies defaults and returns text plus structuredContent', async () => {
    const r = await call('search_books', { query: 'a' });
    const sc = r.structuredContent as { books: unknown[]; total: number };
    assert.equal(sc.books.length, 5); // default limit
    assert.equal(sc.total, 6);
    const first = r.content[0];
    assert.equal(first?.type === 'text' && JSON.parse(first.text).total, 6);
  });

  it('reserve_book returns a tool error (not a protocol error) for domain failures', async () => {
    assert.equal((await call('reserve_book', { id: 'bk-006' })).isError, undefined);
    const again = await call('reserve_book', { id: 'bk-006' });
    assert.equal(again.isError, true);
    assert.equal(again.structuredContent, undefined);
    assert.match(again.content[0]?.type === 'text' ? again.content[0].text : '', /^ALREADY_RESERVED/);
  });

  it('reports schema violations as isError results naming the field', async () => {
    const r = await call('search_books', { query: 'x', limit: 99 });
    assert.equal(r.isError, true);
    assert.match(r.content[0]?.type === 'text' ? r.content[0].text : '', /Input validation error.*limit/);
  });

  it('serves the static resource and the templated resource', async () => {
    const index = await link.client.readResource({ uri: 'catalogue://books' });
    const first = index.contents[0];
    assert.equal(first && 'text' in first && JSON.parse(first.text).length, 6);
    const one = await link.client.readResource({ uri: 'catalogue://books/bk-003' });
    const c = one.contents[0];
    assert.equal(c?.mimeType, 'application/json');
    assert.equal(c && 'text' in c && JSON.parse(c.text).title, 'Moby-Dick');
  });

  it('lists template instances through the list callback', async () => {
    const { resources } = await link.client.listResources();
    assert.equal(resources.filter((r) => r.uri.startsWith('catalogue://books/')).length, 6);
  });

  it('answers an unknown book with the spec code -32002 and an unmatched URI with -32602', async () => {
    await assert.rejects(link.client.readResource({ uri: 'catalogue://books/bk-999' }), (e: unknown) => e instanceof McpError && e.code === RESOURCE_NOT_FOUND);
    await assert.rejects(link.client.readResource({ uri: 'library://elsewhere' }), (e: unknown) => e instanceof McpError && e.code === -32602);
  });

  it('builds the summarise_book prompt with the book as an embedded resource', async () => {
    const p = await link.client.getPrompt({ name: 'summarise_book', arguments: { id: 'bk-001', style: 'detailed' } });
    assert.equal(p.messages[0]?.content.type, 'resource');
    const text = p.messages[1]?.content;
    assert.match(text?.type === 'text' ? text.text : '', /three paragraphs/);
    await assert.rejects(link.client.getPrompt({ name: 'summarise_book', arguments: { id: 'bk-001', style: 'epic' } }), McpError);
  });

  it('completes resource template variables and prompt arguments', async () => {
    const r = await link.client.complete({ ref: { type: 'ref/resource', uri: 'catalogue://books/{id}' }, argument: { name: 'id', value: 'bk-00' } });
    assert.equal(r.completion.values.length, 6);
    const p = await link.client.complete({ ref: { type: 'ref/prompt', name: 'summarise_book' }, argument: { name: 'id', value: 'bk-006' } });
    assert.deepEqual(p.completion.values, ['bk-006']);
  });

  it('the SDK validates structuredContent against outputSchema on the server', async () => {
    const server = new McpServer({ name: 'broken', version: '0' });
    server.registerTool('bad', { outputSchema: { n: z.number() } }, async () => ({
      content: [{ type: 'text', text: 'oops' }],
      structuredContent: { n: 'not a number' }
    }));
    const l = await linkInMemory(server);
    try {
      const r = (await l.client.callTool({ name: 'bad', arguments: {} })) as CallToolResult;
      assert.equal(r.isError, true);
      assert.match(r.content[0]?.type === 'text' ? r.content[0].text : '', /Output validation error/);
    } finally {
      await l.close();
    }
  });
});
