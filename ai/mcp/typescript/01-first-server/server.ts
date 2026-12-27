// Lesson 01: a first MCP server for the library catalogue.
// Tools (search_books, reserve_book) with zod input schemas and structured output, a static
// resource, a templated resource (catalogue://books/{id}) and a prompt (summarise_book).
//
// Author: Animesh Kumar Dubey
import * as z from 'zod';
import { McpServer, ResourceTemplate, type McpServerOptions } from '@modelcontextprotocol/sdk/server/mcp.js';
import { completable } from '@modelcontextprotocol/sdk/server/completable.js';
import { McpError, type CallToolResult } from '@modelcontextprotocol/sdk/types.js';
import { BookSchema, Catalogue, CatalogueError, type Book } from '../shared/catalogue.js';

export const SERVER_INFO = { name: 'library-catalogue', version: '1.0.0' } as const;

/**
 * JSON-RPC code of "resource not found" up to protocol 2025-11-25, which this SDK speaks. From
 * 2026-07-28 the code is -32602, which the SDK already uses for unknown URIs.
 */
export const RESOURCE_NOT_FOUND = -32002;

export const SearchInput = {
  query: z.string().trim().min(1).max(100).describe('Words to look for in the title or author'),
  available_only: z.boolean().default(false).describe('Only return books that can be reserved now'),
  limit: z.number().int().min(1).max(20).default(5).describe('Maximum number of books to return')
};
export const SearchOutput = { books: z.array(BookSchema), total: z.number().int() };

export const ReserveInput = { id: z.string().describe('Book id, for example bk-001') };
export const ReserveOutput = { book: BookSchema, reserved: z.literal(true) };

/** Text plus structuredContent: old clients read the text, new ones the typed object. */
export function structured<T extends Record<string, unknown>>(value: T): CallToolResult {
  return { content: [{ type: 'text', text: JSON.stringify(value) }], structuredContent: value };
}

/** A tool *execution* error: the model sees it and can recover. Not a JSON-RPC error. */
export function toolError(message: string): CallToolResult {
  return { content: [{ type: 'text', text: message }], isError: true };
}

export function bookUri(id: string): string {
  return `catalogue://books/${id}`;
}

function bookJson(uri: string, book: Book) {
  return { uri, mimeType: 'application/json', text: JSON.stringify(book) };
}

/**
 * Registers every lesson-01 feature on an existing server. Later lessons call this on a server
 * they built with extra capabilities (logging, auth), so the catalogue surface stays identical.
 */
export function registerLibraryFeatures(server: McpServer, catalogue: Catalogue): void {
  server.registerTool(
    'search_books',
    {
      title: 'Search books',
      description: 'Search the library catalogue by title or author. Returns at most `limit` books.',
      inputSchema: SearchInput,
      outputSchema: SearchOutput,
      annotations: { readOnlyHint: true, openWorldHint: false }
    },
    async ({ query, available_only, limit }) =>
      structured(catalogue.search(query, { availableOnly: available_only, limit }))
  );

  server.registerTool(
    'reserve_book',
    {
      title: 'Reserve a book',
      description: 'Reserve one available book by id. Fails if the book is unknown or already reserved.',
      inputSchema: ReserveInput,
      outputSchema: ReserveOutput,
      annotations: { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: false }
    },
    async ({ id }) => {
      try {
        return structured({ book: catalogue.reserve(id), reserved: true as const });
      } catch (err) {
        // Domain failures become isError results. Throwing would also work (the SDK wraps it),
        // but returning keeps the message under our control and skips output validation.
        if (err instanceof CatalogueError) return toolError(`${err.code}: ${err.message}`);
        throw err;
      }
    }
  );

  // Static resource: one fixed URI.
  server.registerResource(
    'catalogue-index',
    'catalogue://books',
    { title: 'Catalogue index', description: 'Every book, as a JSON array', mimeType: 'application/json' },
    async (uri) => ({
      contents: [{ uri: uri.href, mimeType: 'application/json', text: JSON.stringify(catalogue.list()) }]
    })
  );

  // Templated resource: one URI per book. `list` makes each book show up in resources/list;
  // `complete` answers completion/complete for the {id} variable.
  server.registerResource(
    'book',
    new ResourceTemplate('catalogue://books/{id}', {
      list: async () => ({
        resources: catalogue.list().map((b) => ({ uri: bookUri(b.id), name: b.title, mimeType: 'application/json' }))
      }),
      complete: { id: (value) => catalogue.list().map((b) => b.id).filter((id) => id.startsWith(value)) }
    }),
    { title: 'Book', description: 'One book by id', mimeType: 'application/json' },
    async (uri, { id }) => {
      const book = typeof id === 'string' ? catalogue.get(id) : undefined;
      if (!book) throw new McpError(RESOURCE_NOT_FOUND, `Resource not found: ${uri.href}`, { uri: uri.href });
      return { contents: [bookJson(uri.href, book)] };
    }
  );

  // Prompt: a reusable message template. Arguments are always strings on the wire, so the schema
  // is strings and enums only. The book travels as an embedded resource, not pasted text.
  server.registerPrompt(
    'summarise_book',
    {
      title: 'Summarise a book',
      description: 'Ask the model for a summary of one catalogue book',
      argsSchema: {
        id: completable(z.string().describe('Book id'), (value) =>
          catalogue.list().map((b) => b.id).filter((id) => id.startsWith(value))
        ),
        style: z.enum(['short', 'detailed']).optional().describe('short (default) or detailed')
      }
    },
    async ({ id, style }) => {
      const book = catalogue.get(id);
      if (!book) throw new McpError(RESOURCE_NOT_FOUND, `No book with id ${id}`);
      const length = style === 'detailed' ? 'three paragraphs' : 'two sentences';
      return {
        description: `Summary of ${book.title}`,
        messages: [
          { role: 'user', content: { type: 'resource', resource: bookJson(bookUri(book.id), book) } },
          {
            role: 'user',
            content: { type: 'text', text: `Summarise "${book.title}" by ${book.author} (${book.year}) in ${length}.` }
          }
        ]
      };
    }
  );
}

/** A ready server. Pass `options` to add capabilities (later lessons add logging). */
export function createLibraryServer(catalogue = new Catalogue(), options: McpServerOptions = {}): McpServer {
  const server = new McpServer(SERVER_INFO, {
    instructions: 'Library catalogue. Use search_books before reserve_book; ids look like bk-001.',
    ...options
  });
  registerLibraryFeatures(server, catalogue);
  return server;
}
