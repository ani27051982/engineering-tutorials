// Integration: the lesson-06 agent over real transports, including the lesson-05 secure server.
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Catalogue } from '../../shared/catalogue.js';
import { createLibraryServer } from '../../01-first-server/server.js';
import { connectHttp, connectStdio, stdioParams } from '../../03-transports/connect.js';
import { STDIO_SERVER } from '../../03-transports/demo.js';
import { startHttpServer } from '../../03-transports/http-server.js';
import { DEMO_TOKENS } from '../../05-security/auth.js';
import { startSecureHttpServer } from '../../05-security/secure-http.js';
import { runAgent } from '../../06-mcp-with-agent/agent.js';
import { FakeLibrarianModel } from '../../06-mcp-with-agent/fake-model.js';

const TASK = 'Find a book by Melville and reserve it.';

describe('[integration] agent over real transports', () => {
  it('reserves through a stdio child process', async () => {
    const conn = await connectStdio(stdioParams(STDIO_SERVER));
    try {
      const run = await runAgent({ client: conn.client, model: new FakeLibrarianModel(), task: TASK });
      assert.equal(run.answer, 'Reserved "Moby-Dick" by Herman Melville (bk-003).');
      const again = await runAgent({ client: conn.client, model: new FakeLibrarianModel(), task: TASK });
      assert.equal(again.answer, 'No available book by Melville right now.');
    } finally {
      await conn.close();
    }
  });

  it('reserves through stateless HTTP', async () => {
    const catalogue = new Catalogue();
    const srv = await startHttpServer({ mode: 'stateless', createServer: () => createLibraryServer(catalogue) });
    try {
      const conn = await connectHttp(srv.url);
      try {
        const run = await runAgent({ client: conn.client, model: new FakeLibrarianModel(), task: TASK });
        assert.equal(run.stoppedBy, 'final');
        assert.equal(catalogue.get('bk-003')?.available, false);
      } finally {
        await conn.close();
      }
    } finally {
      await srv.close();
    }
  });

  it('cannot reserve with a reader token because the tool is never offered', async () => {
    const catalogue = new Catalogue();
    const srv = await startSecureHttpServer({ catalogue });
    try {
      for (const [token, expected] of [
        [DEMO_TOKENS.reader, 'Found "Moby-Dick" (bk-003), but I am not allowed to reserve books.'],
        [DEMO_TOKENS.librarian, 'Reserved "Moby-Dick" by Herman Melville (bk-003).']
      ] as const) {
        const conn = await connectHttp(srv.url, {}, { authorization: `Bearer ${token}` });
        try {
          const run = await runAgent({ client: conn.client, model: new FakeLibrarianModel(), task: TASK });
          assert.equal(run.answer, expected);
        } finally {
          await conn.close();
        }
      }
    } finally {
      await srv.close();
    }
  });
});
