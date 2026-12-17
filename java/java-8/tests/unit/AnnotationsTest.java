package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.tutorials.java8.annotations.RepeatingAnnotationsExample;
import com.tutorials.java8.annotations.RepeatingAnnotationsExample.Backup;
import com.tutorials.java8.annotations.RepeatingAnnotationsExample.Schedule;
import com.tutorials.java8.annotations.RepeatingAnnotationsExample.WeeklyReport;
import com.tutorials.java8.annotations.TypeAnnotationsExample;
import com.tutorials.java8.parameternames.ParameterNamesExample;
import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the reflection-based lessons: repeating annotations, type annotations and
 * parameter names.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AnnotationsTest {

    @Test
    void getAnnotationsByTypeSeesRepeatsAndSingles() {
        assertEquals(Arrays.asList("MON@9", "FRI@17"), RepeatingAnnotationsExample.schedulesOf(WeeklyReport.class));
        assertEquals(Arrays.asList("SUN@3"), RepeatingAnnotationsExample.schedulesOf(Backup.class));
        assertEquals(0, RepeatingAnnotationsExample.schedulesOf(String.class).size());
    }

    @Test
    void getAnnotationReturnsNullForRepeatedAnnotation() {
        // The class file stores the container, so the single lookup finds nothing.
        assertNull(WeeklyReport.class.getAnnotation(Schedule.class));
        assertEquals("WeeklyReport.getAnnotation(Schedule)=null, WeeklyReport.getAnnotation(Schedules).value().length=2, "
                + "Backup.getAnnotation(Schedule)=found", RepeatingAnnotationsExample.lookupDifferences());
    }

    @Test
    void typeUseAnnotationsAreVisibleOnTypeArguments() throws Exception {
        assertEquals(Arrays.asList("K -> [@NonNull]", "java.lang.String -> [@NonEmpty]"),
                TypeAnnotationsExample.fieldTypeArgumentAnnotations());
        assertEquals(Arrays.asList("return java.util.List<java.lang.String> -> [@NonNull]",
                "  element java.lang.String -> [@NonEmpty]", "param java.lang.String -> [@NonNull]"),
                TypeAnnotationsExample.methodTypeAnnotations());
    }

    @Test
    void typeParameterAnnotation() {
        assertEquals("K -> [@Key]", TypeAnnotationsExample.typeParameterAnnotations());
    }

    @Test
    void parameterNamesArePresentWithParametersFlag() throws Exception {
        assertEquals(Arrays.asList("String customerId (namePresent=true)", "long amountCents (namePresent=true)",
                "boolean express (namePresent=true)"), ParameterNamesExample.describePlaceOrder());
    }

    @Test
    void bindingByNameIgnoresArgumentOrderAndReportsMissing() throws Exception {
        assertEquals("c:5", ParameterNamesExample.invokeByName("amountCents=5", "express=false", "customerId=c"));
        IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> ParameterNamesExample.invokeByName("customerId=c"));
        assertEquals("missing argument 'amountCents'", e.getMessage());
    }
}
