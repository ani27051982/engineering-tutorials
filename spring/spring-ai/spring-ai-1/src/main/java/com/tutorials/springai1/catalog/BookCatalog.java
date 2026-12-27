package com.tutorials.springai1.catalog;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.stereotype.Component;

/**
 * In-memory book catalogue shared by the tools, the fake model and the REST layer.
 *
 * <p>The data is fixed on purpose: every demo and every golden file depends on it, so changing a
 * book here is a visible, reviewable change of behaviour. A real application would use Spring
 * Data; the AI features would not change at all, because they only see the methods below.
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class BookCatalog {

    /** The genres the assistant understands, longest first so "science fiction" wins over "fiction". */
    public static final List<String> GENRES =
            List.of("science fiction", "adventure", "fantasy", "mystery", "romance", "gothic");

    /** Eight classics; ids are stable because tests and document ids refer to them. */
    private static final List<Book> BOOKS = List.of(
            new Book("dune", "Dune", "Frank Herbert", 1965, "science fiction",
                    "A desert planet, a precious spice and a young heir caught in a struggle for power.", 4, 3),
            new Book("foundation", "Foundation", "Isaac Asimov", 1951, "science fiction",
                    "A mathematician predicts the fall of a galactic empire and plans how to shorten the dark age.", 3, 0),
            new Book("neuromancer", "Neuromancer", "William Gibson", 1984, "science fiction",
                    "A washed-up hacker is hired for one last job inside cyberspace.", 2, 2),
            new Book("the-hobbit", "The Hobbit", "J. R. R. Tolkien", 1937, "fantasy",
                    "A home-loving hobbit joins thirteen dwarves on a quest to reclaim a treasure guarded by a dragon.", 5, 4),
            new Book("frankenstein", "Frankenstein", "Mary Shelley", 1818, "gothic",
                    "A young scientist creates a living creature and is haunted by what he has made.", 2, 1),
            new Book("pride-and-prejudice", "Pride and Prejudice", "Jane Austen", 1813, "romance",
                    "Elizabeth Bennet and Mr Darcy overcome pride and first impressions.", 3, 3),
            new Book("moby-dick", "Moby-Dick", "Herman Melville", 1851, "adventure",
                    "Captain Ahab hunts the white whale that took his leg.", 1, 1),
            new Book("the-name-of-the-rose", "The Name of the Rose", "Umberto Eco", 1980, "mystery",
                    "A friar investigates a series of deaths in a medieval abbey with a secret library.", 2, 1));

    /**
     * Returns every book in catalogue order.
     *
     * @return an immutable list of all books
     */
    public List<Book> findAll() {
        return BOOKS;
    }

    /**
     * Looks a book up by its id.
     *
     * @param id the book id, e.g. {@code dune}
     * @return the book, or empty when the id is unknown
     */
    public Optional<Book> findById(String id) {
        return BOOKS.stream().filter(b -> b.id().equals(id)).findFirst();
    }

    /**
     * Finds the book whose title appears in a free-text sentence ("Is Dune available?").
     *
     * <p>Longest title first, so "The Name of the Rose" is not mistaken for a shorter title that
     * happens to be part of it. Case-insensitive because users do not type capitals.
     *
     * @param text any user sentence
     * @return the mentioned book, or empty when no title occurs in the text
     */
    public Optional<Book> findMentionedIn(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return BOOKS.stream()
                .sorted(Comparator.comparingInt((Book b) -> b.title().length()).reversed())
                .filter(b -> lower.contains(b.title().toLowerCase(Locale.ROOT)))
                .findFirst();
    }

    /**
     * Finds a book by (part of) its title, ignoring case. A blank title finds nothing: the empty
     * string is part of every title and would pick the first book of the catalogue.
     *
     * @param title full or partial title, as a tool argument from the model (may be null or blank)
     * @return the first matching book, or empty
     */
    public Optional<Book> findByTitle(String title) {
        if (title == null || title.isBlank()) {
            return Optional.empty();
        }
        String needle = title.toLowerCase(Locale.ROOT).trim();
        return BOOKS.stream().filter(b -> b.title().toLowerCase(Locale.ROOT).contains(needle)).findFirst();
    }

    /**
     * Lists the books of an author, matching on any part of the name ("Asimov" finds Isaac Asimov).
     *
     * @param author full or partial author name; null or blank finds nothing
     * @return matching books in catalogue order, possibly empty
     */
    public List<Book> findByAuthor(String author) {
        if (author == null || author.isBlank()) {
            return List.of();
        }
        String needle = author.toLowerCase(Locale.ROOT).trim();
        return BOOKS.stream().filter(b -> b.author().toLowerCase(Locale.ROOT).contains(needle)).toList();
    }

    /**
     * Lists the books of one genre.
     *
     * @param genre one of {@link #GENRES}
     * @return matching books in catalogue order, possibly empty
     */
    public List<Book> findByGenre(String genre) {
        return BOOKS.stream().filter(b -> b.genre().equalsIgnoreCase(genre)).toList();
    }

    /**
     * Detects which genre a sentence talks about ("a fantasy book", "some sci-fi").
     *
     * @param text any user sentence
     * @return the genre, or empty when none is mentioned
     */
    public Optional<String> genreMentionedIn(String text) {
        String lower = text.toLowerCase(Locale.ROOT).replace("sci-fi", "science fiction");
        return GENRES.stream().filter(lower::contains).findFirst();
    }
}
