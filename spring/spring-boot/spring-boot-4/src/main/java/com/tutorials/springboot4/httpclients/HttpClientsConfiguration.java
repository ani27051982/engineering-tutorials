package com.tutorials.springboot4.httpclients;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.service.registry.ImportHttpServices;

/**
 * Declares the HTTP service group "pricing". That is all the Java configuration needed:
 *
 * <pre>
 * spring.http.serviceclient.pricing.base-url: http://localhost:8080/fake-pricing
 * spring.http.serviceclient.pricing.read-timeout: 2s
 * spring.http.serviceclient.pricing.apiversion.default: 2.0
 * spring.http.serviceclient.pricing.apiversion.insert.header: API-Version
 * </pre>
 *
 * Compare with spring-boot-3, which needed a {@code RestClient} bean and an
 * {@code HttpServiceProxyFactory} bean per interface. The group name is the key under
 * {@code spring.http.serviceclient}.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
@ImportHttpServices(group = "pricing", types = PriceClient.class)
public class HttpClientsConfiguration {
}
