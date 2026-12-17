package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import com.tutorials.springmvc7.nullsafety.Titles;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests of {@link Titles}, the JSpecify null-safety example: each {@code @Nullable}
 * parameter is exercised with null to prove the method really handles it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TitlesTest {

    /** A null or blank subtitle is simply left out. */
    @Test
    void displayTitleHandlesNullSubtitle() {
        assertThat(Titles.displayTitle("Clean Code", null)).isEqualTo("Clean Code");
        assertThat(Titles.displayTitle("Clean Code", " ")).isEqualTo("Clean Code");
        assertThat(Titles.displayTitle("Clean Code", "A Handbook")).isEqualTo("Clean Code: A Handbook");
    }

    /** {@code List<@Nullable String>}: the elements may be null, the list may not. */
    @Test
    void firstNonBlankSkipsNullElements() {
        List<@Nullable String> candidates = Arrays.asList(null, "", "  ", "second choice", "third");
        assertThat(Titles.firstNonBlank(candidates)).isEqualTo("second choice");
        assertThat(Titles.firstNonBlank(Arrays.asList(null, " "))).isNull();
    }

    /** Optional for "maybe" return values: empty for a missing author. */
    @Test
    void initialsAreEmptyForNullAuthor() {
        assertThat(Titles.initials(null)).isEmpty();
        assertThat(Titles.initials("Robert C. Martin")).contains("RCM");
        assertThat(Titles.initials("Erich Gamma & Richard Helm")).contains("EG, RH");
    }

    /** "A &amp; B" splits into two names, extra spaces removed. */
    @Test
    void splitAuthorsTrimsEachName() {
        assertThat(Titles.splitAuthors("Erich Gamma &  Richard Helm")).containsExactly("Erich Gamma", "Richard Helm");
        assertThat(Titles.splitAuthors("Jane Austen")).containsExactly("Jane Austen");
    }

    /** Slugs keep only lower-case letters and digits joined by dashes. */
    @Test
    void slugIsUrlFriendly() {
        assertThat(Titles.slug("To Kill a Mockingbird!")).isEqualTo("to-kill-a-mockingbird");
    }
}
