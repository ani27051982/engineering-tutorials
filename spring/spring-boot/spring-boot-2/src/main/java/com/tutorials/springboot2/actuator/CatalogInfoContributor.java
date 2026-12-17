package com.tutorials.springboot2.actuator;

import com.tutorials.springboot2.config.CatalogProperties;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.stereotype.Component;

/**
 * Adds a {@code catalog} section to {@code /actuator/info}.
 *
 * <p>{@code /actuator/info} merges every {@link InfoContributor}: the {@code info.*} properties
 * (enabled with {@code management.info.env.enabled=true} since Boot 2.6), git/build info when present,
 * and custom contributors like this one. Use it for "what is deployed here?" questions.
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class CatalogInfoContributor implements InfoContributor {

    private final CatalogProperties properties;

    /**
     * @param properties catalogue settings to publish
     */
    public CatalogInfoContributor(CatalogProperties properties) {
        this.properties = properties;
    }

    /**
     * @param builder collects the info document
     */
    @Override
    public void contribute(Info.Builder builder) {
        Map<String, Object> catalog = new LinkedHashMap<>();
        catalog.put("name", properties.getName());
        catalog.put("loanPeriodDays", properties.getLoanPeriod().toDays());
        builder.withDetail("catalog", catalog);
    }
}
