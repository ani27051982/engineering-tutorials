package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springmvc7.bootstrap.WebConfig;
import com.tutorials.springmvc7.catalog.CatalogConfig;
import com.tutorials.springmvc7.registrar.ExportService;
import com.tutorials.springmvc7.versioning.ApiVersions;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ContextHierarchy;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.web.context.WebApplicationContext;

/**
 * The two real Spring contexts (root + web) loaded by the TestContext framework, tested with
 * {@code MockMvcTester} and {@code RestTestClient.bindToApplicationContext}: full MVC
 * configuration, no Servlet container.
 *
 * <p>{@code @ContextHierarchy} reproduces the parent/child layout of the initializer.
 * Spring 7 pauses cached contexts between test classes (and restarts them on demand), so
 * keeping contexts cached across many classes costs fewer resources than before.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringJUnitWebConfig
@ContextHierarchy({
        @ContextConfiguration(name = "root", classes = CatalogConfig.class),
        @ContextConfiguration(name = "web", classes = WebConfig.class)
})
class WebContextIntegrationTest {

    @Autowired
    private WebApplicationContext webContext;

    @Autowired
    private ExportService exports; // from the root context: visible to the child (and to the test)

    private MockMvcTester mvc;
    private RestTestClient client;

    @BeforeEach
    void setUp() {
        mvc = MockMvcTester.from(webContext);
        client = RestTestClient.bindToApplicationContext(webContext).build();
    }

    /** Beans created by the BeanRegistrar are injectable like any other bean. */
    @Test
    void registrarBeansAreInjectable() {
        assertThat(exports.formats()).containsExactly("csv", "markdown");
    }

    /** MockMvcTester (AssertJ style) against the configured versioning. */
    @Test
    void mockMvcTesterSeesVersionedMapping() {
        assertThat(mvc.get().uri("/api/books/5").header(ApiVersions.HEADER, "2.0"))
                .hasStatusOk()
                .bodyJson().extractingPath("$.authors[0]").isEqualTo("Harper Lee");
    }

    /** RestTestClient.bindToApplicationContext: same fluent API as against a live server. */
    @Test
    void restTestClientBoundToContext() {
        client.get().uri("/api/ops/stats").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.byGenre.software").isEqualTo(3);
    }

    /** The real WebConfig turns unhandled exceptions into problem details. */
    @Test
    void unhandledExceptionRenderedByRealConfig() {
        assertThat(mvc.get().uri("/api/ops/boom"))
                .hasStatus(500)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
    }
}
