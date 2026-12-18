// Unit tests for lesson 03 pieces that need no process or socket.
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { getDefaultEnvironment } from '@modelcontextprotocol/sdk/client/stdio.js';
import { stdioParams } from '../../03-transports/connect.js';
import { STDIO_SERVER } from '../../03-transports/demo.js';

describe('[unit] 03-transports', () => {
  it('stdioParams runs the same node binary with the tsx loader and pipes stderr', () => {
    const p = stdioParams(STDIO_SERVER, ['--flag'], { LIBRARY_MODE: 'x' });
    assert.equal(p.command, process.execPath);
    assert.equal(p.args?.[0], '--import');
    assert.match(p.args?.[1] ?? '', /^file:\/\/.*tsx/);
    assert.deepEqual(p.args?.slice(2), [STDIO_SERVER, '--flag']);
    assert.equal(p.stderr, 'pipe');
    assert.deepEqual(p.env, { LIBRARY_MODE: 'x' });
  });

  it("the child's default environment is an allow-list, not a copy of ours", () => {
    process.env.LIBRARY_SECRET_FOR_TEST = 'do-not-leak';
    try {
      const env = getDefaultEnvironment();
      assert.equal(env.LIBRARY_SECRET_FOR_TEST, undefined);
      assert.ok(Object.keys(env).every((k) => ['HOME', 'LOGNAME', 'PATH', 'SHELL', 'TERM', 'USER'].includes(k)));
    } finally {
      delete process.env.LIBRARY_SECRET_FOR_TEST;
    }
  });
});
