package com.tutorials.hibernate7.relationships;

import com.tutorials.hibernate7.model.Author;
import com.tutorials.hibernate7.model.Book;
import com.tutorials.hibernate7.model.BookDetail;
import com.tutorials.hibernate7.model.Genre;
import com.tutorials.hibernate7.model.Tag;
import com.tutorials.hibernate7.support.Library;
import com.tutorials.hibernate7.support.SampleData;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.hibernate.Session;

/**
 * Lesson 3: associations between entities.
 *
 * <ul>
 *   <li><b>One-to-one</b>: {@link BookDetail} shares {@link Book}'s primary key with
 *       {@code @MapsId}.</li>
 *   <li><b>One-to-many / many-to-one, bidirectional</b>: {@code Book.author} is the owning side
 *       (the foreign key lives in {@code book}); {@code Author.books} is {@code mappedBy}, a
 *       mirror Hibernate reads but never writes. Changing only the mirror saves nothing.</li>
 *   <li><b>Many-to-many</b>: {@code Book.tags} owns the join table {@code book_tag};
 *       {@code Tag.books} is the mirror. For extra columns on the link (who tagged it, when),
 *       replace it with an entity {@code BookTag} and two many-to-ones.</li>
 *   <li><b>Cascade</b>: {@code cascade = ALL} on {@code Author.books} passes persist, merge and
 *       remove on to the books. Never cascade REMOVE on a many-to-many or a many-to-one: deleting
 *       a tag would delete every book that has it.</li>
 *   <li><b>orphanRemoval</b>: a book removed from {@code Author.books} is deleted, because a book
 *       cannot exist without an author.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class RelationshipsLesson {

    private RelationshipsLesson() {
    }

    private static Book book(Session session, String isbn) {
        return session.createSelectionQuery("from Book where isbn = :isbn", Book.class)
                .setParameter("isbn", isbn).getSingleResult();
    }

    private static Author author(Session session, String name) {
        return session.createSelectionQuery("from Author where name = :name", Author.class)
                .setParameter("name", name).getSingleResult();
    }

    private static long count(Session session, String hql) {
        return session.createSelectionQuery(hql, Long.class).getSingleResult();
    }

    /**
     * Persists a new author with two books through a single {@code persist(author)}.
     *
     * @param library a seeded library
     * @return number of books by that author found afterwards
     */
    public static long cascadePersist(Library library) {
        library.inTransaction(session -> {
            Author king = new Author("Gavin King", null);
            king.addBook(new Book("C01", "Hibernate in Action", Genre.PROGRAMMING, new BigDecimal("44.95"),
                    LocalDate.of(2004, 1, 1)));
            king.addBook(new Book("C02", "Java Persistence with Hibernate", Genre.PROGRAMMING,
                    new BigDecimal("49.99"), LocalDate.of(2006, 1, 1)));
            session.persist(king); // one call, three INSERTs at flush
        });
        return library.fromTransaction(session ->
                count(session, "select count(b) from Book b where b.author.name = 'Gavin King'"));
    }

    /**
     * Adds a book to another author's list without setting {@code book.author}.
     *
     * @param library a seeded library
     * @return the author of "Sapiens" after commit (unchanged: the mirror side is ignored)
     */
    public static String changeOnlyInverseSide(Library library) {
        library.inTransaction(session -> author(session, "Jane Austen").getBooks().add(book(session, "B08")));
        return library.fromTransaction(session -> book(session, "B08").getAuthor().getName());
    }

    /**
     * Tags a book through the owning side, then tries through the inverse side.
     *
     * @param library a seeded library
     * @return {tags of B08 after owning-side add, after inverse-side add}
     */
    public static long[] manyToMany(Library library) {
        String hql = "select count(t) from Book b join b.tags t where b.isbn = 'B08'";
        long before = library.fromTransaction(session -> count(session, hql));
        library.inTransaction(session -> {
            Tag classic = session.createSelectionQuery("from Tag where name = 'classic'", Tag.class).getSingleResult();
            book(session, "B08").addTag(classic); // sets both sides; Book.tags is saved
        });
        long afterOwning = library.fromTransaction(session -> count(session, hql));
        library.inTransaction(session -> {
            Tag science = session.createSelectionQuery("from Tag where name = 'science'", Tag.class).getSingleResult();
            science.getBooks().add(book(session, "B08")); // only the mirror: ignored
        });
        long afterInverse = library.fromTransaction(session -> count(session, hql));
        return new long[] {before, afterOwning, afterInverse};
    }

    /**
     * Removes "Homo Deus" from its author's list: orphanRemoval deletes the row.
     *
     * @param library a seeded library
     * @return {books before, books after}
     */
    public static long[] orphanRemoval(Library library) {
        long before = library.fromTransaction(session -> count(session, "select count(b) from Book b"));
        library.inTransaction(session -> {
            Author harari = author(session, "Yuval Noah Harari");
            harari.removeBook(book(session, "B09"));
        });
        long after = library.fromTransaction(session -> count(session, "select count(b) from Book b"));
        return new long[] {before, after};
    }

    /**
     * Removes an author: cascade REMOVE deletes the author's books (and their join-table rows).
     *
     * @param library a seeded library
     * @return {books before, books after}
     */
    public static long[] cascadeRemove(Library library) {
        long before = library.fromTransaction(session -> count(session, "select count(b) from Book b"));
        library.inTransaction(session -> session.remove(author(session, "Craig Walls")));
        long after = library.fromTransaction(session -> count(session, "select count(b) from Book b"));
        return new long[] {before, after};
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Lesson 3: relationships ==");
        try (Library library = Library.open("relationships")) {
            SampleData.seed(library);
            library.inTransaction(session -> {
                Book effective = book(session, "B04");
                BookDetail detail = session.find(BookDetail.class, effective.getId());
                out.println("one-to-one (@MapsId): detail of '" + effective.getTitle() + "' has id "
                        + detail.getId() + " = book id " + effective.getId() + ", " + detail.getPages() + " pages");
                Author bloch = author(session, "Joshua Bloch");
                out.println("one-to-many: " + bloch.getName() + " wrote " + bloch.getBooks().stream()
                        .map(Book::getTitle).collect(java.util.stream.Collectors.toList()));
                out.println("many-to-one: '" + effective.getTitle() + "' -> " + effective.getAuthor().getName()
                        + ", published by " + effective.getPublisher().getName());
                out.println("many-to-many: '" + effective.getTitle() + "' tags " + effective.getTags().stream()
                        .map(Tag::getName).sorted().collect(java.util.stream.Collectors.toList()));
            });
            out.println("cascade persist: one persist(author) saved " + cascadePersist(library) + " books");
            out.println("only Author.books changed (mappedBy side): 'Sapiens' still by "
                    + changeOnlyInverseSide(library));
            long[] tags = manyToMany(library);
            out.println("many-to-many: 'Sapiens' had " + tags[0] + " tag, owning side add -> " + tags[1]
                    + ", inverse side add -> " + tags[2] + " (ignored)");
            long[] orphans = orphanRemoval(library);
            out.println("orphanRemoval: removeBook('Homo Deus') -> books " + orphans[0] + " -> " + orphans[1]);
            long[] removed = cascadeRemove(library);
            out.println("cascade remove: remove(Craig Walls) -> books " + removed[0] + " -> " + removed[1]);
        }
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
