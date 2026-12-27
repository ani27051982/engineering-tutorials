// Lesson 02: an MCP client for the library catalogue.
// Connects over any transport, lists tools (following pagination cursors), calls tools, reads
// resources, gets prompts, and keeps the three kinds of failure apart.
//
// Author: Animesh Kumar Dubey
import * as z from 'zod';
import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import type { Transport } from '@modelcontextprotocol/sdk/shared/transport.js';
import type { RequestOptions } from '@modelcontextprotocol/sdk/shared/protocol.js';
import {
  ErrorCode,
  McpError,
  type CallToolResult,
  type GetPromptResult,
  type Tool
} from '@modelcontextprotocol/sdk/types.js';
import { BookSchema, type Book } from '../shared/catalogue.js';
import { CLIENT_INFO } from '../shared/harness.js';
import { RESOURCE_NOT_FOUND } from '../01-first-server/server.js';

/** The tool ran and reported failure (isError: true). The text is meant for the model or the user. */
export class ToolCallError extends Error {
  constructor(
    readonly tool: string,
    readonly text: string
  ) {
    super(`${tool} failed: ${text}`);
    this.name = 'ToolCallError';
  }
}

export type FailureKind = 'tool' | 'protocol' | 'timeout' | 'transport' | 'unknown';

/**
 * Which kind of failure is this?
 * - tool:      the call reached the tool and the tool said no (retry with other arguments).
 * - protocol:  the server rejected the request itself (bad method, unknown prompt, bad params).
 * - timeout:   no answer in time, or the caller aborted (the SDK reports both as RequestTimeout).
 * - transport: the connection is gone; reconnect before anything else.
 */
export function classifyFailure(err: unknown): FailureKind {
  if (err instanceof ToolCallError) return 'tool';
  if (err instanceof McpError) {
    if (err.code === ErrorCode.RequestTimeout) return 'timeout';
    if (err.code === ErrorCode.ConnectionClosed) return 'transport';
    return 'protocol';
  }
  if (err instanceof Error && /not connected/i.test(err.message)) return 'transport';
  return 'unknown';
}

const SearchResult = z.object({ books: z.array(BookSchema), total: z.number().int() });
const ReserveResult = z.object({ book: BookSchema, reserved: z.literal(true) });

export type ReserveOutcome = { ok: true; book: Book } | { ok: false; reason: string };

/** Joins the text blocks of a tool result (what a model would read). */
export function resultText(result: CallToolResult): string {
  return result.content
    .filter((c): c is { type: 'text'; text: string } => c.type === 'text')
    .map((c) => c.text)
    .join('\n');
}

export class LibraryClient {
  constructor(readonly client: Client = new Client(CLIENT_INFO)) {}

  /** Connects and runs the initialize handshake (protocol version and capability negotiation). */
  static async connect(transport: Transport, client?: Client): Promise<LibraryClient> {
    const lib = new LibraryClient(client);
    await lib.client.connect(transport);
    return lib;
  }

  /**
   * Every tool, following nextCursor. A server may page its list; a client that reads only the
   * first page silently loses tools. `maxPages` stops a buggy server that never ends the list.
   */
  async listAllTools(maxPages = 50): Promise<Tool[]> {
    const tools: Tool[] = [];
    let cursor: string | undefined;
    for (let page = 0; page < maxPages; page += 1) {
      const result = await this.client.listTools(cursor ? { cursor } : undefined);
      tools.push(...result.tools);
      cursor = result.nextCursor;
      if (!cursor) return tools;
    }
    throw new Error(`tools/list did not finish after ${maxPages} pages`);
  }

  /** Calls a tool and turns isError into a ToolCallError; protocol errors pass through as McpError. */
  async call(name: string, args: Record<string, unknown>, options?: RequestOptions): Promise<CallToolResult> {
    const result = (await this.client.callTool({ name, arguments: args }, undefined, options)) as CallToolResult;
    if (result.isError) throw new ToolCallError(name, resultText(result));
    return result;
  }

  async searchBooks(query: string, opts: { availableOnly?: boolean; limit?: number } = {}): Promise<z.infer<typeof SearchResult>> {
    const args: Record<string, unknown> = { query };
    if (opts.availableOnly !== undefined) args.available_only = opts.availableOnly;
    if (opts.limit !== undefined) args.limit = opts.limit;
    const result = await this.call('search_books', args);
    // The SDK already checked structuredContent against the tool's outputSchema (JSON Schema, via
    // ajv). Parsing again with zod gives us a typed value and guards against a server without one.
    return SearchResult.parse(result.structuredContent);
  }

  /** A failed reservation is an expected outcome, so it is a value, not an exception. */
  async reserveBook(id: string): Promise<ReserveOutcome> {
    try {
      const result = await this.call('reserve_book', { id });
      return { ok: true, book: ReserveResult.parse(result.structuredContent).book };
    } catch (err) {
      if (err instanceof ToolCallError) return { ok: false, reason: err.text };
      throw err;
    }
  }

  /** Reads catalogue://books/{id}; an unknown id is `undefined`, any other error is rethrown. */
  async readBook(id: string): Promise<Book | undefined> {
    try {
      const { contents } = await this.client.readResource({ uri: `catalogue://books/${id}` });
      const first = contents[0];
      if (!first || !('text' in first)) throw new Error('book resource had no text content');
      return BookSchema.parse(JSON.parse(first.text));
    } catch (err) {
      // -32002 up to protocol 2025-11-25, -32602 from 2026-07-28 (and from this SDK for a URI that
      // matches no resource).
      if (err instanceof McpError && (err.code === RESOURCE_NOT_FOUND || err.code === ErrorCode.InvalidParams)) return undefined;
      throw err;
    }
  }

  async summarisePrompt(id: string, style?: 'short' | 'detailed'): Promise<GetPromptResult> {
    return this.client.getPrompt({ name: 'summarise_book', arguments: style ? { id, style } : { id } });
  }

  async close(): Promise<void> {
    await this.client.close();
  }
}
