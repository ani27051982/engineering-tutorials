package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The instance-main program (JEP 495, preview): package-private, with an instance {@code main}
 * that takes no arguments. Here it is created and called the way the launcher does it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InstanceMainProgramTest {

    @Test
    void greetsFromAnInstance() throws Exception {
        Class<?> type = Class.forName("com.tutorials.java24.preview.simplesourcefiles.InstanceMainProgram");
        Constructor<?> constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object program = constructor.newInstance();
        Method main = type.getDeclaredMethod("main");
        main.setAccessible(true);
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        try {
            main.invoke(program);
        } finally {
            System.setOut(original);
        }
        assertEquals("Hello from an instance main method\nlaunched as an instance of InstanceMainProgram\n",
                bytes.toString(StandardCharsets.UTF_8).replace("\r\n", "\n"));
    }
}
