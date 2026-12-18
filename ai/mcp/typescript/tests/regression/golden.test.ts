// Golden regressions: what clients and models see (tool lists, schemas, resources, prompts) and
// every lesson's demo output, pinned in tests/regression/golden/*.json. A diff here means the
// public surface changed: review it, then `make golden` to accept.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import type { AuthInfo } from '@modelcontextprotocol/sdk/server/auth/types.js';
import { Catalogue } from '../../shared/catalogue.js';
import { linkInMemory } from '../../shared/harness.js';
import { createLibraryServer } from '../../01-first-server/server.js';
import { createAdvancedLibraryServer } from '../../04-advanced-features/server.js';
import { SCOPE_READ, SCOPE_RESERVE } from '../../05-security/auth.js';
import { createSecureLibraryServer } from '../../05-security/secure-server.js';
import { runAgent } from '../../06-mcp-with-agent/agent.js';
import { FakeLibrarianModel } from '../../06-mcp-with-agent/fake-model.js';
import { runDemo as demo01 } from '../../01-first-server/demo.js';
import { runDemo as demo02 } from '../../02-client/demo.js';
import { runDemo as demo03 } from '../../03-transports/demo.js';
import { runDemo as demo04 } from '../../04-advanced-features/demo.js';
import { runDemo as demo05 } from '../../05-security/demo.js';
import { runDemo as demo06 } from '../../06-mcp-with-agent/demo.js';
import { expectGolden } from '../support/golden.js';

describe('[regression] golden surface', () => {
  it('01 tools/list (names, schemas, annotations)', async () => {
    const { client, close } = await linkInMemory(createLibraryServer());
    try {
      expectGolden('01-tools-list', await client.listTools());
    } finally {
      await close();
    }
  });

  it('01 resources, templates, prompts and one rendered prompt', async () => {
    const { client, close } = await linkInMemory(createLibraryServer());
    try {
      expectGolden('01-resources-prompts', {
        resources: await client.listResources(),
        templates: await client.listResourceTemplates(),
        prompts: await client.listPrompts(),
        summarise_bk001: await client.getPrompt({ name: 'summarise_book', arguments: { id: 'bk-001' } })
      });
    } finally {
      await close();
    }
  });

  it('04 tools/list and server capabilities', async () => {
    const { client, close } = await linkInMemory(createAdvancedLibraryServer());
    try {
      expectGolden('04-tools-list', { capabilities: client.getServerCapabilities(), tools: (await client.listTools()).tools });
    } finally {
      await close();
    }
  });

  it('05 tool names and input schemas per scope', async () => {
    const out: Record<string, unknown> = {};
    for (const [label, scopes] of [['reader', [SCOPE_READ]], ['librarian', [SCOPE_READ, SCOPE_RESERVE]]] as const) {
      const auth: AuthInfo = { token: 't', clientId: label, scopes: [...scopes], expiresAt: 4_102_444_800 };
      const { client, close } = await linkInMemory(createSecureLibraryServer(auth, new Catalogue()), {}, auth);
      try {
        out[label] = (await client.listTools()).tools.map((t) => ({ name: t.name, inputSchema: t.inputSchema }));
      } finally {
        await close();
      }
    }
    expectGolden('05-tools-by-scope', out);
  });

  it('06 agent message transcript', async () => {
    const { client, close } = await linkInMemory(createLibraryServer(new Catalogue()));
    try {
      const run = await runAgent({ client, model: new FakeLibrarianModel(), task: 'Find a book by Wells and reserve it.' });
      expectGolden('06-agent-transcript', run.messages);
    } finally {
      await close();
    }
  });
});

describe('[regression] golden demo output', () => {
  const demos = { '01-first-server': demo01, '02-client': demo02, '03-transports': demo03, '04-advanced-features': demo04, '05-security': demo05, '06-mcp-with-agent': demo06 };
  for (const [lesson, demo] of Object.entries(demos)) {
    it(`${lesson} demo prints the pinned lines`, async () => {
      expectGolden(`demo-${lesson}`, await demo());
    });
  }
});
