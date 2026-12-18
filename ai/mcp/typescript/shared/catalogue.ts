// The shared example domain for every MCP lesson: a small library catalogue.
// Plain TypeScript, no MCP here, so each lesson can wrap the same logic in a different way and
// the Python and Java versions of this section can mirror it field for field.
//
// Author: Animesh Kumar Dubey
import * as z from 'zod';

/** One book. Field names match the Python and Java versions of this section. */
export const BookSchema = z.object({
  id: z.string(),
  title: z.string(),
  author: z.string(),
  year: z.number().int(),
  available: z.boolean()
});
export type Book = z.infer<typeof BookSchema>;

/** Ids look like `bk-001`. Lessons validate against this before touching the catalogue. */
export const BOOK_ID_PATTERN = /^bk-\d{3}$/;

export const SEED_BOOKS: readonly Book[] = Object.freeze([
  { id: 'bk-001', title: 'Pride and Prejudice', author: 'Jane Austen', year: 1813, available: true },
  { id: 'bk-002', title: 'Frankenstein', author: 'Mary Shelley', year: 1818, available: true },
  { id: 'bk-003', title: 'Moby-Dick', author: 'Herman Melville', year: 1851, available: true },
  { id: 'bk-004', title: 'Middlemarch', author: 'George Eliot', year: 1871, available: false },
  { id: 'bk-005', title: 'The Time Machine', author: 'H. G. Wells', year: 1895, available: true },
  { id: 'bk-006', title: 'Dracula', author: 'Bram Stoker', year: 1897, available: true }
]);

export type CatalogueErrorCode = 'NOT_FOUND' | 'ALREADY_RESERVED';

/** A domain error. MCP layers turn it into a tool error result (isError), never a protocol error. */
export class CatalogueError extends Error {
  constructor(
    readonly code: CatalogueErrorCode,
    message: string
  ) {
    super(message);
    this.name = 'CatalogueError';
  }
}

export interface SearchOptions {
  availableOnly?: boolean;
  limit?: number;
}

/**
 * In-memory catalogue. Each instance owns a deep copy of the seed, so two servers (or two tests)
 * never share reservations by accident.
 */
export class Catalogue {
  private readonly books = new Map<string, Book>();

  constructor(seed: readonly Book[] = SEED_BOOKS) {
    for (const book of seed) this.books.set(book.id, { ...book });
  }

  /** All books in id order (copies, so callers cannot mutate the store). */
  list(): Book[] {
    return [...this.books.values()].sort((a, b) => a.id.localeCompare(b.id)).map((b) => ({ ...b }));
  }

  get(id: string): Book | undefined {
    const book = this.books.get(id);
    return book ? { ...book } : undefined;
  }

  /**
   * Case-insensitive substring match on title or author, results in id order.
   * Returns the page and the total number of matches (so a caller can tell the page was cut).
   */
  search(query: string, { availableOnly = false, limit = 5 }: SearchOptions = {}): { books: Book[]; total: number } {
    const needle = query.trim().toLowerCase();
    const matches = this.list().filter(
      (b) =>
        (b.title.toLowerCase().includes(needle) || b.author.toLowerCase().includes(needle)) &&
        (!availableOnly || b.available)
    );
    return { books: matches.slice(0, limit), total: matches.length };
  }

  /** Marks a book as reserved. Not idempotent on purpose: a second call is an error. */
  reserve(id: string): Book {
    const book = this.books.get(id);
    if (!book) throw new CatalogueError('NOT_FOUND', `No book with id ${id}`);
    if (!book.available) throw new CatalogueError('ALREADY_RESERVED', `${book.title} (${id}) is not available`);
    book.available = false;
    return { ...book };
  }
}
