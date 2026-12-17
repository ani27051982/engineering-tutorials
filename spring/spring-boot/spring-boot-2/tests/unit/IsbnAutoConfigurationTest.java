package unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot2.autoconfig.IsbnAutoConfiguration;
import com.tutorials.springboot2.autoconfig.IsbnValidator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Tests the auto-configuration's conditions with {@link ApplicationContextRunner}.
 *
 * <p>The runner builds a tiny, throw-away ApplicationContext per test containing only what we give
 * it, which is the recommended way to test auto-configurations: fast, and each condition can be
 * checked in isolation ("with this property...", "with a user bean...").
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class IsbnAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(IsbnAutoConfiguration.class));

    @Test
    void registersAStrictValidatorByDefault() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(IsbnValidator.class);
            assertThat(context.getBean(IsbnValidator.class).isVerifyChecksum()).isTrue();
        });
    }

    @Test
    void bindsVerifyChecksumProperty() {
        runner.withPropertyValues("tutorial.isbn.verify-checksum=false")
                .run(context -> assertThat(context.getBean(IsbnValidator.class).isVerifyChecksum()).isFalse());
    }

    @Test
    void backsOffWhenDisabled() {
        runner.withPropertyValues("tutorial.isbn.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(IsbnValidator.class));
    }

    @Test
    void backsOffWhenTheUserDefinesTheirOwnValidator() {
        runner.withUserConfiguration(CustomValidatorConfig.class).run(context -> {
            assertThat(context).hasSingleBean(IsbnValidator.class);
            // The bean is the user's (lenient) one, not the auto-configured strict one.
            assertThat(context.getBean(IsbnValidator.class)).isSameAs(context.getBean("myValidator"));
            assertThat(context.getBean(IsbnValidator.class).isVerifyChecksum()).isFalse();
        });
    }

    /** A user configuration that should win over the auto-configuration. */
    @Configuration(proxyBeanMethods = false)
    static class CustomValidatorConfig {
        @Bean
        IsbnValidator myValidator() {
            return new IsbnValidator(false);
        }
    }
}
