package integration;

import com.tutorials.springmvc5.bootstrap.WebConfig;
import com.tutorials.springmvc5.catalog.CatalogConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests on the real Spring web application context (both configuration classes,
 * every bean, all WebMvcConfigurer customisations), driven through MockMvc.
 *
 * <p>{@code @SpringJUnitWebConfig} (Spring 5.0, JUnit 5 support) loads a
 * {@link WebApplicationContext} once and caches it for all test classes with the same
 * configuration. MockMvc is used here instead of real HTTP because it can send headers a JDK
 * HTTP client refuses to set by hand, such as {@code Origin} for CORS.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringJUnitWebConfig({CatalogConfig.class, WebConfig.class})
class WebContextIntegrationTest {

    private MockMvc mvc;

    @BeforeEach
    void setUp(WebApplicationContext context) {
        // webAppContextSetup = the full configuration, unlike standaloneSetup in the unit tests.
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void corsPreflightFromAnAllowedSubdomainIsAccepted() throws Exception {
        mvc.perform(options("/api/books")
                        .header(HttpHeaders.ORIGIN, "https://shop.example.org")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST"))
                .andExpect(status().isOk())
                // allowedOriginPatterns echoes the concrete origin, never "*", so credentials work.
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://shop.example.org"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "3600"));
    }

    @Test
    void corsPreflightFromAnotherOriginIsForbidden() throws Exception {
        mvc.perform(options("/api/books")
                        .header(HttpHeaders.ORIGIN, "https://evil.example.com")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "DELETE"))
                .andExpect(status().isForbidden());
    }

    @Test
    void crossOriginAnnotationOpensTheStatsEndpointToEveryOrigin() throws Exception {
        mvc.perform(get("/api/stats").header(HttpHeaders.ORIGIN, "https://anyone.test"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "*"))
                .andExpect(jsonPath("$.books").value(3))
                .andExpect(jsonPath("$.authors").value(3));
    }

    @Test
    void formatParameterPicksCsv() throws Exception {
        mvc.perform(get("/api/books").param("format", "csv"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/csv"));
    }

    @Test
    void unknownFormatIsNotAcceptable() throws Exception {
        mvc.perform(get("/api/books").param("format", "xml"))
                .andExpect(status().isNotAcceptable());
    }

    @Test
    void routerFunctionBeansAreDetectedByEnableWebMvc() throws Exception {
        mvc.perform(get("/fn/books").param("author", "walls"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].title").value("Spring in Action"));
    }
}
