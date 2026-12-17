package com.tutorials.springboot3.httpclient;

import com.tutorials.springboot3.config.CatalogProperties;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * Builds the {@link RestClient} for the pricing service and the {@link PriceClient} proxy on top of it.
 *
 * <p>{@code RestClient} (Framework 6.1 / Boot 3.2) is the synchronous, fluent successor of
 * {@code RestTemplate}: same message converters and interceptors, a modern API. Boot auto-configures a
 * prototype {@link RestClient.Builder} with the application's Jackson mapper, observation support
 * (each call becomes an {@code http.client.requests} observation) and customizers. Always start from
 * that builder rather than {@code RestClient.create()} to keep those features.
 *
 * <p>Boot 4 can generate this whole class from properties ({@code @ImportHttpServices}); see the
 * spring-boot-4 module.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
public class HttpClientConfiguration {

    /**
     * RestClient bound to {@code catalog.pricing.base-url} with the configured read timeout.
     *
     * @param builder    Boot's pre-configured builder (a new instance per injection point)
     * @param properties catalogue settings
     * @return the client used by {@link PricingService} and the {@link PriceClient} proxy
     */
    @Bean
    public RestClient pricingRestClient(RestClient.Builder builder, CatalogProperties properties) {
        // Boot 3.4+ request-factory builder: picks an HTTP library and applies timeouts/SSL/redirects.
        ClientHttpRequestFactorySettings settings = ClientHttpRequestFactorySettings.defaults()
                .withReadTimeout(properties.pricing().timeout());
        return builder
                .baseUrl(properties.pricing().baseUrl().toString())
                .requestFactory(ClientHttpRequestFactoryBuilder.jdk().build(settings))
                .build();
    }

    /**
     * Generates the {@link PriceClient} implementation.
     *
     * @param pricingRestClient the client that performs the calls
     * @return a proxy whose methods send HTTP requests
     */
    @Bean
    public PriceClient priceClient(RestClient pricingRestClient) {
        HttpServiceProxyFactory factory = HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(pricingRestClient))
                .build();
        return factory.createClient(PriceClient.class);
    }
}
