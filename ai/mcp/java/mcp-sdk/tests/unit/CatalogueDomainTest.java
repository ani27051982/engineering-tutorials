package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.tutorials.mcp.catalogue.Book;
import com.tutorials.mcp.catalogue.BookCatalogue;

/**
 * The domain service on its own, with no MCP in sight.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CatalogueDomainTest {

    private final BookCatalogue catalogue = new BookCatalogue();

    @Test
    void searchMatchesTitleOrAuthorCaseInsensitivelyAndHonoursTheLimit() {
        assertThat(catalogue.search("DUNE", 5)).extracting(Book::id).containsExactly("B001");
        assertThat(catalogue.search("le guin", 5)).extracting(Book::title).containsExactly("The Left Hand of Darkness");
        assertThat(catalogue.search("the", 1)).hasSize(1);
        assertThat(catalogue.search("   ", 5)).isEmpty();
    }

    @Test
    void reserveIsNotIdempotent() {
        BookCatalogue.Reservation r = catalogue.reserve("B001", "M-1");
        assertThat(r.reservationId()).isEqualTo("R-M-1-B001");
        assertThat(catalogue.find("B001")).get().extracting(Book::available).isEqualTo(false);
        assertThatThrownBy(() -> catalogue.reserve("B001", "M-2")).hasMessage("Dune is not available right now");
        assertThatThrownBy(() -> catalogue.reserve("B999", "M-2")).hasMessage("No book with id B999");
    }
}
