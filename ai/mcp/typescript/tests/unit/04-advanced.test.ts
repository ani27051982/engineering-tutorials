// Unit tests for lesson 04 (sampling, elicitation, progress, cancellation, logging), in memory.
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import type { CallToolResult, LoggingMessageNotification } from '@modelcontextprotocol/sdk/types.js';
import { Catalogue } from '../../shared/catalogue.js';
import { linkInMemory, waitFor } from '../../shared/harness.js';
import { createAdvancedClient, type AdvancedClientHandlers } from '../../04-advanced-features/client.js';
import { FakeSamplingModel, ScriptedUser } from '../../04-advanced-features/fakes.js';
import { abortableSleep, createAdvancedLibraryServer, type AdvancedHooks } from '../../04-advanced-features/server.js';

async function setup(handlers: AdvancedClientHandlers, hooks: AdvancedHooks = {}, catalogue = new Catalogue()) {
  const client = createAdvancedClient(handlers);
  const link = await linkInMemory(createAdvancedLibraryServer(catalogue, hooks), {}, undefined, client);
  const call = (name: string, args: Record<string, unknown>) => client.callTool({ name, arguments: args }) as Promise<CallToolResult>;
  return { client, call, close: link.close, catalogue };
}
const text = (r: CallToolResult) => (r.content[0]?.type === 'text' ? r.content[0].text : '');

describe('[unit] 04-advanced-features sampling', () => {
  it("asks the client's model and returns the book it picked", async () => {
    const model = new FakeSamplingModel();
    const { call, close } = await setup({ sample: model.handle });
    try {
      const r = await call('recommend_book', { mood: 'a sea voyage' });
      assert.deepEqual(r.structuredContent, { book: { id: 'bk-003', title: 'Moby-Dick', author: 'Herman Melville', year: 1851, available: true }, model: 'fake-librarian-1' });
      const sent = model.calls[0];
      assert.equal(sent?.maxTokens, 20);
      assert.equal(sent?.includeContext, 'none');
      assert.match(sent?.systemPrompt ?? '', /librarian/);
    } finally {
      await close();
    }
  });

  it('offers only available books to the model', async () => {
    const model = new FakeSamplingModel();
    const { call, close } = await setup({ sample: model.handle });
    try {
      await call('recommend_book', { mood: 'anything' });
      const msg = model.calls[0]?.messages[0]?.content;
      const prompt = msg && !Array.isArray(msg) && msg.type === 'text' ? msg.text : '';
      assert.doesNotMatch(prompt, /bk-004/);
    } finally {
      await close();
    }
  });

  it('rejects model output that is not one of the offered ids', async () => {
    const { call, close } = await setup({ sample: new FakeSamplingModel('liar', 'bk-004 obviously').handle });
    try {
      const r = await call('recommend_book', { mood: 'x' });
      assert.equal(r.isError, true);
      assert.match(text(r), /did not return a valid book id/);
    } finally {
      await close();
    }
  });

  it('degrades to a tool error when the client has no sampling capability', async () => {
    const { call, close } = await setup({});
    try {
      const r = await call('recommend_book', { mood: 'x' });
      assert.equal(r.isError, true);
      assert.match(text(r), /does not support sampling/);
    } finally {
      await close();
    }
  });
});

describe('[unit] 04-advanced-features elicitation', () => {
  it('reserves on accept + confirm and returns the chosen branch', async () => {
    const user = new ScriptedUser([{ action: 'accept', content: { confirm: true, branch: 'south' } }]);
    const { call, close, catalogue } = await setup({ elicit: user.handle });
    try {
      const r = await call('reserve_with_confirmation', { id: 'bk-001' });
      assert.equal((r.structuredContent as { status: string; branch: string }).branch, 'south');
      assert.equal(catalogue.get('bk-001')?.available, false);
      assert.match(user.asked[0] ?? '', /Pride and Prejudice/);
    } finally {
      await close();
    }
  });

  it('does not reserve on decline, cancel or confirm=false', async () => {
    const user = new ScriptedUser([
      { action: 'decline' },
      { action: 'cancel' },
      { action: 'accept', content: { confirm: false, branch: 'north' } }
    ]);
    const { call, close, catalogue } = await setup({ elicit: user.handle });
    try {
      const statuses = [];
      for (let i = 0; i < 3; i += 1) statuses.push((await call('reserve_with_confirmation', { id: 'bk-002' })).structuredContent?.status);
      assert.deepEqual(statuses, ['declined', 'cancelled', 'not_confirmed']);
      assert.equal(catalogue.get('bk-002')?.available, true);
    } finally {
      await close();
    }
  });

  it('rejects accepted content that does not match the requested schema', async () => {
    const user = new ScriptedUser([{ action: 'accept', content: { confirm: true, branch: 'moon' } }]);
    const { call, close, catalogue } = await setup({ elicit: user.handle });
    try {
      const r = await call('reserve_with_confirmation', { id: 'bk-003' });
      assert.equal(r.isError, true);
      assert.match(text(r), /does not match requested schema/);
      assert.equal(catalogue.get('bk-003')?.available, true);
    } finally {
      await close();
    }
  });

  it('never asks the user about a book that cannot be reserved', async () => {
    const user = new ScriptedUser([]);
    const { call, close } = await setup({ elicit: user.handle });
    try {
      assert.match(text(await call('reserve_with_confirmation', { id: 'bk-004' })), /ALREADY_RESERVED/);
      assert.match(text(await call('reserve_with_confirmation', { id: 'bk-404' })), /NOT_FOUND/);
      assert.equal(user.asked.length, 0);
    } finally {
      await close();
    }
  });
});

describe('[unit] 04-advanced-features progress, logging and cancellation', () => {
  it('sends one progress notification per book, in order, with a total', async () => {
    const { client, close } = await setup({});
    try {
      const seen: string[] = [];
      await client.callTool({ name: 'export_catalogue', arguments: {} }, undefined, {
        onprogress: (p) => seen.push(`${p.progress}/${p.total} ${p.message}`)
      });
      assert.equal(seen.length, 6);
      assert.equal(seen[0], '1/6 exported bk-001');
      assert.equal(seen[5], '6/6 exported bk-006');
    } finally {
      await close();
    }
  });

  it('sends no progress when the caller did not ask for it', async () => {
    let progress = 0;
    const { client, close } = await setup({});
    try {
      client.fallbackNotificationHandler = async (n) => {
        if (n.method === 'notifications/progress') progress += 1;
      };
      const r = await client.callTool({ name: 'export_catalogue', arguments: {} });
      assert.equal((r.structuredContent as { exported: number }).exported, 6);
      assert.equal(progress, 0);
    } finally {
      await close();
    }
  });

  it('filters log messages below the level the client set', async () => {
    const logs: LoggingMessageNotification['params'][] = [];
    const { client, close } = await setup({ onLog: (p) => logs.push(p) });
    try {
      await client.callTool({ name: 'export_catalogue', arguments: {} });
      assert.equal(logs.length, 12); // no level set: everything, debug included
      logs.length = 0;
      await client.setLoggingLevel('info');
      await client.callTool({ name: 'export_catalogue', arguments: {} });
      assert.deepEqual([...new Set(logs.map((l) => l.level))], ['info']);
      assert.equal(logs.length, 6);
      assert.equal(logs[0]?.logger, 'export');
    } finally {
      await close();
    }
  });

  it('stops server-side work when the client aborts', async () => {
    let cancelledAt = -1;
    const { client, close } = await setup({}, { onCancelled: (_t, step) => (cancelledAt = step) });
    try {
      const controller = new AbortController();
      const pending = client.callTool({ name: 'export_catalogue', arguments: { delay_ms: 2000 } }, undefined, {
        signal: controller.signal,
        onprogress: (p) => {
          if (p.progress === 1) controller.abort('stop');
        }
      });
      await assert.rejects(pending, /stop/);
      await waitFor(() => cancelledAt >= 0, 5000, 'server-side cancellation');
      assert.equal(cancelledAt, 1);
    } finally {
      await close();
    }
  });

  it('abortableSleep rejects immediately for an aborted signal and clears its timer', async () => {
    await assert.rejects(abortableSleep(10_000, AbortSignal.abort('early')), /early/);
    const c = new AbortController();
    const p = abortableSleep(10_000, c.signal);
    c.abort('later');
    await assert.rejects(p, /later/);
    await abortableSleep(1, new AbortController().signal);
  });
});
