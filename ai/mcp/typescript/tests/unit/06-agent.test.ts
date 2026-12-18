// Unit tests for lesson 06: the agent loop with stand-in models, over InMemoryTransport.
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import * as z from 'zod';
import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { Catalogue } from '../../shared/catalogue.js';
import { linkInMemory } from '../../shared/harness.js';
import { createLibraryServer } from '../../01-first-server/server.js';
import { discoverTools, renderResult, runAgent } from '../../06-mcp-with-agent/agent.js';
import { FakeLibrarianModel, HallucinatingModel, LoopingModel, type ChatModel, type ToolSpec } from '../../06-mcp-with-agent/fake-model.js';

async function withLibrary<T>(fn: (link: Awaited<ReturnType<typeof linkInMemory>>, catalogue: Catalogue) => Promise<T>): Promise<T> {
  const catalogue = new Catalogue();
  const link = await linkInMemory(createLibraryServer(catalogue));
  try {
    return await fn(link, catalogue);
  } finally {
    await link.close();
  }
}

describe('[unit] 06-mcp-with-agent', () => {
  it('discovers tools over MCP and hands the model their JSON Schemas', async () => {
    let seen: ToolSpec[] = [];
    const spy: ChatModel = {
      next: async (_m, tools) => {
        seen = tools;
        return { type: 'final', text: 'ok' };
      }
    };
    await withLibrary(async ({ client }) => {
      await runAgent({ client, model: spy, task: 'hi' });
    });
    assert.deepEqual(seen.map((t) => t.name), ['search_books', 'reserve_book']);
    assert.equal((seen[0]?.inputSchema as { type: string }).type, 'object');
  });

  it('searches, reserves and answers, changing real server state', async () => {
    await withLibrary(async ({ client }, catalogue) => {
      const run = await runAgent({ client, model: new FakeLibrarianModel(), task: 'Find a book by Stoker and reserve it.' });
      assert.equal(run.stoppedBy, 'final');
      assert.deepEqual(run.steps.map((s) => s.tool), ['search_books', 'reserve_book']);
      assert.equal(run.answer, 'Reserved "Dracula" by Bram Stoker (bk-006).');
      assert.equal(catalogue.get('bk-006')?.available, false);
      // user, then (assistant, tool) per step, then the final assistant turn
      assert.deepEqual(run.messages.map((m) => m.role), ['user', 'assistant', 'tool', 'assistant', 'tool', 'assistant']);
    });
  });

  it('feeds tool errors back to the model instead of throwing', async () => {
    await withLibrary(async ({ client }, catalogue) => {
      catalogue.reserve('bk-001');
      const run = await runAgent({ client, model: new FakeLibrarianModel(), task: 'Find a book by Austen and reserve it.' });
      assert.equal(run.steps.length, 1);
      assert.equal(run.answer, 'No available book by Austen right now.');
    });
  });

  it('reports an invented tool to the model and lets it recover', async () => {
    await withLibrary(async ({ client }) => {
      const run = await runAgent({ client, model: new HallucinatingModel(), task: 'x' });
      assert.equal(run.steps[0]?.isError, true);
      assert.match(run.answer, /Unknown tool "delete_catalogue"/);
    });
  });

  it('stops a looping model at the step budget', async () => {
    await withLibrary(async ({ client }) => {
      const run = await runAgent({ client, model: new LoopingModel(), task: 'x', maxSteps: 3 });
      assert.equal(run.stoppedBy, 'max_steps');
      assert.equal(run.steps.length, 3);
    });
  });

  it('applies the policy hook before calling a tool', async () => {
    await withLibrary(async ({ client }, catalogue) => {
      const run = await runAgent({
        client,
        model: new FakeLibrarianModel(),
        task: 'Find a book by Wells and reserve it.',
        allowTool: (tool) => tool.annotations?.readOnlyHint === true
      });
      assert.match(run.steps[1]?.result ?? '', /refused by policy/);
      assert.equal(catalogue.get('bk-005')?.available, true);
      assert.match(run.answer, /failed: Tool "reserve_book" was refused/);
    });
  });

  it('answers without tools when the server offers no search', async () => {
    const server = new McpServer({ name: 'empty', version: '1' });
    server.registerTool('ping', { inputSchema: { x: z.string().optional() } }, async () => ({ content: [] }));
    const link = await linkInMemory(server);
    try {
      const run = await runAgent({ client: link.client, model: new FakeLibrarianModel(), task: 'Find a book by Eliot.' });
      assert.equal(run.steps.length, 0);
      assert.match(run.answer, /no search tool/);
      assert.deepEqual((await discoverTools(link.client)).map((t) => t.name), ['ping']);
    } finally {
      await link.close();
    }
  });

  it('renderResult prefers structuredContent and falls back to text', () => {
    assert.equal(renderResult({ content: [{ type: 'text', text: 'x' }], structuredContent: { a: 1 } }), '{"a":1}');
    assert.equal(renderResult({ content: [{ type: 'text', text: 'boom' }], structuredContent: { a: 1 }, isError: true }), 'boom');
    assert.equal(renderResult({ content: [{ type: 'image', data: '', mimeType: 'image/png' }] }), '[image]');
  });
});
