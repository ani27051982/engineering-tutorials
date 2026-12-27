"""The library catalogue: the domain of every MCP lesson (Python, Java and TypeScript have one each).

Author: Animesh Kumar Dubey

Plain Python with no MCP import, on purpose: the protocol layer (server.py) is a thin
adapter over ordinary domain code, which is how you keep an MCP server testable.
The data set is fixed so every demo and golden file is deterministic.
"""

from __future__ import annotations

from dataclasses import dataclass

from pydantic import BaseModel, Field


class Book(BaseModel):
    """One catalogue entry. The same five fields in every language."""

    id: str = Field(description="Catalogue id, e.g. 'b1'.")
    title: str
    author: str
    year: int
    available: bool = Field(description="False once a copy is reserved or on loan.")


# The data set of the Python lessons. Java and TypeScript have six rows of their own.
SEED_BOOKS: tuple[Book, ...] = (
    Book(id="b1", title="Dune", author="Frank Herbert", year=1965, available=True),
    Book(id="b2", title="Neuromancer", author="William Gibson", year=1984, available=False),
    Book(id="b3", title="The Left Hand of Darkness", author="Ursula K. Le Guin", year=1969, available=True),
    Book(id="b4", title="Foundation", author="Isaac Asimov", year=1951, available=True),
    Book(id="b5", title="Hyperion", author="Dan Simmons", year=1989, available=True),
    Book(id="b6", title="The Dispossessed", author="Ursula K. Le Guin", year=1974, available=False),
)


class CatalogueError(Exception):
    """A domain failure the caller (a model) could fix with a better argument."""


@dataclass
class Catalogue:
    """In-memory catalogue. One instance per server, so every test gets fresh state."""

    books: dict[str, Book]

    @classmethod
    def seeded(cls) -> Catalogue:
        return cls(books={b.id: b.model_copy() for b in SEED_BOOKS})

    def all(self) -> list[Book]:
        return sorted(self.books.values(), key=lambda b: b.id)

    def get(self, book_id: str) -> Book | None:
        return self.books.get(book_id)

    def search(self, query: str, available_only: bool = False, limit: int = 10) -> list[Book]:
        """Case-insensitive substring match on title or author, ordered by id."""
        needle = query.strip().lower()
        hits = [
            b
            for b in self.all()
            if (needle in b.title.lower() or needle in b.author.lower()) and (b.available or not available_only)
        ]
        return hits[:limit]

    def reserve(self, book_id: str) -> Book:
        """Mark a book as reserved. Raises CatalogueError for unknown or unavailable books."""
        book = self.books.get(book_id)
        if book is None:
            raise CatalogueError(f"No book with id {book_id!r}. Use search_books to find a valid id.")
        if not book.available:
            raise CatalogueError(f"{book.title!r} ({book_id}) is already reserved or on loan.")
        reserved = book.model_copy(update={"available": False})
        self.books[book_id] = reserved
        return reserved

