// Lesson 02 demo: the LibraryClient against the lesson-01 server, including each kind of failure.
// Run: npx tsx 02-client/demo.ts
//
// Author: Animesh Kumar Dubey
import { InMemoryTransport } from '@modelcontextprotocol/sdk/inMemory.js';
import type { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { Catalogue } from '../shared/catalogue.js';
import { isMain, runAsMain } from '../shared/harness.js';
import { createLibraryServer } from '../01-first-server/server.js';
import { LibraryClient, classifyFailure } from './library-client.js';

/** Adds a tool that never answers until it is cancelled: the only reliable way to show a timeout. */
export function addHangingTool(server: McpServer): void {
  server.registerTool('hang', { description: 'Waits until the request is cancelled' }, (extra) =>
    new Promise((resolve) => {
      extra.signal.addEventListener('abort', () => resolve({ content: [{ type: 'text', text: 'cancelled' }] }));
    })
  );
}

async function failureOf(action: () => Promise<unknown>): Promise<string> {
  try {
    await action();
    return 'no failure';
  } catch (err) {
    return `${classifyFailure(err)}: ${(err as Error).message}`;
  }
}

export async function runDemo(): Promise<string[]> {
  const lines: string[] = [];
  const server = createLibraryServer(new Catalogue());
  addHangingTool(server);
  const [clientSide, serverSide] = InMemoryTransport.createLinkedPair();
  await server.connect(serverSide);
  const lib = await LibraryClient.connect(clientSide);
  try {
    const version = lib.client.getServerVersion();
    lines.push(`connected to ${version?.name} ${version?.version}`);
    lines.push(`tools: ${(await lib.listAllTools()).map((t) => t.name).join(', ')}`);

    const found = await lib.searchBooks('a', { availableOnly: true, limit: 2 });
    lines.push(`search "a" available, limit 2 -> ${found.books.map((b) => b.id).join(', ')} of ${found.total}`);

    lines.push(`reserve bk-005 -> ${JSON.stringify(await lib.reserveBook('bk-005'))}`);
    lines.push(`reserve bk-004 -> ${JSON.stringify(await lib.reserveBook('bk-004'))}`);
    lines.push(`read bk-005 -> available=${(await lib.readBook('bk-005'))?.available}`);
    lines.push(`read bk-999 -> ${JSON.stringify(await lib.readBook('bk-999'))}`);

    const prompt = await lib.summarisePrompt('bk-001', 'detailed');
    lines.push(`prompt -> ${prompt.description}`);

    lines.push(`bad arguments -> ${await failureOf(() => lib.call('search_books', { query: '' }))}`);
    lines.push(`unknown tool -> ${await failureOf(() => lib.call('delete_everything', {}))}`);
    lines.push(`unknown prompt -> ${await failureOf(() => lib.client.getPrompt({ name: 'nope' }))}`);
    lines.push(`slow tool, 50 ms timeout -> ${await failureOf(() => lib.call('hang', {}, { timeout: 50 }))}`);
  } finally {
    await lib.close();
    await server.close();
  }
  return lines;
}

if (isMain(import.meta.filename)) runAsMain(runDemo);
