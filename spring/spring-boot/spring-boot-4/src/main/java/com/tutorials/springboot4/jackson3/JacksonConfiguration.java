package com.tutorials.springboot4.jackson3;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import tools.jackson.databind.MapperFeature;

/**
 * Programmatic Jackson 3 tweaks on top of the {@code spring.jackson.*} properties.
 *
 * <p>{@link JsonMapperBuilderCustomizer} replaces Boot 3's
 * {@code Jackson2ObjectMapperBuilderCustomizer}: it receives Jackson 3's own
 * {@code JsonMapper.Builder}, before Boot builds the one shared mapper. Customize the builder;
 * do not declare an {@code ObjectMapper} bean (in Boot 4 that no longer replaces the
 * auto-configured mapper; declare a {@code JsonMapper} bean if you really must replace it).
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
public class JacksonConfiguration {

    /**
     * Jackson 3 sorts the properties of plain classes alphabetically by default. Problem details
     * read better in RFC order (type, title, status, detail, instance), as in Jackson 2, so the
     * sorting is switched off. Records are unaffected either way (declaration order).
     *
     * @return the customizer
     */
    @Bean
    public JsonMapperBuilderCustomizer keepDeclarationOrder() {
        return builder -> builder.disable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY);
    }
}
