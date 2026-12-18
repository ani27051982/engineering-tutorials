// Lesson 04: server features that need the client's help or run for a while.
//   recommend_book            sampling: the server asks the CLIENT's model for a completion
//   reserve_with_confirmation elicitation: the server asks the USER a structured question
//   export_catalogue          progress notifications, cancellation and logging
//
// Author: Animesh Kumar Dubey
import * as z from 'zod';
import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { BookSchema, Catalogue } from '../shared/catalogue.js';
import { registerLibraryFeatures, SERVER_INFO, structured, toolError } from '../01-first-server/server.js';

export interface AdvancedHooks {
  /** Called when a long tool stops because the client cancelled it (step = books done so far). */
  onCancelled?: (tool: string, step: number) => void;
}

export const PICKUP_BRANCHES = ['central', 'north', 'south'] as const;

/** Sleeps `ms`, or rejects at once when `signal` aborts. No timer is left behind either way. */
export function abortableSleep(ms: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal.aborted) return reject(signal.reason);
    const onAbort = () => {
      clearTimeout(timer);
      reject(signal.reason);
    };
    const timer = setTimeout(() => {
      signal.removeEventListener('abort', onAbort);
      resolve();
    }, ms);
    signal.addEventListener('abort', onAbort, { once: true });
  });
}

export function createAdvancedLibraryServer(catalogue = new Catalogue(), hooks: AdvancedHooks = {}): McpServer {
  // `logging: {}` makes the SDK answer logging/setLevel and filter sendLoggingMessage by level.
  const server = new McpServer({ ...SERVER_INFO, name: 'library-catalogue-advanced' }, { capabilities: { logging: {} } });
  registerLibraryFeatures(server, catalogue);

  server.registerTool(
    'recommend_book',
    {
      description: "Recommend one available book for a mood, using the client's own model (sampling).",
      inputSchema: { mood: z.string().trim().min(1).max(50) },
      outputSchema: { book: BookSchema, model: z.string() },
      annotations: { readOnlyHint: true }
    },
    async ({ mood }, extra) => {
      // Capabilities were negotiated at initialize; never send a request the client cannot handle.
      if (!server.server.getClientCapabilities()?.sampling) return toolError('This client does not support sampling.');
      const available = catalogue.list().filter((b) => b.available);
      const result = await server.server.createMessage(
        {
          systemPrompt: 'You are a librarian. Answer with exactly one book id from the list.',
          messages: [
            {
              role: 'user',
              content: {
                type: 'text',
                text: [`Mood: ${mood}`, 'Books:', ...available.map((b) => `${b.id}: ${b.title} by ${b.author}`)].join('\n')
              }
            }
          ],
          maxTokens: 20,
          temperature: 0,
          // Preferences are hints; the client picks the model and may show the request to the user.
          modelPreferences: { hints: [{ name: 'small' }], speedPriority: 0.8, intelligencePriority: 0.2 },
          includeContext: 'none'
        },
        // relatedRequestId ties the request to this tool call (over HTTP it rides the same stream);
        // the signal cancels it if the tool call itself is cancelled.
        { relatedRequestId: extra.requestId, signal: extra.signal, timeout: 30_000 }
      );
      const blocks = Array.isArray(result.content) ? result.content : [result.content];
      const text = blocks.map((b) => (b.type === 'text' ? b.text : '')).join(' ');
      // Model output is untrusted input: accept it only if it names a book we actually offered.
      const book = available.find((b) => b.id === text.match(/bk-\d{3}/)?.[0]);
      if (!book) return toolError(`The model did not return a valid book id: ${JSON.stringify(text.slice(0, 80))}`);
      return structured({ book, model: result.model });
    }
  );

  server.registerTool(
    'reserve_with_confirmation',
    {
      description: 'Reserve a book after the user confirms and picks a pickup branch (elicitation).',
      inputSchema: { id: z.string() },
      outputSchema: {
        status: z.enum(['reserved', 'not_confirmed', 'declined', 'cancelled']),
        book: BookSchema.optional(),
        branch: z.enum(PICKUP_BRANCHES).optional()
      }
    },
    async ({ id }, extra) => {
      const book = catalogue.get(id);
      if (!book) return toolError(`NOT_FOUND: No book with id ${id}`);
      if (!book.available) return toolError(`ALREADY_RESERVED: ${book.title} (${id}) is not available`);
      if (!server.server.getClientCapabilities()?.elicitation?.form) {
        return toolError('This client cannot ask the user to confirm; use reserve_book instead.');
      }
      // Form elicitation: a flat object of primitive fields. Never ask for secrets this way.
      const answer = await server.server.elicitInput(
        {
          mode: 'form',
          message: `Reserve "${book.title}" by ${book.author}? Choose a pickup branch.`,
          requestedSchema: {
            type: 'object',
            properties: {
              confirm: { type: 'boolean', title: 'Confirm reservation' },
              branch: { type: 'string', title: 'Pickup branch', enum: [...PICKUP_BRANCHES] }
            },
            required: ['confirm', 'branch']
          }
        },
        { relatedRequestId: extra.requestId, signal: extra.signal }
      );
      // The SDK has already checked accepted content against requestedSchema.
      if (answer.action === 'decline') return structured({ status: 'declined' as const });
      if (answer.action === 'cancel') return structured({ status: 'cancelled' as const });
      const content = answer.content as { confirm: boolean; branch: (typeof PICKUP_BRANCHES)[number] };
      if (!content.confirm) return structured({ status: 'not_confirmed' as const });
      // Re-check after the wait: someone else may have reserved it while the user was deciding.
      try {
        return structured({ status: 'reserved' as const, book: catalogue.reserve(id), branch: content.branch });
      } catch (err) {
        return toolError((err as Error).message);
      }
    }
  );

  server.registerTool(
    'export_catalogue',
    {
      description: 'Export every book, one at a time, reporting progress. delay_ms slows each step for demos.',
      inputSchema: { delay_ms: z.number().int().min(0).max(5000).default(0) },
      outputSchema: { exported: z.number().int(), ids: z.array(z.string()) }
    },
    async ({ delay_ms }, extra) => {
      const books = catalogue.list();
      const ids: string[] = [];
      // Present only if the client passed onprogress (the SDK then sets _meta.progressToken).
      const progressToken = extra._meta?.progressToken;
      for (const book of books) {
        await server.sendLoggingMessage({ level: 'debug', logger: 'export', data: `reading ${book.id}` }, extra.sessionId);
        ids.push(book.id);
        if (progressToken !== undefined) {
          await extra.sendNotification({
            method: 'notifications/progress',
            params: { progressToken, progress: ids.length, total: books.length, message: `exported ${book.id}` }
          });
        }
        await server.sendLoggingMessage({ level: 'info', logger: 'export', data: `exported ${book.id}` }, extra.sessionId);
        if (delay_ms > 0 && ids.length < books.length) {
          try {
            await abortableSleep(delay_ms, extra.signal);
          } catch {
            // notifications/cancelled arrived: stop work now. Whatever we return is discarded by
            // the SDK (the client has already given up on this request id).
            hooks.onCancelled?.('export_catalogue', ids.length);
            return toolError('cancelled');
          }
        }
      }
      return structured({ exported: ids.length, ids });
    }
  );

  return server;
}
