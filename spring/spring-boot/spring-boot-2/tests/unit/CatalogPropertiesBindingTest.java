package unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot2.config.CatalogProperties;
import com.tutorials.springboot2.profiles.ProfileConfiguration;
import com.tutorials.springboot2.profiles.WelcomeMessage;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * Unit tests of constructor binding, {@code @DefaultValue}, validation and profile selection,
 * each in a minimal context built by {@link ApplicationContextRunner}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CatalogPropertiesBindingTest {

    /** Registers CatalogProperties for binding, exactly like @ConfigurationPropertiesScan does. */
    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(CatalogProperties.class)
    static class Props {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Props.class, ProfileConfiguration.class);

    @Test
    void defaultValuesApplyWhenNothingIsConfigured() {
        runner.run(context -> {
            CatalogProperties props = context.getBean(CatalogProperties.class);
            assertThat(props.getName()).isEqualTo("City Library");
            assertThat(props.getMaxPageSize()).isEqualTo(50);
            assertThat(props.getLoanPeriod()).isEqualTo(Duration.ofDays(14));
            assertThat(props.getFeaturedAuthors()).isEmpty();
        });
    }

    @Test
    void relaxedBindingAndDurationConversion() {
        // camelCase, kebab-case and lists with [index] all bind to the same constructor parameters.
        runner.withPropertyValues("catalog.name=Uni Library", "catalog.maxPageSize=20", "catalog.loan-period=36h",
                        "catalog.featured-authors[0]=Eric Evans")
                .run(context -> {
                    CatalogProperties props = context.getBean(CatalogProperties.class);
                    assertThat(props.getName()).isEqualTo("Uni Library");
                    assertThat(props.getMaxPageSize()).isEqualTo(20);
                    assertThat(props.getLoanPeriod()).isEqualTo(Duration.ofHours(36));
                    assertThat(props.getFeaturedAuthors()).containsExactly("Eric Evans");
                });
    }

    @Test
    void invalidValuesFailTheStartup() {
        runner.withPropertyValues("catalog.max-page-size=0")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasStackTraceContaining("maxPageSize"));
    }

    @Test
    void defaultProfileGetsTheFormalWelcome() {
        runner.run(context -> assertThat(context.getBean(WelcomeMessage.class).text())
                .isEqualTo("Welcome to City Library."));
    }

    @Test
    void demoProfileGetsTheFriendlyWelcome() {
        runner.withInitializer(ctx -> ctx.getEnvironment().setActiveProfiles("demo"))
                .run(context -> assertThat(context.getBean(WelcomeMessage.class).text()).startsWith("Hi! This is the"));
    }
}
