package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java26.aotcache.AotCacheAnyGcExample;
import com.tutorials.java26.finalfields.FinalFieldMutationExample;
import com.tutorials.java26.finalfields.FinalFieldMutationExample.Point;
import com.tutorials.java26.finalfields.FinalFieldMutationExample.Settings;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The small programs that the integration tests start in child JVMs (with special flags), run here
 * in this JVM with its default settings.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ProbeMainsTest {

    /** A {@code main} method, as a method reference. */
    private interface Main {
        void run(String[] args) throws Exception;
    }

    private static String console(Main main) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        try {
            main.run(new String[0]);
        } finally {
            System.setOut(original);
        }
        return bytes.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** The training app of the AOT cache lesson sums 2 + 4 + ... + 200. */
    @Test
    void aotTrainingAppPrintsItsSum() throws Exception {
        assertEquals("sum=10100\n", console(AotCacheAnyGcExample.TrainingApp::main));
    }

    /** The mutator prints the outcome of both mutations, as this JVM's settings decide them. */
    @Test
    void mutatorPrintsBothOutcomes() throws Exception {
        String printed = console(FinalFieldMutationExample.Mutator::main);
        String expected = FinalFieldMutationExample.mutate(new Settings("safe"), "unsafe") + "\n"
                + "record: " + FinalFieldMutationExample.mutateRecord(new Point(1, 2)) + "\n";
        assertEquals(expected, printed);
    }
}
