package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java25.aotcache.AotCacheExample;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The small programs that the integration tests start in child JVMs, run here in this JVM, where
 * each prints its normal result.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ProbeMainsTest {

    /** Something that prints. */
    private interface Program {
        void run() throws Exception;
    }

    private static String console(Program program) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        try {
            program.run();
        } finally {
            System.setOut(original);
        }
        return bytes.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** The training app of the AOT cache lesson sums 2 + 4 + ... + 200. */
    @Test
    void aotTrainingAppPrintsItsSum() throws Exception {
        assertEquals("sum=10100\n", console(() -> AotCacheExample.TrainingApp.main(new String[0])));
    }

    /**
     * The instance-main program is package-private and its main is an instance method, exactly what
     * the launcher accepts since Java 25; here it is created and called the way the launcher does.
     */
    @Test
    void instanceMainProgramGreetsFromAnInstance() throws Exception {
        Class<?> type = Class.forName("com.tutorials.java25.compactsource.InstanceMainProgram");
        Constructor<?> constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object program = constructor.newInstance();
        Method main = type.getDeclaredMethod("main");
        main.setAccessible(true);
        assertEquals("Hello from an instance main method\nlaunched as an instance of InstanceMainProgram\n",
                console(() -> main.invoke(program)));
    }
}
