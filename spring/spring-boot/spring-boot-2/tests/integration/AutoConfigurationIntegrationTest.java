package integration;

import com.tutorials.springboot2.SpringBoot2TutorialApplication;
import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot2.autoconfig.IsbnAutoConfiguration;
import com.tutorials.springboot2.autoconfig.IsbnValidator;
import com.tutorials.springboot2.scheduling.InventoryReportJob;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Checks, inside the full application context, that our auto-configuration was really loaded from
 * the 2.7 imports file and that property-guarded configuration stayed off.
 *
 * <p>{@link ConditionEvaluationReport} is the same data you get from {@code --debug} or the
 * {@code /actuator/conditions} endpoint: which auto-configurations matched and why.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@SpringBootTest(classes = SpringBoot2TutorialApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class AutoConfigurationIntegrationTest {

    @Autowired
    private ConfigurableApplicationContext context;

    @Test
    void isbnAutoConfigurationMatchedAndRegisteredOneValidator() {
        ConditionEvaluationReport report = ConditionEvaluationReport.get(context.getBeanFactory());

        assertThat(report.getConditionAndOutcomesBySource()).containsKey(IsbnAutoConfiguration.class.getName());
        assertThat(report.getConditionAndOutcomesBySource().get(IsbnAutoConfiguration.class.getName()).isFullMatch()).isTrue();
        assertThat(context.getBeansOfType(IsbnValidator.class)).hasSize(1);
    }

    @Test
    void schedulingStaysOffUnlessEnabled() {
        assertThat(context.getBeanNamesForType(InventoryReportJob.class)).isEmpty();
    }
}
