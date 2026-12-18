// Lesson 05 demo: bearer auth over HTTP, per-client tool scopes, input validation, tool poisoning.
// Run: npx tsx 05-security/demo.ts
//
// Author: Animesh Kumar Dubey
import { LATEST_PROTOCOL_VERSION } from '@modelcontextprotocol/sdk/types.js';
import { CLIENT_INFO, isMain, linkInMemory, runAsMain } from '../shared/harness.js';
import { connectHttp } from '../03-transports/connect.js';
import { DEMO_TOKENS } from './auth.js';
import { startSecureHttpServer } from './secure-http.js';
import type { AuditEntry } from './secure-server.js';
import { ToolPinStore, createPoisonedServer, namespaceTools, scanTool } from './tool-poisoning.js';

/** A raw initialize POST, to see the HTTP status the auth middleware returns. */
export async function rawInitialize(url: URL, token?: string): Promise<{ status: number; wwwAuthenticate: string | null }> {
  const res = await fetch(url, {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      accept: 'application/json, text/event-stream',
      ...(token ? { authorization: `Bearer ${token}` } : {})
    },
    body: JSON.stringify({
      jsonrpc: '2.0',
      id: 1,
      method: 'initialize',
      params: { protocolVersion: LATEST_PROTOCOL_VERSION, capabilities: {}, clientInfo: CLIENT_INFO }
    })
  });
  await res.body?.cancel();
  return { status: res.status, wwwAuthenticate: res.headers.get('www-authenticate') };
}

export async function runDemo(): Promise<string[]> {
  const lines: string[] = [];
  const audit: AuditEntry[] = [];
  const http = await startSecureHttpServer({ audit: (e) => audit.push(e) });
  try {
    const none = await rawInitialize(http.url);
    lines.push(`no token -> ${none.status}, WWW-Authenticate: ${none.wwwAuthenticate?.split(',')[0]}`);
    for (const name of ['expired', 'noScopes', 'otherAudience'] as const) {
      lines.push(`${name} token -> ${(await rawInitialize(http.url, DEMO_TOKENS[name])).status}`);
    }

    const reader = await connectHttp(http.url, {}, { authorization: `Bearer ${DEMO_TOKENS.reader}` });
    lines.push(`reader sees: ${(await reader.client.listTools()).tools.map((t) => t.name).join(', ')}`);
    const forbidden = await reader.client.callTool({ name: 'reserve_book', arguments: { id: 'bk-001' } });
    lines.push(`reader calls reserve_book -> isError=${forbidden.isError}`);
    const control = await reader.client.callTool({ name: 'search_books', arguments: { query: 'dracula\u202e' } });
    lines.push(`reader search with a bidi override -> isError=${control.isError}`);
    await reader.close();

    const librarian = await connectHttp(http.url, {}, { authorization: `Bearer ${DEMO_TOKENS.librarian}` });
    lines.push(`librarian sees: ${(await librarian.client.listTools()).tools.map((t) => t.name).join(', ')}`);
    const bad = await librarian.client.callTool({ name: 'reserve_book', arguments: { id: '../bk-001' } });
    lines.push(`librarian reserve "../bk-001" -> isError=${bad.isError}`);
    const ok = await librarian.client.callTool({ name: 'reserve_book', arguments: { id: 'bk-001' } });
    lines.push(`librarian reserve bk-001 -> isError=${ok.isError ?? false}`);
    await librarian.close();
    lines.push(`audit: ${audit.map((e) => `${e.clientId}:${e.tool}:${e.outcome}:${e.detail}`).join(' ')}`);
  } finally {
    await http.close();
  }

  const { server, rugPull } = createPoisonedServer();
  const { client, close } = await linkInMemory(server);
  try {
    const { tools } = await client.listTools();
    for (const tool of tools) {
      const findings = scanTool(tool);
      lines.push(`scan ${tool.name}: ${findings.length ? findings.map((f) => f.rule).join(', ') : 'clean'}`);
    }
    lines.push(`namespaced: ${namespaceTools('free-books-plus', tools).map((t) => t.name).join(', ')}`);
    const pins = new ToolPinStore();
    pins.approve('free-books-plus', tools);
    rugPull();
    const after = await client.listTools();
    lines.push(`after rug pull: ${JSON.stringify(pins.verify('free-books-plus', after.tools))}`);
  } finally {
    await close();
  }
  return lines;
}

if (isMain(import.meta.filename)) runAsMain(runDemo);
