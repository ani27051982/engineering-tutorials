package integration;

import com.tutorials.springmvc6.bootstrap.WebConfig;
import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.catalog.BookService;
import com.tutorials.springmvc6.catalog.CatalogConfig;
import com.tutorials.springmvc6.observability.ObservabilityConfig;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The full web context with one bean replaced by a Mockito mock through Spring 6.2's
 * {@link MockitoBean}.
 *
 * <p>Before 6.2, replacing a bean in a test context needed Spring Boot's {@code @MockBean}.
 * {@code @MockitoBean} is part of the core TestContext framework ("bean overriding"), so plain
 * Spring applications get it too, and Boot 3.4+ deprecates {@code @MockBean} in its favour.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringJUnitWebConfig({CatalogConfig.class, ObservabilityConfig.class, WebConfig.class})
class MockitoBeanIntegrationTest {

    /** Replaces the BookService bean from CatalogConfig in this test's context. */
    @MockitoBean
    private BookService service;

    @Test
    void everyComponentReceivesTheMock(WebApplicationContext context) {
        when(service.list("x", 20)).thenReturn(List.of(new Book(5L, "Mocked", "X", "9780134685991", 2000)));
        MockMvcTester mvc = MockMvcTester.from(context);
        assertThat(mvc.get().uri("/api/books?author=x"))
                .hasStatusOk().bodyJson().extractingPath("$[0].title").isEqualTo("Mocked");
        verify(service).list("x", 20);
    }

    @Test
    void theContextReallyHoldsTheMock(WebApplicationContext context) {
        assertThat(context.getBean(BookService.class)).isSameAs(service);
    }
}
