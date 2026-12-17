package com.tutorials.springboot3.httpclient;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Registers {@link PricingService}. Kept apart from {@link HttpClientConfiguration} so the client
 * plumbing and the code that uses it can be read separately.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
public class PricingConfiguration {

    /**
     * @param priceClient       declarative client proxy
     * @param pricingRestClient fluent client
     * @return the pricing service
     */
    @Bean
    public PricingService pricingService(PriceClient priceClient, RestClient pricingRestClient) {
        return new PricingService(priceClient, pricingRestClient);
    }
}
