// Lesson 03: the lesson-01 server over stdio. A client starts this file as a child process and
// talks JSON-RPC over its stdin/stdout, one message per line.
// Run by hand (it waits for JSON-RPC on stdin): npx tsx 03-transports/stdio-server.ts
//
// Author: Animesh Kumar Dubey
import type { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { StdioServerTransport } from '@modelcontextprotocol/sdk/server/stdio.js';
import { Catalogue } from '../shared/catalogue.js';
import { isMain } from '../shared/harness.js';
import { createLibraryServer } from '../01-first-server/server.js';

/**
 * Serves `server` on this process's stdin/stdout until stdin closes.
 * stdout belongs to the protocol: one stray console.log corrupts the stream and the client drops
 * the connection, so console.log is redirected to stderr before anything else runs.
 */
export async function serveStdio(server: McpServer, label: string): Promise<void> {
  console.log = (...args: unknown[]) => console.error(...args);
  const transport = new StdioServerTransport();
  // The SDK transport does not exit when the client goes away; do it ourselves.
  process.stdin.on('close', () => {
    void server.close().finally(() => process.exit(0));
  });
  await server.connect(transport);
  console.error(`[${label}] ready on stdio, pid ${process.pid}`);
}

if (isMain(import.meta.filename)) {
  void serveStdio(createLibraryServer(new Catalogue()), 'library-stdio');
}
