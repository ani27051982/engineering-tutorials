// Integration: servers in real child processes over stdio (lessons 01-04 together).
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { StdioClientTransport } from '@modelcontextprotocol/sdk/client/stdio.js';
import type { CallToolResult, LoggingMessageNotification } from '@modelcontextprotocol/sdk/types.js';
import { LibraryClient } from '../../02-client/library-client.js';
import { connectStdio, stdioParams } from '../../03-transports/connect.js';
import { STDIO_SERVER } from '../../03-transports/demo.js';
import { createAdvancedClient } from '../../04-advanced-features/client.js';
import { FakeSamplingModel, ScriptedUser } from '../../04-advanced-features/fakes.js';
import { withOrderedDelivery } from '../../04-advanced-features/ordered-transport.js';

const ADVANCED_STDIO = fileURLToPath(new URL('../../04-advanced-features/stdio-entry.ts', import.meta.url));

describe('[integration] stdio transport', () => {
  it('the lesson-02 client drives the lesson-01 server in a child process', async () => {
    const lib = await LibraryClient.connect(new StdioClientTransport(stdioParams(STDIO_SERVER)));
    try {
      assert.equal(lib.client.getServerVersion()?.name, 'library-catalogue');
      assert.deepEqual((await lib.searchBooks('melville')).books.map((b) => b.id), ['bk-003']);
      assert.equal((await lib.reserveBook('bk-003')).ok, true);
      assert.equal((await lib.reserveBook('bk-003')).ok, false); // state lives in the child process
      assert.equal((await lib.readBook('bk-003'))?.available, false);
    } finally {
      await lib.close();
    }
  });

  it('each spawned process starts with a fresh catalogue', async () => {
    for (let i = 0; i < 2; i += 1) {
      const conn = await connectStdio(stdioParams(STDIO_SERVER));
      try {
        const r = (await conn.client.callTool({ name: 'reserve_book', arguments: { id: 'bk-001' } })) as CallToolResult;
        assert.equal(r.isError, undefined, `process ${i}`);
      } finally {
        await conn.close();
      }
    }
  });

  it('server logs go to stderr and the child exits when the client closes', async () => {
    const conn = await connectStdio(stdioParams(STDIO_SERVER));
    const pid = conn.transport.pid;
    await conn.client.listTools();
    await conn.close();
    assert.match(conn.stderr(), /\[library-stdio\] ready on stdio/);
    assert.ok(pid && pid !== process.pid);
    assert.throws(() => process.kill(pid, 0), /ESRCH/, 'child process should be gone');
  });

  it('sampling, elicitation, progress, logging and cancellation cross the process boundary', async () => {
    const logs: LoggingMessageNotification['params'][] = [];
    const client = createAdvancedClient({
      sample: new FakeSamplingModel().handle,
      elicit: new ScriptedUser([{ action: 'accept', content: { confirm: true, branch: 'central' } }]).handle,
      onLog: (p) => logs.push(p)
    });
    // Ordered delivery: without it the last progress notifications can be dropped (see ordered-transport.ts).
    const transport = withOrderedDelivery(new StdioClientTransport(stdioParams(ADVANCED_STDIO)));
    let stderr = '';
    transport.stderr?.on('data', (c: Buffer) => (stderr += c.toString()));
    await client.connect(transport);
    try {
      const rec = (await client.callTool({ name: 'recommend_book', arguments: { mood: 'future' } })) as CallToolResult;
      assert.equal((rec.structuredContent as { book: { id: string } }).book.id, 'bk-005');

      const res = (await client.callTool({ name: 'reserve_with_confirmation', arguments: { id: 'bk-005' } })) as CallToolResult;
      assert.deepEqual([(res.structuredContent as { status: string }).status, (res.structuredContent as { branch: string }).branch], ['reserved', 'central']);

      await client.setLoggingLevel('info');
      const progress: number[] = [];
      await client.callTool({ name: 'export_catalogue', arguments: {} }, undefined, { onprogress: (p) => progress.push(p.progress) });
      assert.deepEqual(progress, [1, 2, 3, 4, 5, 6]);
      assert.equal(logs.length, 6);

      const controller = new AbortController();
      const pending = client.callTool({ name: 'export_catalogue', arguments: { delay_ms: 2000 } }, undefined, {
        signal: controller.signal,
        onprogress: (p) => {
          if (p.progress === 3) controller.abort('enough');
        }
      });
      await assert.rejects(pending, /enough/);
    } finally {
      await client.close(); // waits for the child to exit, so its stderr is complete
    }
    assert.match(stderr, /export_catalogue cancelled after 3 books/);
  });
});
