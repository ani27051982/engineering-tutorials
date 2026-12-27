package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;

import com.tutorials.springmvc7.catalog.BookNotFoundException;
import com.tutorials.springmvc7.problem.GlobalExceptionHandler;
import com.tutorials.springmvc7.problem.InstanceInterceptor;
import com.tutorials.springmvc7.problem.ProblemTypes;
import com.tutorials.springmvc7.registrar.UnknownFormatException;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.resilience.InvocationRejectedException;

/**
 * Unit tests of the problem-details pieces called directly, without MVC.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ProblemHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    /** Not found: 404, a stable type URI and the id as an extension member. */
    @Test
    void bookNotFoundBecomes404WithTypeAndBookId() {
        ProblemDetail problem = handler.bookNotFound(new BookNotFoundException(42));
        assertThat(problem.getStatus()).isEqualTo(404);
        assertThat(problem.getType()).isEqualTo(ProblemTypes.BOOK_NOT_FOUND);
        assertThat(problem.getProperties()).containsEntry("bookId", 42L);
    }

    /** Another server took the ISBN first: the client's problem is "invalid book", without any SQL. */
    @Test
    void refusalByTheUniqueConstraintIsAnInvalidBook() {
        ProblemDetail problem = handler.takenMeanwhile(new DataIntegrityViolationException("ORA-00001 ... UK_BOOKS_ISBN"));
        assertThat(problem.getStatus()).isEqualTo(400);
        assertThat(problem.getType()).isEqualTo(ProblemTypes.INVALID_BOOK);
        assertThat(problem.getDetail()).isEqualTo("a book with this isbn already exists");
    }

    /** Busy: 503 plus Retry-After so clients know when to try again. */
    @Test
    void rejectedInvocationBecomes503WithRetryAfter() {
        ResponseEntity<ProblemDetail> response = handler.busy(new InvocationRejectedException("limit", new Object()));
        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("1");
    }

    /** The interceptor fills "instance" with the path only, never the query string. */
    @Test
    void interceptorSetsInstanceToRequestPath() {
        ProblemDetail problem = ProblemDetail.forStatus(404);
        new InstanceInterceptor().handleError(problem, null,
                new MockClientHttpRequest(HttpMethod.GET, URI.create("http://localhost/api/books/9?token=secret")));
        assertThat(problem.getInstance()).isEqualTo(URI.create("/api/books/9"));
    }

    /** An instance chosen by the application is never overwritten. */
    @Test
    void interceptorKeepsExistingInstance() {
        ProblemDetail problem = ProblemDetail.forStatus(404);
        problem.setInstance(URI.create("urn:uuid:1234"));
        new InstanceInterceptor().handleError(problem, null,
                new MockClientHttpRequest(HttpMethod.GET, URI.create("/x")));
        assertThat(problem.getInstance()).isEqualTo(URI.create("urn:uuid:1234"));
    }

    /** An ErrorResponseException subclass already is a complete problem. */
    @Test
    void unknownFormatIsAReadyMadeProblem() {
        UnknownFormatException ex = new UnknownFormatException("pdf", List.of("csv", "markdown"));
        assertThat(ex.getStatusCode().value()).isEqualTo(404);
        assertThat(ex.getBody().getDetail()).isEqualTo("No exporter for 'pdf'. Available: csv, markdown");
    }
}
