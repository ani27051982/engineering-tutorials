// Lesson 04 demo: sampling, elicitation, progress, logging and cancellation, all in memory.
// Run: npx tsx 04-advanced-features/demo.ts
//
// Author: Animesh Kumar Dubey
import type { LoggingMessageNotification } from '@modelcontextprotocol/sdk/types.js';
import { Catalogue } from '../shared/catalogue.js';
import { isMain, linkInMemory, runAsMain, waitFor } from '../shared/harness.js';
import { createAdvancedClient } from './client.js';
import { FakeSamplingModel, ScriptedUser } from './fakes.js';
import { createAdvancedLibraryServer } from './server.js';

export async function runDemo(): Promise<string[]> {
  const lines: string[] = [];
  const logs: LoggingMessageNotification['params'][] = [];
  const model = new FakeSamplingModel();
  const user = new ScriptedUser([
    { action: 'accept', content: { confirm: true, branch: 'north' } },
    { action: 'decline' }
  ]);
  let cancelledAt = -1;
  const server = createAdvancedLibraryServer(new Catalogue(), { onCancelled: (_tool, step) => (cancelledAt = step) });
  const client = createAdvancedClient({ sample: model.handle, elicit: user.handle, onLog: (p) => logs.push(p) });
  const { close } = await linkInMemory(server, {}, undefined, client);
  try {
    const rec = await client.callTool({ name: 'recommend_book', arguments: { mood: 'Something gothic' } });
    lines.push(`sampling: recommend_book(gothic) -> ${JSON.stringify(rec.structuredContent)}`);
    lines.push(`sampling: server sent maxTokens=${model.calls[0]?.maxTokens}, temperature=${model.calls[0]?.temperature}`);

    const yes = await client.callTool({ name: 'reserve_with_confirmation', arguments: { id: 'bk-003' } });
    lines.push(`elicitation: accept -> ${JSON.stringify(yes.structuredContent)}`);
    const no = await client.callTool({ name: 'reserve_with_confirmation', arguments: { id: 'bk-001' } });
    lines.push(`elicitation: decline -> ${JSON.stringify(no.structuredContent)}`);
    lines.push(`elicitation: user was asked: ${user.asked[0]}`);

    await client.setLoggingLevel('info'); // debug messages are now dropped by the server
    const progress: string[] = [];
    const done = await client.callTool({ name: 'export_catalogue', arguments: {} }, undefined, {
      onprogress: (p) => progress.push(`${p.progress}/${p.total}`)
    });
    lines.push(`progress: ${progress.join(' ')} -> exported ${(done.structuredContent as { exported: number }).exported}`);
    lines.push(`logging: ${logs.length} messages at ${[...new Set(logs.map((l) => l.level))].join(',')}, first "${logs[0]?.data}"`);

    // Cancel after the second progress event. The 1 s pause between books keeps the server busy.
    const controller = new AbortController();
    const failure = await client
      .callTool({ name: 'export_catalogue', arguments: { delay_ms: 1000 } }, undefined, {
        signal: controller.signal,
        onprogress: (p) => {
          if (p.progress === 2) controller.abort('user pressed stop');
        }
      })
      .then(
        () => 'finished (unexpected)',
        (err: Error) => err.message
      );
    await waitFor(() => cancelledAt >= 0, 5000, 'the server to notice the cancellation');
    lines.push(`cancellation: client saw "${failure}", server stopped after ${cancelledAt} books`);
  } finally {
    await close();
  }
  return lines;
}

if (isMain(import.meta.filename)) runAsMain(runDemo);
