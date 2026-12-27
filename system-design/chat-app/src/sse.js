/**
 * Server-Sent Events wire format, both directions.
 *
 * SSE is a long-lived HTTP response with `Content-Type: text/event-stream`
 * in which the server writes events as text blocks:
 *
 *   id: 42
 *   event: message
 *   data: {"conversationId":"dm:ana:bob","seq":7,...}
 *   <blank line>
 *
 * Lines starting with ':' are comments (used as keep-alive pings so
 * proxies do not close an idle connection). When the connection drops, the
 * browser's EventSource reconnects by itself and sends the last `id` it saw
 * in a `Last-Event-ID` header, which is exactly a resume cursor. That is
 * why this lesson uses the inbox sequence number as the event id. (A browser's
 * EventSource cannot set headers, so it cannot send X-User-Id to this server;
 * a real service would identify it by a cookie.)
 *
 * Node has no WebSocket *server* in its standard library, but SSE needs
 * nothing beyond node:http. The trade-off (one direction only; the client
 * sends with ordinary POSTs) is discussed in the README.
 * @module sse
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Serialises one event. `data` is JSON-encoded; JSON never contains a raw
 * newline, so the payload always fits on one `data:` line.
 * @param {{id?: number|string, event?: string, data?: unknown, retry?: number, comment?: string}} event
 * @returns {string} the text block, ending with a blank line
 */
export function formatSse({ id, event, data, retry, comment }) {
  let out = '';
  // A newline inside a comment, an id or an event name would end the field
  // early and let the rest be parsed as new fields (event injection).
  const clean = (s) => String(s).replace(/[\r\n]/g, ' ');
  if (comment !== undefined) out += `: ${clean(comment)}\n`;
  if (retry !== undefined) out += `retry: ${Math.trunc(retry)}\n`;
  if (id !== undefined) out += `id: ${clean(id)}\n`;
  if (event !== undefined) out += `event: ${clean(event)}\n`;
  if (data !== undefined) out += `data: ${JSON.stringify(data)}\n`;
  return `${out}\n`;
}

/**
 * Incremental parser for an event stream, as a client would use it: feed
 * it chunks as they arrive (a chunk may end anywhere, even inside a character) and it
 * returns the complete events. Comments are skipped; `data` is parsed as
 * JSON when possible.
 */
export class SseParser {
  #buffer = '';
  // One decoder for the whole stream: a chunk may end inside a multi-byte character.
  #decoder = new TextDecoder('utf-8');
  /** The id of the last event that carried one (what Last-Event-ID would send). */
  lastEventId = null;

  /**
   * @param {string|Buffer} chunk
   * @returns {{id: string|null, event: string, data: unknown}[]} events completed by this chunk
   */
  push(chunk) {
    this.#buffer += typeof chunk === 'string' ? chunk : this.#decoder.decode(chunk, { stream: true });
    const events = [];
    let end;
    // Normalise CRLF so servers that use \r\n are understood too.
    this.#buffer = this.#buffer.replace(/\r\n/g, '\n');
    while ((end = this.#buffer.indexOf('\n\n')) !== -1) {
      const block = this.#buffer.slice(0, end);
      this.#buffer = this.#buffer.slice(end + 2);
      const event = { id: null, event: 'message', data: undefined };
      const dataLines = [];
      for (const line of block.split('\n')) {
        if (line === '' || line.startsWith(':')) continue;
        const colon = line.indexOf(':');
        const field = colon === -1 ? line : line.slice(0, colon);
        const value = colon === -1 ? '' : line.slice(colon + 1).replace(/^ /, '');
        if (field === 'id') event.id = value;
        else if (field === 'event') event.event = value;
        else if (field === 'data') dataLines.push(value);
      }
      if (event.id !== null) this.lastEventId = event.id;
      if (dataLines.length === 0) continue; // comment-only block or a bare id
      const text = dataLines.join('\n');
      try {
        event.data = JSON.parse(text);
      } catch {
        event.data = text;
      }
      events.push(event);
    }
    return events;
  }
}
