package integration;

import com.tutorials.springboot2.SpringBoot2TutorialApplication;
import org.springframework.test.context.ContextConfiguration;
import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot2.catalog.ApiError;
import com.tutorials.springboot2.catalog.Book;
import com.tutorials.springboot2.catalog.BookRequest;
import com.tutorials.springboot2.catalog.BookResponse;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import org.springframework.boot.test.json.JacksonTester;
import org.springframework.boot.test.json.JsonContent;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The {@code @JsonTest} slice: only Jackson with Boot's configuration, plus {@link JacksonTester}
 * helpers for asserting on JSON. Use it to pin the wire format of DTOs.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@JsonTest
@ContextConfiguration(classes = SpringBoot2TutorialApplication.class)
class JsonSerialisationTest {

    @Autowired
    private JacksonTester<BookResponse> bookJson;

    @Autowired
    private JacksonTester<BookRequest> requestJson;

    @Autowired
    private JacksonTester<ApiError> errorJson;

    @Test
    void bookResponseHasExactlyTheDocumentedFields() throws Exception {
        Book book = new Book("9780134757599", "Refactoring", "Martin Fowler", 2018, 2);
        ReflectionTestUtils.setField(book, "id", 7L); // normally assigned by the database
        JsonContent<BookResponse> json = bookJson.write(BookResponse.from(book));

        assertThat(json).extractingJsonPathStringValue("$.isbn").isEqualTo("9780134757599");
        assertThat(json).extractingJsonPathNumberValue("$.publishedYear").isEqualTo(2018);
        assertThat(json).extractingJsonPathNumberValue("$.id").isEqualTo(7);
        assertThat(json).doesNotHaveJsonPath("$.new"); // no accidental extra getters
    }

    @Test
    void requestIsReadThroughTheDefaultConstructorAndSetters() throws Exception {
        BookRequest request = requestJson.parseObject("{\"isbn\":\"1\",\"title\":\"T\",\"author\":\"A\",\"publishedYear\":2001,\"copies\":3}");

        assertThat(request.getCopies()).isEqualTo(3);
    }

    @Test
    void apiErrorSerialisesFieldErrorsAsAnArray() throws Exception {
        assertThat(errorJson.write(new ApiError(400, "validation-failed", "bad", List.of("isbn: must not be blank"))))
                .isEqualToJson("{\"status\":400,\"error\":\"validation-failed\",\"message\":\"bad\","
                        + "\"fieldErrors\":[\"isbn: must not be blank\"]}");
    }
}
