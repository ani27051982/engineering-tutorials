// STAND-IN models for lesson 06. They implement the same small ChatModel interface a real
// provider adapter would (messages + tool specs in, one turn out), but decide with fixed rules so
// every run prints the same transcript. No LLM, no network.
//
// Author: Animesh Kumar Dubey

/** What the agent tells the model about one MCP tool (name, description, JSON Schema). */
export interface ToolSpec {
  name: string;
  description: string;
  inputSchema: Record<string, unknown>;
}

export type ModelTurn =
  | { type: 'tool_call'; id: string; name: string; arguments: Record<string, unknown> }
  | { type: 'final'; text: string };

export type ChatMessage =
  | { role: 'user'; content: string }
  | { role: 'assistant'; turn: ModelTurn }
  | { role: 'tool'; toolCallId: string; name: string; content: string; isError: boolean };

export interface ChatModel {
  next(messages: ChatMessage[], tools: ToolSpec[]): Promise<ModelTurn>;
}

interface FoundBook {
  id: string;
  title: string;
  author: string;
}

/**
 * A rule-based "librarian". Understands one kind of request: "find a book by <author> [and reserve it]".
 * Calls only tools it was shown, reads tool results (including errors) and stops with an answer.
 */
export class FakeLibrarianModel implements ChatModel {
  private counter = 0;

  async next(messages: ChatMessage[], tools: ToolSpec[]): Promise<ModelTurn> {
    const task = messages.find((m): m is { role: 'user'; content: string } => m.role === 'user')?.content ?? '';
    const query = /\bby ([A-Za-z.' -]+?)(?: and|[.?!]|$)/i.exec(task)?.[1]?.trim() ?? task.trim();
    const wantsReserve = /\breserve\b/i.test(task);
    const has = (name: string) => tools.some((t) => t.name === name);
    const results = messages.filter((m): m is Extract<ChatMessage, { role: 'tool' }> => m.role === 'tool');
    const last = results.at(-1);

    if (!last) {
      if (!has('search_books')) return this.final('I cannot search the catalogue: no search tool is available.');
      return this.call('search_books', { query, available_only: true });
    }
    if (last.isError) return this.final(`The ${last.name} tool failed: ${last.content}`);

    if (last.name === 'search_books') {
      const books = (JSON.parse(last.content) as { books: FoundBook[] }).books;
      const first = books[0];
      if (!first) return this.final(`No available book by ${query} right now.`);
      if (!wantsReserve) return this.final(`Available: ${books.map((b) => `"${b.title}" (${b.id})`).join(', ')}.`);
      if (!has('reserve_book')) return this.final(`Found "${first.title}" (${first.id}), but I am not allowed to reserve books.`);
      return this.call('reserve_book', { id: first.id });
    }
    if (last.name === 'reserve_book') {
      const { book } = JSON.parse(last.content) as { book: FoundBook };
      return this.final(`Reserved "${book.title}" by ${book.author} (${book.id}).`);
    }
    return this.final('Done.');
  }

  private call(name: string, args: Record<string, unknown>): ModelTurn {
    this.counter += 1;
    return { type: 'tool_call', id: `call_${this.counter}`, name, arguments: args };
  }

  private final(text: string): ModelTurn {
    return { type: 'final', text };
  }
}

/** Stand-in for a model stuck in a loop: always searches again. Exercises the step limit. */
export class LoopingModel implements ChatModel {
  async next(): Promise<ModelTurn> {
    return { type: 'tool_call', id: 'loop', name: 'search_books', arguments: { query: 'a' } };
  }
}

/** Stand-in for a model that invents a tool, then gives up after seeing the error. */
export class HallucinatingModel implements ChatModel {
  async next(messages: ChatMessage[]): Promise<ModelTurn> {
    const last = messages.at(-1);
    if (last?.role === 'tool') return { type: 'final', text: `Gave up: ${last.content}` };
    return { type: 'tool_call', id: 'h1', name: 'delete_catalogue', arguments: {} };
  }
}
