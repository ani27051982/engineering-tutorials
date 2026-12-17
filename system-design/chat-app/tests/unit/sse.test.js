/**
 * Unit tests for sse.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { SseParser, formatSse } from '../../src/sse.js';

describe('formatSse', () => {
  it('writes id, event and JSON data and ends with a blank line', () => {
    assert.equal(formatSse({ id: 7, event: 'message', data: { a: 'x\ny' } }), 'id: 7\nevent: message\ndata: {"a":"x\\ny"}\n\n');
  });

  it('writes comments and the retry hint', () => {
    assert.equal(formatSse({ retry: 3000, comment: 'connected' }), ': connected\nretry: 3000\n\n');
  });

  it('cannot be tricked into extra fields by newlines', () => {
    const out = formatSse({ id: '1\ndata: evil', event: 'x\r\nid: 99', data: 1 });
    assert.equal(out.split('\n').filter((l) => l.startsWith('data:')).length, 1);
    assert.equal(out.split('\n').filter((l) => l.startsWith('id:')).length, 1);
  });
});

describe('SseParser', () => {
  it('round-trips formatted events', () => {
    const p = new SseParser();
    const events = p.push(formatSse({ id: 1, event: 'message', data: { seq: 1 } }) + formatSse({ event: 'receipt', data: [1] }));
    assert.deepEqual(events, [{ id: '1', event: 'message', data: { seq: 1 } }, { id: null, event: 'receipt', data: [1] }]);
    assert.equal(p.lastEventId, '1');
  });

  it('handles chunks split anywhere, comments and CRLF', () => {
    const p = new SseParser();
    const text = ': hello\r\n\r\nid: 3\r\nevent: message\r\ndata: {"x":1}\r\n\r\n';
    const events = [];
    for (const ch of text) events.push(...p.push(ch));
    assert.deepEqual(events, [{ id: '3', event: 'message', data: { x: 1 } }]);
  });

  it('defaults the event type and keeps non-JSON data as text', () => {
    assert.deepEqual(new SseParser().push('data: plain\n\n'), [{ id: null, event: 'message', data: 'plain' }]);
  });
});
