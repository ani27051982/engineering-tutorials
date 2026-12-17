package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.hibernate6.relationships.RelationshipsLesson;
import com.tutorials.hibernate6.support.Library;
import com.tutorials.hibernate6.support.SampleData;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for lesson 3: owning sides, cascades and orphan removal.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RelationshipsLessonTest {

    private static Library seeded(String name) {
        Library library = Library.open(name);
        SampleData.seed(library);
        return library;
    }

    /** persist(author) cascades to its books. */
    @Test
    void cascadePersistSavesTheBooks() {
        try (Library library = seeded("unit_rel_cascade")) {
            assertEquals(2, RelationshipsLesson.cascadePersist(library));
        }
    }

    /** Changing only the mappedBy side does not move the foreign key. */
    @Test
    void inverseSideIsIgnored() {
        try (Library library = seeded("unit_rel_inverse")) {
            assertEquals("Yuval Noah Harari", RelationshipsLesson.changeOnlyInverseSide(library));
        }
    }

    /** Only Book.tags writes book_tag. */
    @Test
    void manyToManyOwningSideWrites() {
        try (Library library = seeded("unit_rel_m2m")) {
            assertArrayEquals(new long[] {1, 2, 2}, RelationshipsLesson.manyToMany(library));
        }
    }

    /** Removing from the collection deletes the book; removing the author deletes its books. */
    @Test
    void orphanRemovalAndCascadeRemoveDelete() {
        try (Library library = seeded("unit_rel_remove")) {
            assertArrayEquals(new long[] {SampleData.BOOKS, SampleData.BOOKS - 1}, RelationshipsLesson.orphanRemoval(library));
            assertArrayEquals(new long[] {SampleData.BOOKS - 1, SampleData.BOOKS - 2}, RelationshipsLesson.cascadeRemove(library));
        }
    }
}
