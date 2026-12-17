package support;

import com.tutorials.springmvc7.jackson3.CatalogJson;
import com.tutorials.springmvc7.problem.GlobalExceptionHandler;
import com.tutorials.springmvc7.versioning.ApiVersions;

import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * Builds a {@link RestTestClient} around controllers only (no Spring context, no server): the
 * fastest way to unit-test a controller with real request mapping, conversion and error handling.
 *
 * <p>A standalone setup does not read {@code WebConfig}, so everything the application configures
 * there is repeated here from the same building blocks: the API version strategy, the Jackson 3
 * converter, the exception handler and the problem interceptor.
 *
 * @author Animesh Kumar Dubey
 */
public final class StandaloneSetup {

    private StandaloneSetup() {
    }

    /**
     * @param controllers the controller instances under test
     * @return a client whose requests go through MockMvc (in memory)
     */
    public static RestTestClient client(Object... controllers) {
        JacksonJsonHttpMessageConverter json = new JacksonJsonHttpMessageConverter(CatalogJson.builder());
        return RestTestClient.bindToController(controllers)
                .configureServer(mvc -> mvc
                        .setApiVersionStrategy(ApiVersions.strategy())
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .setMessageConverters(json))
                .configureMessageConverters(c -> c.withJsonConverter(json))
                .build();
    }
}
