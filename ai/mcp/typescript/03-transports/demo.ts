// Lesson 03 demo: the same calls over stdio, stateful HTTP and stateless HTTP.
// Run: npx tsx 03-transports/demo.ts
//
// Author: Animesh Kumar Dubey
import { fileURLToPath } from 'node:url';
import type { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { Catalogue } from '../shared/catalogue.js';
import { isMain, runAsMain } from '../shared/harness.js';
import { createLibraryServer } from '../01-first-server/server.js';
import { connectHttp, connectStdio, stdioParams } from './connect.js';
import { startHttpServer } from './http-server.js';

export const STDIO_SERVER = fileURLToPath(new URL('./stdio-server.ts', import.meta.url));
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

async function exercise(client: Client): Promise<string> {
  const found = await client.callTool({ name: 'search_books', arguments: { query: 'wells' } });
  const reserved = await client.callTool({ name: 'reserve_book', arguments: { id: 'bk-005' } });
  const ids = (found.structuredContent as { books: { id: string }[] }).books.map((b) => b.id);
  return `search wells -> ${ids.join(', ')}; reserve bk-005 -> ${reserved.isError ? 'error' : 'ok'}`;
}

export async function runDemo(): Promise<string[]> {
  const lines: string[] = [];

  const stdio = await connectStdio(stdioParams(STDIO_SERVER));
  try {
    lines.push(`stdio: ${await exercise(stdio.client)}`);
    lines.push(`stdio: server pid differs from ours: ${stdio.transport.pid !== process.pid}`);
  } finally {
    await stdio.close();
  }
  lines.push(`stdio: server stderr mentions ready: ${stdio.stderr().includes('ready on stdio')}`);

  // Stateful: one McpServer per session. The catalogue is shared, as a database would be.
  const shared = new Catalogue();
  const stateful = await startHttpServer({ mode: 'stateful', createServer: () => createLibraryServer(shared) });
  try {
    const a = await connectHttp(stateful.url);
    lines.push(`stateful: session id is a UUID: ${UUID.test(a.transport.sessionId ?? '')}`);
    lines.push(`stateful: ${await exercise(a.client)}`);
    lines.push(`stateful: open sessions ${stateful.openSessions()}`);
    await a.close();
    lines.push(`stateful: open sessions after DELETE ${stateful.openSessions()}`);
  } finally {
    await stateful.close();
  }

  const stateless = await startHttpServer({ mode: 'stateless', createServer: () => createLibraryServer(new Catalogue()) });
  try {
    const b = await connectHttp(stateless.url);
    lines.push(`stateless: session id ${JSON.stringify(b.transport.sessionId ?? null)}`);
    lines.push(`stateless: ${await exercise(b.client)}`);
    // Each POST built a fresh server with a fresh catalogue, so the reservation did not stick.
    const again = await b.client.callTool({ name: 'reserve_book', arguments: { id: 'bk-005' } });
    lines.push(`stateless: reserve bk-005 again -> ${again.isError ? 'error' : 'ok (new server, new catalogue)'}`);
    await b.close();
    lines.push(`stateless: servers built ${stateless.serversCreated()} (one per POST)`);
  } finally {
    await stateless.close();
  }
  return lines;
}

if (isMain(import.meta.filename)) runAsMain(runDemo);
