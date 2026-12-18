// Lesson 06 demo: the hand-written agent loop using the lesson-01 server's tools over MCP.
// Run: npx tsx 06-mcp-with-agent/demo.ts
//
// Author: Animesh Kumar Dubey
import { Catalogue } from '../shared/catalogue.js';
import { isMain, linkInMemory, runAsMain } from '../shared/harness.js';
import { createLibraryServer } from '../01-first-server/server.js';
import { describeRun, runAgent } from './agent.js';
import { FakeLibrarianModel, HallucinatingModel, LoopingModel } from './fake-model.js';

export async function runDemo(): Promise<string[]> {
  const lines: string[] = [];
  const { client, close } = await linkInMemory(createLibraryServer(new Catalogue()));
  try {
    for (const task of ['Find a book by Shelley and reserve it.', 'Find a book by Shelley and reserve it.', 'Find a book by Eliot.', 'Find a book by Austen.']) {
      lines.push(`task: ${task}`, ...describeRun(await runAgent({ client, model: new FakeLibrarianModel(), task })));
    }
    lines.push('task: (model invents a tool)', ...describeRun(await runAgent({ client, model: new HallucinatingModel(), task: 'Clean up' })));
    lines.push('task: (model loops)', ...describeRun(await runAgent({ client, model: new LoopingModel(), task: 'loop', maxSteps: 2 })).slice(-1));
  } finally {
    await close();
  }
  return lines;
}

if (isMain(import.meta.filename)) runAsMain(runDemo);
